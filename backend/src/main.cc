#include <vector>
#include <drogon/drogon.h>
#include <unordered_set>
#include <drogon/utils/Utilities.h>
#include "services/AuthService.h"
#include "services/PasswordService.h"
#include "services/FcmService.h"
#include "services/AiService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include "utils/Globals.h"
#include "utils/AsyncWorker.h"
#include "utils/WorkerPools.h"
#include "utils/Cache.h"
#include "utils/MediaCleanup.h"
#include "utils/Presign.h"
#include "utils/JsonIn.h"
#include "utils/JsonWrite.h"
#include "utils/Governor.h"
#include "utils/MemoryManager.h"
#include "utils/Config.h"
#include <stdexcept>
#include "controllers/AuthController.h"
#include "controllers/ChatWsController.h"
#include "controllers/MediaController.h"
#include "controllers/CallController.h"
#include "controllers/ReelController.h"
#include "controllers/ProductController.h"
#include "controllers/OrderController.h"
#include <memory>
#include <cstdlib>
#include <chrono>
#include <filesystem>
#include <thread>
#include <atomic>
#include <mutex>
#include <fstream>
#include <iterator>
#include <string>
#include <cstdio>
#include <cstring>
#include <openssl/crypto.h>
static bool envFlag(const char* name) {
    // Presence is not truth: "0"/"false" used to count as enabled (RENDER /
    // ORACLE_CLOUD prod detection, PAYPAL_FAKE_MODE guards). Parse strictly.
    return ::utils::strictEnvBool(name);
}
static constexpr int kMaxDbConns = 32;
static constexpr int kLogFloodWindowSec = 5;
static void sweepStaleUploadTmp() {
    const char* dirs[] = {"./uploads/tmp", "/app/uploads/tmp"};
    for (const char* dir : dirs) {
        try {
            std::error_code ec;
            if (!std::filesystem::is_directory(dir, ec) || ec) continue;
            const auto now = std::filesystem::file_time_type::clock::now();
            int removed = 0;
            std::filesystem::directory_iterator it(dir, ec), end;
            for (; it != end; it.increment(ec)) {
                if (ec) break;
                try {
                    if (!it->is_regular_file(ec) || ec) continue;
                    if (it->path().extension() != ".part") continue;
                    auto mtime = std::filesystem::last_write_time(it->path(), ec);
                    if (ec) continue;
                    if (now - mtime > std::chrono::hours(24)) {
                        std::filesystem::remove(it->path(), ec);
                        if (!ec) ++removed;
                    }
                } catch (...) {}
            }
            if (removed > 0) LOG_INFO << "Upload tmp sweeper: removed " << removed << " stale *.part in " << dir;
        } catch (...) {}
    }
}
std::shared_ptr<::utils::JwtUtil> g_jwt;
std::shared_ptr<services::AuthService> g_authService;
std::shared_ptr<services::FcmService> g_fcm;
std::shared_ptr<services::AiService> g_ai;
std::shared_ptr<services::AgoraService> g_agora;
std::shared_ptr<drogon::orm::DbClient> g_db;
static std::string escapeConnArg(const std::string& v) {
    std::string o;
    o.reserve(v.size() + 2);
    o.push_back('\'');
    for (char c : v) {
        if (c == '\\' || c == '\'') o.push_back('\\');
        o.push_back(c);
    }
    o.push_back('\'');
    return o;
}
static std::string urlDecodeUserinfo(const std::string& v) {
    std::string o;
    o.reserve(v.size());
    for (size_t i = 0; i < v.size(); ++i) {
        if (v[i] == '%' && i + 2 < v.size()) {
            auto hex = [](char c) -> int {
                if (c >= '0' && c <= '9') return c - '0';
                if (c >= 'a' && c <= 'f') return c - 'a' + 10;
                if (c >= 'A' && c <= 'F') return c - 'A' + 10;
                return -1;
            };
            int hi = hex(v[i+1]), lo = hex(v[i+2]);
            if (hi >= 0 && lo >= 0) { o.push_back(static_cast<char>((hi << 4) | lo)); i += 2; continue; }
        }
        o.push_back(v[i]);
    }
    return o;
}
namespace {
// Buffered stdout writer.
//
// The previous implementation issued one write(2) plus one flush per log
// line. Under load that turns the logging path into the dominant syscall
// source (a busy feed produces several lines per request) and every one of
// those syscalls also crosses the Docker json-file log driver. Lines are now
// accumulated in a bounded buffer and written out in 32 KB chunks; a periodic
// flush bounds how much a crash can lose.
class LogSink {
public:
    void write(const char* data, std::size_t len) {
        if (len == 0) return;
        std::lock_guard<std::mutex> lk(mtx_);
        buf_.append(data, len);
        if (buf_.size() >= kFlushThreshold) flushLocked();
    }
    void flush() {
        std::lock_guard<std::mutex> lk(mtx_);
        flushLocked();
    }
private:
    void flushLocked() {
        if (buf_.empty()) return;
        std::fwrite(buf_.data(), 1, buf_.size(), stdout);
        buf_.clear();
        std::fflush(stdout);
    }
    static constexpr std::size_t kFlushThreshold = 32 * 1024;
    std::mutex mtx_;
    std::string buf_;
};
LogSink& logSink() {
    static LogSink sink;
    return sink;
}

// Removes expired rows in small batches.
//
// A single `DELETE FROM t WHERE ts < ...` over a large table holds one long
// transaction open, writes every dead tuple to the WAL and leaves the table
// bloated until autovacuum manages to catch up. On a small instance that is
// exactly the kind of thing that shows up as a CPU and memory spike while
// the API is serving traffic. The rows are removed in batches of a few
// thousand with a short pause in between, so the database can keep breathing.
void batchedPrune(const drogon::orm::DbClientPtr& db, const char* table, const char* tsCol,
                  const char* interval, int batchSize, int maxBatches) {
    if (!db) return;
    const std::string sql =
        std::string("DELETE FROM ") + table + " WHERE ctid IN (SELECT ctid FROM " + table +
        " WHERE " + tsCol + " < NOW() - INTERVAL '" + interval + "' LIMIT " +
        std::to_string(batchSize) + ")";
    long long removed = 0;
    for (int i = 0; i < maxBatches; ++i) {
        long long affected = 0;
        try {
            auto res = db->execSqlSync(sql);
            affected = static_cast<long long>(res.affectedRows());
        } catch (const std::exception& e) {
            LOG_WARN << "batched prune of " << table << " failed: " << e.what();
            break;
        }
        removed += affected;
        if (affected < batchSize) break;
        // Give the database room to vacuum between batches.
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
    }
    if (removed > 0) LOG_INFO << "pruned " << removed << " expired rows from " << table;
}
}
int main() {
    // stdout is fully buffered so LogSink's manual 32KB batching actually
    // batches (line buffering flushed at every embedded newline and
    // defeated it); stderr stays line-buffered for immediate diagnostics.
    setvbuf(stdout, nullptr, _IOFBF, 0);
    setvbuf(stderr, nullptr, _IOLBF, 0);
    {
        // Fast log flood guard with thread-local state to avoid mutex contention.
        // Each thread tracks its own last line hash and duplicate count.
        // Global suppression summary is emitted periodically without per-line locking.
        thread_local size_t threadLastHash = 0;
        thread_local unsigned long long threadDupes = 0;
        thread_local std::chrono::steady_clock::time_point threadLastAt;
        // No global last-line copy: the suppressed-summary below carries only
        // the count. (The previous per-line excerpt under a global mutex
        // cost a lock + copy on every distinct line for cosmetic value.)
        
        auto writeSuppressed = [&](unsigned long long count) {
            // LogSink serializes internally; no extra lock needed here.
            char buf[128];
            const int n = std::snprintf(buf, sizeof(buf),
                          "[flood-guard] %llu identical lines suppressed\n", count);
            if (n > 0) logSink().write(buf, static_cast<std::size_t>(n));
        };
        
        trantor::Logger::setOutputFunction(
            [&](const char* msg, const uint64_t len) {
                // FULL-line hash: capping at 256 bytes made distinct long
                // lines sharing a 256-byte prefix collide and get suppressed
                // as "duplicates" (silent log loss for error lines, which are
                // exactly the long ones). FNV-1a over the whole line is O(len)
                // with no allocation — cheaper than the write itself.
                size_t hash = 14695981039346656037ULL;
                for (uint64_t i = 0; i < len; ++i) {
                    hash ^= static_cast<unsigned char>(msg[i]);
                    hash *= 1099511628211ULL;
                }
                const auto now = std::chrono::steady_clock::now();

                if (hash == threadLastHash) {
                    ++threadDupes;
                    if (now - threadLastAt < std::chrono::seconds(kLogFloodWindowSec))
                        return;
                    writeSuppressed(threadDupes);
                    threadDupes = 0;
                    threadLastAt = now;
                    // The window expired: this occurrence is a fresh line,
                    // not a suppressed duplicate — emit it exactly once.
                    logSink().write(msg, static_cast<std::size_t>(len));
                    return;
                }
                
                if (threadDupes > 0) {
                    writeSuppressed(threadDupes);
                    threadDupes = 0;
                }
                
                threadLastHash = hash;
                threadLastAt = now;
                
                logSink().write(msg, static_cast<std::size_t>(len));
            },
            []() { logSink().flush(); });
    }
    // Config is the single source of truth for startup settings. loadFromEnv()
    // only reads environment variables and never throws. validate() failures
    // are FATAL in prod-like environments (a silently degraded prod — no
    // moderation key, no DB/Redis password — is worse than a refused start
    // with a clear log line), and advisory in dev/staging where optional
    // integrations may legitimately be omitted. The inline JWT checks below
    // remain authoritative regardless.
    ::utils::Config::instance().loadFromEnv();
    try {
        ::utils::Config::instance().validate();
    } catch (const std::exception& e) {
        // Exception text names variables and rules only, never secret values.
        const char* envValV = std::getenv("ENV");
        const std::string envStrV = envValV ? envValV : "prod";
        const bool prodLike = (envStrV != "dev" && envStrV != "staging") || envFlag("RENDER") || envFlag("ORACLE_CLOUD");
        if (prodLike) {
            LOG_FATAL << "Config validation failed in prod: " << e.what() << " — aborting";
            return 1;
        }
        LOG_WARN << "Config validation note: " << e.what();
    }
    // MODERATION_PERMISSIVE_WITHOUT_KEY is a safety escape hatch, not a free
    // text field. Parse it strictly once here and normalise the variable so
    // every reader (including controllers that compare against "1" directly)
    // shares the same decision. An unrecognised value is ignored, logged by
    // variable name only, and forced to "0" so moderation fails closed.
    {
        bool ignoredValue = false;
        const bool permissive =
            ::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY", &ignoredValue);
        if (ignoredValue) {
            LOG_WARN << "MODERATION_PERMISSIVE_WITHOUT_KEY has an unrecognised value; "
                        "ignoring it and failing closed (use 0 or 1)";
        }
        ::setenv("MODERATION_PERMISSIVE_WITHOUT_KEY", permissive ? "1" : "0", 1);
    }
    const char* jwtEnv = std::getenv("JWT_SECRET");
    std::string jwtSecret;
    auto isHex64 = [](const std::string& s) {
        if (s.size() != 64) return false;
        for (char c : s) {
            const bool hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return true;
    };
    const char* envVal0 = std::getenv("ENV");
    const std::string envStr = envVal0 ? envVal0 : "prod";
    const bool isProdEnv = (envStr != "dev" && envStr != "staging") || envFlag("RENDER") || envFlag("ORACLE_CLOUD");
    if (jwtEnv && isHex64(jwtEnv)) jwtSecret = jwtEnv;
    else if (jwtEnv && std::string(jwtEnv).size() >= 64) {
        LOG_WARN << "JWT_SECRET is 64+ chars but not hex — weak, rotate to 64 hex (openssl rand -hex 32)";
        jwtSecret = jwtEnv;
        if (isProdEnv) {
            LOG_FATAL << "JWT_SECRET must be 64 hex in prod — aborting (openssl rand -hex 32)";
            return 1;
        }
    }
    else if (jwtEnv && std::string(jwtEnv).size() >= 32) {
        LOG_WARN << "JWT_SECRET is 32-63 chars — weak, please rotate to 64 hex (openssl rand -hex 32)";
        jwtSecret = jwtEnv;
        if (isProdEnv) {
            LOG_FATAL << "JWT_SECRET must be >=64 hex in prod — aborting (openssl rand -hex 32)";
            return 1;
        }
    } else {
        LOG_FATAL << "JWT_SECRET missing or <32 chars — aborting (set 64 hex: openssl rand -hex 32)";
        return 1;
    }
    // PAYPAL_FAKE_MODE completes checkouts with no charge (dev/test unlock
    // flow). It is allowed ONLY when ENV is exactly "dev" or "staging"
    // (unset ENV defaults to "prod" above and refuses). Live PayPal mode
    // and managed-cloud markers refuse even then, as defense in depth.
    {
        const char* fakeVal = std::getenv("PAYPAL_FAKE_MODE");
        const std::string fakeStr = fakeVal ? fakeVal : "";
        const bool fakeOn = (fakeStr == "1" || fakeStr == "true" || fakeStr == "TRUE");
        if (fakeOn) {
            const bool envAllowsFake = (envStr == "dev" || envStr == "staging");
            const char* ppMode = std::getenv("PAYPAL_MODE");
            const bool liveMode = ppMode && std::string(ppMode) == "live";
            if (!envAllowsFake || liveMode || envFlag("RENDER") || envFlag("ORACLE_CLOUD")) {
                LOG_FATAL << "PAYPAL_FAKE_MODE is enabled but ENV is not dev/staging — "
                             "refusing to start (checkouts would be free); set PAYPAL_FAKE_MODE=0";
                return 1;
            }
            LOG_WARN << "PAYPAL_FAKE_MODE is ENABLED — checkouts are simulated with no charge. "
                        "Dev/test only; NEVER deploy with this on";
        }
    }
    // AI providers: NVIDIA for assistant chat, Gemini for all moderation.
    // (Groq was removed: its models failed too often in production.)
    // Only variable names are logged, never values.
    if (const char* e = std::getenv("NVIDIA_API_KEY"); !e || !*e)
        LOG_WARN << "NVIDIA_API_KEY not set — AI assistant chat is disabled";
    if (const char* e = std::getenv("GEMINI_API_KEY"); !e || !*e)
        LOG_WARN << "GEMINI_API_KEY not set — content moderation unavailable (fail-closed unless MODERATION_PERMISSIVE_WITHOUT_KEY=1)";
    if (const char* e = std::getenv("FCM_PROJECT_ID"); !e || !*e)
        LOG_WARN << "FCM_PROJECT_ID not set — push notifications disabled";
    // STORAGE_MODE is accepted as local/object/s3 for compatibility, but this
    // build always writes media bytes locally. Direct-to-object uploads are a
    // separate, optional path that is enabled only by the STORAGE_UPLOAD_*
    // credentials — not by STORAGE_MODE. Keep configureFromEnv() as the single
    // source of truth for that decision and make the logs state it explicitly.
    const std::string storageMode = ::utils::MediaCleanup::storageMode();
    if (storageMode != "local" && storageMode != "object" && storageMode != "s3") {
        LOG_FATAL << "STORAGE_MODE=" << storageMode
                  << " is not supported by this build (only 'local' writes bytes); refusing to start"
                  << " so CDN_BASE_URL cannot advertise unreachable URLs";
        return 1;
    }
    ::utils::Presigner::instance().configureFromEnv();
    const bool directUploadEnabled = ::utils::Presigner::instance().enabled();
    if (directUploadEnabled) {
        LOG_INFO << "Direct object storage uploads enabled: endpoint="
                  << ::utils::Presigner::instance().config().endpoint
                  << " bucket=" << ::utils::Presigner::instance().config().bucket
                  << " max=" << ::utils::Presigner::instance().config().maxBytes << "B"
                  << " (the backend never receives the media bytes)";
        const auto& pcfg = ::utils::Presigner::instance().config();
        if (pcfg.publicBase.empty()) {
            LOG_WARN << "STORAGE_UPLOAD_PUBLIC_BASE is empty: public media URLs will point at the "
                        "S3 endpoint itself, which is usually not anonymously readable. Set it to "
                        "the bucket's public CDN/custom domain or images will 403 for viewers.";
        } else if (!pcfg.endpoint.empty() && pcfg.publicBase.rfind(pcfg.endpoint, 0) == 0) {
            LOG_WARN << "STORAGE_UPLOAD_PUBLIC_BASE starts with the S3 endpoint: make sure the bucket "
                        "(or media/public/*) is public, otherwise images and reels load only for "
                        "the uploader.";
        }
        if (storageMode != "local") {
            LOG_INFO << "STORAGE_MODE=" << storageMode
                     << " with STORAGE_UPLOAD_* configured: the direct-upload/presign path is active";
        }
    } else {
        LOG_INFO << "Direct object storage uploads disabled; storage remains local."
                    " Direct upload is gated by STORAGE_UPLOAD_* (not STORAGE_MODE): set"
                    " STORAGE_UPLOAD_ENDPOINT, STORAGE_UPLOAD_BUCKET, STORAGE_UPLOAD_ACCESS_KEY_ID"
                    " and STORAGE_UPLOAD_SECRET_ACCESS_KEY to enable it";
        if (storageMode != "local") {
            LOG_WARN << "STORAGE_MODE=" << storageMode
                     << " was requested but the STORAGE_UPLOAD_* keys are incomplete;"
                        " direct upload stays disabled and media bytes remain stored locally";
        }
    }
    LOG_INFO << "Media bytes are always stored locally by this build under "
             << ::utils::MediaCleanup::uploadBase()
             << " (CDN_BASE_URL is a URL prefix only, not a storage backend)";
    const char* eAgora = std::getenv("AGORA_APP_ID"); std::string agoraId = eAgora ? eAgora : "";
    const char* eAgoraCert = std::getenv("AGORA_APP_CERTIFICATE"); std::string agoraCert = eAgoraCert ? eAgoraCert : "";
    const char* eFcmProj = std::getenv("FCM_PROJECT_ID"); std::string fcmProject = eFcmProj ? eFcmProj : "";
    const char* eFcmJson = std::getenv("FCM_SERVICE_ACCOUNT_JSON"); std::string fcmJson = eFcmJson ? eFcmJson : "";
    if (fcmProject.empty()) {
        LOG_WARN << "FCM_PROJECT_ID not set — push notifications and Firebase login will be disabled";
    } else if (!fcmJson.empty()) {
        // Parse the service account instead of searching for a literal
        // "project_id":" substring. Firebase's own service-account files are
        // written in the compact form, so a literal search for the spaced form
        // was the only one that ever matched - meaning the mismatch check was
        // skipped for exactly the files it was meant to protect.
        // The variable may hold either the JSON itself or a path to it.
        std::shared_ptr<::utils::JsonIn> svc = ::utils::JsonIn::parse(fcmJson);
        bool haveServiceAccount = false;
        if (svc && svc->isObject()) {
            haveServiceAccount = true;
        } else {
            std::ifstream f(fcmJson);
            if (f) {
                std::string fileText((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
                auto fromFile = ::utils::JsonIn::parse(fileText);
                if (fromFile && fromFile->isObject()) {
                    svc = fromFile;
                    haveServiceAccount = true;
                }
            }
        }
        if (!haveServiceAccount) {
            LOG_FATAL << "FCM_SERVICE_ACCOUNT_JSON is neither valid JSON nor a readable file - "
                      << "cannot verify it belongs to FCM_PROJECT_ID " << fcmProject;
            return 1;
        }
        const std::string svcProject = (svc->isMember("project_id") && (*svc)["project_id"].isString())
            ? (*svc)["project_id"].asString() : std::string{};
        if (svcProject.empty()) {
            LOG_FATAL << "FCM_SERVICE_ACCOUNT_JSON has no project_id — cannot verify it against FCM_PROJECT_ID "
                      << fcmProject;
            return 1;
        }
        if (svcProject != fcmProject) {
            LOG_FATAL << "FCM_PROJECT_ID (" << fcmProject << ") does not match FCM_SERVICE_ACCOUNT_JSON project_id ("
                      << svcProject << ") — push and Firebase login would target the wrong project. Fix backend/.env.";
            return 1;
        }
        LOG_INFO << "FCM project verified: " << fcmProject;
    }
    const char* ePayId = std::getenv("PAYPAL_CLIENT_ID"); std::string paypalId = ePayId ? ePayId : "";
    const char* ePaySecret = std::getenv("PAYPAL_SECRET"); std::string paypalSecret = ePaySecret ? ePaySecret : "";
    const char* ePayMode = std::getenv("PAYPAL_MODE"); std::string paypalMode = ePayMode ? ePayMode : "sandbox";
    const char* ePayWebhook = std::getenv("PAYPAL_WEBHOOK_ID"); std::string paypalWebhookId = ePayWebhook ? ePayWebhook : "";
    if (paypalId.empty() || paypalSecret.empty()) {
        LOG_WARN << "PAYPAL_CLIENT_ID/SECRET not set — payments will be disabled (set in .env for prod)";
    } else {
        LOG_INFO << "PayPal configured (" << paypalMode << ", webhook " << (paypalWebhookId.empty()?"none":"set") << ")";
    }
    g_jwt = std::make_shared<::utils::JwtUtil>(jwtSecret,
        ::utils::Config::instance().get().jwt.issuer,
        ::utils::Config::instance().get().jwt.audience);
    // The JwtUtil copy is the only long-lived secret copy we control: scrub
    // this stack copy now instead of leaving it in memory for process life.
    if (!jwtSecret.empty()) OPENSSL_cleanse(jwtSecret.data(), jwtSecret.size());
    g_ai = std::make_shared<services::AiService>();
    g_agora = std::make_shared<services::AgoraService>(agoraId, agoraCert);
    g_fcm = std::make_shared<services::FcmService>(fcmProject, fcmJson);
    try {
        try {
            std::error_code logEc;
            std::filesystem::create_directories("./logs", logEc);
        } catch (...) {}
        if (std::filesystem::exists("./config.json")) {
            drogon::app().loadConfigFile("./config.json");
            LOG_INFO << "Loaded ./config.json";
        } else if (std::filesystem::exists("/app/config.json")) {
            drogon::app().loadConfigFile("/app/config.json");
            LOG_INFO << "Loaded /app/config.json";
        } else {
            LOG_FATAL << "config.json not found at ./config.json nor /app/config.json";
            return 1;
        }
    } catch (const std::exception& e) {
        LOG_FATAL << "Failed to load config.json: " << e.what();
        return 1;
    }
    {
        const char* llEnv = std::getenv("LOG_LEVEL");
        if (llEnv && *llEnv) {
            std::string lvl;
            lvl.reserve(8);
            for (const char* p = llEnv; *p && lvl.size() < 8; ++p) {
                lvl.push_back(static_cast<char>(std::toupper(static_cast<unsigned char>(*p))));
            }
            if (lvl == "TRACE") drogon::app().setLogLevel(trantor::Logger::kTrace);
            else if (lvl == "DEBUG") drogon::app().setLogLevel(trantor::Logger::kDebug);
            else if (lvl == "INFO") drogon::app().setLogLevel(trantor::Logger::kInfo);
            else if (lvl == "WARN") drogon::app().setLogLevel(trantor::Logger::kWarn);
            else if (lvl == "ERROR") drogon::app().setLogLevel(trantor::Logger::kError);
            else if (lvl == "FATAL") drogon::app().setLogLevel(trantor::Logger::kFatal);
            LOG_WARN << "LOG_LEVEL override applied: " << lvl;
        }
    }
    {
        const char* dbUrlEnv = std::getenv("DATABASE_URL");
        std::string connInfo;
        if (dbUrlEnv && std::string(dbUrlEnv).size() > 10) {
            std::string url = dbUrlEnv;
            if (url.rfind("postgres://", 0) != 0 && url.rfind("postgresql://", 0) != 0) {
                LOG_FATAL << "DATABASE_URL must start with postgres:// or postgresql:// — refusing to start";
                return 1;
            }
            std::string query;
            auto qpos = url.find('?');
            if (qpos != std::string::npos) { query = url.substr(qpos+1); url = url.substr(0, qpos); }
            auto atPos = url.find('@');
            auto protoPos = url.find("://");
            std::string userPass, hostPort, dbname;
            if (protoPos != std::string::npos && atPos != std::string::npos) {
                userPass = url.substr(protoPos+3, atPos - (protoPos+3));
                auto slashPos = url.find('/', atPos);
                if (slashPos != std::string::npos) {
                    hostPort = url.substr(atPos+1, slashPos - (atPos+1));
                    dbname = url.substr(slashPos+1);
                }
            }
            std::string user, pass, host, port="5432";
            auto colon = userPass.find(':');
            if (colon != std::string::npos) { user = userPass.substr(0,colon); pass = userPass.substr(colon+1); } else user = userPass;
            user = urlDecodeUserinfo(user);
            pass = urlDecodeUserinfo(pass);
            auto c2 = hostPort.find(':');
            if (c2 != std::string::npos) { host = hostPort.substr(0,c2); port = hostPort.substr(c2+1); } else host = hostPort;
            bool isNeon = host.find("neon.tech") != std::string::npos || query.find("neon") != std::string::npos;
            std::string sslMode;
            const auto sslPos = query.find("sslmode=");
            if (sslPos != std::string::npos) {
                const auto valueStart = sslPos + 8;
                const auto valueEnd = query.find('&', valueStart);
                const std::string requested = query.substr(
                    valueStart, valueEnd == std::string::npos ? std::string::npos : valueEnd - valueStart);
                static const std::unordered_set<std::string> allowedSslModes = {
                    "disable", "allow", "prefer", "require", "verify-ca", "verify-full"
                };
                if (allowedSslModes.find(requested) != allowedSslModes.end()) sslMode = requested;
            }
            if (isNeon) sslMode = "require";
            if (sslMode.empty()) {
                // libpq defaults to "prefer", which silently falls back to
                // plaintext on a MITM. Require TLS for anything that is not a
                // local/docker/private address; local Postgres has no cert.
                // 172.16.0.0/12 only (172.16-172.31): a bare "172." prefix
                // also matched public 172.32+ addresses and dropped TLS.
                auto is172Private = [](const std::string& h) {
                    if (h.rfind("172.", 0) != 0) return false;
                    const auto dot = h.find('.', 4);
                    if (dot == std::string::npos) return false;
                    int octet = 0;
                    for (size_t i = 4; i < dot; ++i) {
                        if (h[i] < '0' || h[i] > '9') return false;
                        octet = octet * 10 + (h[i] - '0');
                    }
                    return octet >= 16 && octet <= 31;
                };
                const bool localHost =
                    host == "localhost" || host == "127.0.0.1" || host == "::1" ||
                    host == "host.docker.internal" || host == "host.containers.internal" ||
                    host == "db" || host.rfind("10.", 0) == 0 ||
                    host.rfind("192.168.", 0) == 0 || is172Private(host);
                if (!localHost) sslMode = "require";
            }
            const bool portOk = !port.empty() && port.size() <= 5 &&
                port.find_first_not_of("0123456789") == std::string::npos;
            connInfo = "host=" + escapeConnArg(host) + " port=" + (portOk ? port : std::string("5432")) + " dbname=" + escapeConnArg(dbname) + " user=" + escapeConnArg(user) + " password=" + escapeConnArg(pass);
            if (!sslMode.empty()) connInfo += " sslmode=" + sslMode;
            connInfo += isNeon ? " connect_timeout=30 keepalives=1 keepalives_idle=30" : " connect_timeout=10";
            const bool isPooled = host.find("-pooler.") != std::string::npos || query.find("pgbouncer") != std::string::npos;
            if (!isPooled) connInfo += " options='-c statement_timeout=30000 -c idle_in_transaction_session_timeout=30000'";
            LOG_INFO << "Creating DB client from DATABASE_URL host=" << host << " db=" << dbname << (isNeon ? " (Neon pooled, 30s timeout)" : "") << (isPooled ? " [pooler: no statement_timeout]" : " [direct: statement_timeout=30s]");
        } else {
            const char* pw = std::getenv("POSTGRES_PASSWORD");
            if (isProdEnv || !pw || std::string(pw).size() < 8) {
                LOG_FATAL << "DATABASE_URL is required (and POSTGRES_PASSWORD >=8 chars when falling back); refusing to start with baked-in credentials";
                return 1;
            }
            connInfo = "host=db port=5432 dbname=ghassanstore user=ghassan password=" + escapeConnArg(std::string(pw));
            LOG_WARN << "DATABASE_URL missing: using development-only local database credentials from POSTGRES_PASSWORD";
        }
        try {
            // Config owns DB_CONNS and already clamps it to 1..32 — the same
            // bound as kMaxDbConns — so consume that value instead of parsing
            // the variable a second time. The raw value is only inspected to
            // keep the explanatory warning when an operator oversubscribes.
            const int dbConns = ::utils::Config::instance().get().database.maxConnections;
            if (const char* envConns = std::getenv("DB_CONNS")) {
                try {
                    const int requested = std::stoi(envConns);
                    if (requested > kMaxDbConns) {
                        LOG_ERROR << "DB_CONNS=" << requested << " clamped to " << kMaxDbConns
                                  << ": every extra connection is a separate Postgres backend process"
                                     " (~5-8 MB each) and a managed plan will start terminating"
                                     " connections once its budget is exceeded";
                    } else if (requested < 1) {
                        LOG_ERROR << "Invalid DB_CONNS=" << requested << ", using " << dbConns;
                    }
                } catch (...) { LOG_ERROR << "Invalid DB_CONNS, using " << dbConns; }
            }
            g_db = drogon::orm::DbClient::newPgClient(connInfo, dbConns);
            LOG_INFO << "DB client created (" << dbConns << " conns) -> " << connInfo.substr(0, connInfo.find("password")) << "***";
            if (!connInfo.empty()) OPENSSL_cleanse(connInfo.data(), connInfo.size());
        } catch (const std::exception& e) {
            LOG_FATAL << "Failed to create DB client: " << e.what();
            return 1;
        }
    }
    if (!g_db) { LOG_FATAL << "DB client null after newPgClient"; return 1; }
    g_authService = std::make_shared<services::AuthService>(g_db, g_jwt);
    if (std::getenv("DROGON_THREADS")) {
        // Config owns DROGON_THREADS and clamps it to 1..32; when the variable
        // is absent we keep the hardware-aware default below.
        drogon::app().setThreadNum(::utils::Config::instance().get().server.drogonThreads);
    } else {
        // For Oracle Cloud Free Tier (2 vCPU): 2 I/O threads is optimal.
        // Drogon I/O threads should match physical cores, not over-subscribe.
        unsigned hc = std::thread::hardware_concurrency();
        if (hc >= 8) drogon::app().setThreadNum(6);
        else if (hc >= 4) drogon::app().setThreadNum(4);
        else drogon::app().setThreadNum(2); // 1-3 cores (e.g., Oracle Free Tier: 2 vCPU)
    }
    try {
        drogon::app().setClientMaxBodySize(17u * 1024u * 1024u);
        drogon::app().setClientMaxMemoryBodySize(1u * 1024u * 1024u);
    } catch (const std::exception& e) {
        // Startup-fail: silently keeping Drogon's default body limits would
        // invalidate every memory bound the Governor/queues rely on.
        LOG_FATAL << "Failed to set client body size limits: " << e.what();
        return 1;
    } catch (...) {
        LOG_FATAL << "Failed to set client body size limits: unknown error";
        return 1;
    }
    ::utils::Governor::instance().configureFromEnv();
    ::utils::WorkerPools::startAll();
    drogon::app().registerBeginningAdvice([]() {
        try {
            // Bound how much buffered log output a crash can lose.
            drogon::app().getLoop()->runEvery(1, [] { logSink().flush(); });
            drogon::app().getLoop()->runEvery(300, [] {
                if (!::utils::WorkerPools::analyticsPool().enqueue([] {
                        try { ChatWsController::periodicCleanup(); } catch (...) {}
                    }))
                    LOG_WARN << "main: chat periodic cleanup skipped (analytics queue full)";
                if (!::utils::WorkerPools::authPool().enqueue([] {
                        try { AuthController::periodicCleanup(); } catch (...) {}
                    }))
                    LOG_WARN << "main: auth periodic cleanup skipped (auth queue full)";
                if (!::utils::WorkerPools::metricsPool().enqueue([] {
                        batchedPrune(g_db, "push_tokens", "last_seen_at", "90 days", 5000, 20);
                    }))
                    LOG_WARN << "main: push_tokens prune skipped (metrics queue full)";
            });
            drogon::app().getLoop()->runEvery(30, [] {
                if (!::utils::WorkerPools::callPool().enqueue([] { CallController::expireStaleRingingCalls(); }))
                    LOG_WARN << "main: call expiry sweep skipped (call queue full)";
                // malloc_trim scans arenas: keep it off the main loop like
                // every sibling job in these timers.
                if (!::utils::WorkerPools::analyticsPool().enqueue([] { ::utils::MemoryManager::trim(false); }))
                    LOG_WARN << "main: memory trim skipped (analytics queue full)";
            });
            // Durable Redis view counter -> PostgreSQL. Redis keeps both pending
            // and in-flight deltas; each SQL update is guarded by a globally
            // monotonic batch sequence so duplicate/stale workers cannot apply
            // the same delta twice, even if an old worker resumes late.
            // Adaptive interval: 1s when busy (items pending), 5s when idle.
            // This reduces Redis load by ~80% during idle periods (~86k calls/day -> ~17k).
            static std::atomic<double> viewFlushIntervalSec{1.0};
            static std::chrono::steady_clock::time_point lastViewFlushCheck;
            // Use fixed 1s interval but skip work when idle to achieve adaptive behavior
            drogon::app().getLoop()->runEvery(1.0, [] {
                static std::atomic<bool> flushQueued{false};
                // Redis AOF can legitimately roll back its last fsync window.
                // Reconcile the global sequence against PostgreSQL whenever a
                // Redis failure/recovery is observed, not only when the key is
                // missing. This prevents existing-but-stale sequence keys from
                // causing every future batch to be rejected as an old replay.
                static std::atomic<unsigned long long> reconciledRedisHealthEpoch{0};
                bool expected = false;
                if (!flushQueued.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) return;
                const bool accepted = ::utils::WorkerPools::analyticsPool().enqueue([] {
                    // RAII: release the single-flight flag on EVERY exit path.
                    // The manual stores below missed any exception thrown
                    // outside the inner try (e.g. pendingReelViewCount), which
                    // wedged durable flushing for the process lifetime.
                    struct FlushGuard {
                        std::atomic<bool>& flag;
                        ~FlushGuard() { flag.store(false, std::memory_order_release); }
                    };
                    [[maybe_unused]] FlushGuard guard{flushQueued};
                    // Adaptive: skip when no pending views to reduce Redis load (~80% reduction when idle)
                    auto& redis = ::utils::RedisCache::instance();
                    if (redis.isAvailable()) {
                        long long pending = redis.pendingReelViewCount();
                        if (pending <= 0) {
                            return; // idle - skip this cycle (FlushGuard releases the flag)
                        }
                    }
                    try {
                        auto db = g_db ? g_db : drogon::app().getDbClient();
                        if (!db) throw std::runtime_error("database unavailable");

                        auto& redis = ::utils::RedisCache::instance();
                        if (!redis.isAvailable()) {
                            throw std::runtime_error("Redis unavailable before durable Reel sequence reconciliation");
                        }
                        const auto observedHealthEpoch = redis.healthEpoch();
                        if (observedHealthEpoch != reconciledRedisHealthEpoch.load(std::memory_order_acquire)) {
                            const auto highWater = db->execSqlSync(
                                "SELECT COALESCE((SELECT views_last_batch_seq FROM reels WHERE views_last_batch_seq IS NOT NULL ORDER BY views_last_batch_seq DESC LIMIT 1),0)::bigint AS max_seq");
                            const long long minimumSequence = highWater.empty()
                                ? 0LL : highWater[0]["max_seq"].as<long long>();
                            if (!redis.ensureReelViewSequenceAtLeast(minimumSequence)) {
                                throw std::runtime_error("could not reconcile durable Reel view batch sequence");
                            }
                            if (!redis.isAvailable()) {
                                throw std::runtime_error("Redis became unavailable during Reel sequence reconciliation");
                            }
                            // Another pooled command may report a Redis error
                            // concurrently with our successful sequence repair.
                            // Store the epoch observed before repair, not the
                            // latest value: if it changed, the next flush sees
                            // the mismatch and performs another safe reconciliation.
                            reconciledRedisHealthEpoch.store(observedHealthEpoch, std::memory_order_release);
                        }

                        bool sequenceNeedsInitialization = false;
                        std::vector<::utils::DurablePendingReelView> batch;
                        if (!redis.claimPendingReelViews(200, batch, sequenceNeedsInitialization)) {
                            if (!sequenceNeedsInitialization) {
                                throw std::runtime_error("Redis unavailable while claiming durable Reel views");
                            }
                            const auto highWater = db->execSqlSync(
                                "SELECT COALESCE((SELECT views_last_batch_seq FROM reels WHERE views_last_batch_seq IS NOT NULL ORDER BY views_last_batch_seq DESC LIMIT 1),0)::bigint AS max_seq");
                            const long long minimumSequence = highWater.empty()
                                ? 0LL : highWater[0]["max_seq"].as<long long>();
                            if (!redis.ensureReelViewSequenceAtLeast(minimumSequence)) {
                                throw std::runtime_error("could not initialize durable Reel view batch sequence");
                            }
                            sequenceNeedsInitialization = false;
                            if (!redis.claimPendingReelViews(200, batch, sequenceNeedsInitialization)) {
                                throw std::runtime_error("Redis Reel view claim failed after sequence initialization");
                            }
                        }

                        if (!batch.empty()) {
                            ::utils::JsonBuilder payloadB;
                            payloadB.beginArr();
                            for (const auto& item : batch) {
                                payloadB.beginObj().strField("reel_id", item.reelId)
                                        .intField("delta", item.delta)
                                        .intField("batch_sequence", item.batchSequence).endObj();
                            }
                            payloadB.endArr();
                            const std::string payload = payloadB.take();
                            // One bounded SQL update for up to 200 Reels. The
                            // per-Reel sequence predicate makes replay safe even
                            // if a previous commit succeeded but its Redis ack
                            // was interrupted.
                            db->execSqlSync(
                                "WITH deltas AS ("
                                "SELECT reel_id,delta,batch_sequence "
                                "FROM jsonb_to_recordset($1::jsonb) "
                                "AS x(reel_id text,delta bigint,batch_sequence bigint)) "
                                "UPDATE reels AS r "
                                "SET views_count=LEAST(2147483647::bigint,"
                                "COALESCE(r.views_count,0)::bigint+d.delta)::integer,"
                                "views_last_batch_seq=d.batch_sequence "
                                "FROM deltas d "
                                "WHERE r.id=d.reel_id AND r.is_deleted=false "
                                "AND r.views_last_batch_seq < d.batch_sequence",
                                payload);
                            if (!redis.acknowledgePendingReelViews(batch)) {
                                LOG_WARN << "Reel view batch acknowledgement deferred; "
                                         << batch.size() << " claimed items will be replayed safely";
                            }
                        }
                    } catch (const std::exception& e) {
                        LOG_WARN << "durable Reel view flush deferred for retry: " << e.what();
                    } catch (...) {
                        LOG_WARN << "durable Reel view flush deferred for retry: unknown error";
                    }
                });
                if (!accepted) flushQueued.store(false, std::memory_order_release);
            });
            drogon::app().getLoop()->runEvery(600, [] {
                if (!::utils::WorkerPools::mediaPool().enqueue([] { sweepStaleUploadTmp(); }))
                    LOG_WARN << "main: stale upload tmp sweep skipped (media queue full)";
                if (!::utils::WorkerPools::mediaPool().enqueue([] { MediaController::periodicCleanup(); }))
                    LOG_WARN << "main: media cleanup skipped (media queue full)";
            });
            drogon::app().getLoop()->runEvery(21600, [] {
                // Retention prunes are bulk DB work: shed them under overload
                // instead of crowding the analytics pool with request work.
                auto bulk = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Bulk);
                if (!bulk->admitted()) {
                    LOG_WARN << "main: 6h retention job skipped (bulk governor saturated)";
                    return;
                }
                if (!::utils::WorkerPools::analyticsPool().enqueue([bulk] {
                        // Batched: a single statement over a multi million row
                        // table blocks vacuum and floods the WAL.
                        batchedPrune(g_db, "analytics_events", "event_at", "18 months", 10000, 60);
                        batchedPrune(g_db, "calls", "created_at", "180 days", 5000, 20);
                        // analytics_events_daily was dropped in migration 31_drop_dead_objects.sql
                    }))
                    LOG_WARN << "main: 6h retention job skipped (analytics queue full)";
            });
            // Resume a bounded batch of pending moderation jobs left by a restart.
            drogon::app().getLoop()->runAfter(2.0, [] {
                ReelController::recoverPendingModeration();
                ProductController::recoverPendingModeration();
            });
            // Re-scan periodically so a large backlog and transient provider/pool
            // failures recover without requiring another process restart. Database
            // leases prevent duplicate provider work across overlapping scans.
            drogon::app().getLoop()->runEvery(60.0, [] {
                ReelController::recoverPendingModeration();
                ProductController::recoverPendingModeration();
            });
            // DB maintenance jobs (refresh-token cleanup, subscription expiry,
            // counter reconciliation) were seeded in migration 26 but nothing
            // ever invoked the dispatcher — merchants.has_subscription never
            // expired. Tick hourly; per-job intervals are enforced in SQL.
            auto runMaintenanceJobs = [] {
                auto bulk = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Bulk);
                if (!bulk->admitted()) {
                    LOG_WARN << "main: maintenance jobs skipped (bulk governor saturated)";
                    return;
                }
                if (!::utils::WorkerPools::analyticsPool().enqueue([bulk] {
                        try {
                            if (g_db) g_db->execSqlSync("SELECT job,rows_affected,outcome FROM run_due_maintenance_jobs()");
                        } catch (const std::exception& e) {
                            LOG_WARN << "main: run_due_maintenance_jobs failed: " << e.what();
                        } catch (...) {}
                    }))
                    LOG_WARN << "main: maintenance jobs skipped (analytics queue full)";
            };
            drogon::app().getLoop()->runAfter(30.0, runMaintenanceJobs);
            drogon::app().getLoop()->runEvery(3600, runMaintenanceJobs);
            // Expire pending orders older than 24h so their stock reservation
            // cannot park a product's inventory forever (restock inside).
            drogon::app().getLoop()->runAfter(60.0, [] { OrderController::expireStalePendingOrders(); });
            drogon::app().getLoop()->runEvery(900.0, [] { OrderController::expireStalePendingOrders(); });
        } catch (...) {}
    });
    LOG_INFO << "WorkerPools effective capacity cpu=" << ::utils::WorkerPools::cpuPool().capacity()
             << " critical=" << ::utils::WorkerPools::criticalPool().capacity()
             << " read=" << ::utils::WorkerPools::readPool().capacity()
             << " chat=" << ::utils::WorkerPools::chatPool().capacity()
             << " notif=" << ::utils::WorkerPools::notificationPool().capacity()
             << " media=" << ::utils::WorkerPools::mediaPool().capacity()
             << " webhook=" << ::utils::WorkerPools::webhookPool().capacity()
             << " ai=" << ::utils::WorkerPools::aiPool().capacity()
             << " auth=" << ::utils::WorkerPools::authPool().capacity()
             << " analytics=" << ::utils::WorkerPools::analyticsPool().capacity();
    LOG_INFO << "WorkerPools started (cpu/critical/read/chat/notif/media/webhook/ai/auth/analytics) + LRU ready "
               << (::utils::RedisCache::instance().isAvailable() ? " + Redis L2" : " (in-memory only)");
    {
        const int pbkdf2Iters = services::PasswordService::configuredIterations();
#ifdef HAVE_ARGON2
        // New hashes are Argon2id; PBKDF2 only verifies legacy rows, so the
        // iteration warning (and its CPU rationale) would be misleading.
        LOG_INFO << "Argon2id password hashing enabled (legacy PBKDF2 iterations=" << pbkdf2Iters << ")";
#else
        if (pbkdf2Iters < 600000) {
            LOG_WARN << "PBKDF2_ITERATIONS=" << pbkdf2Iters
                     << " is below the OWASP recommendation of 600000 for PBKDF2-HMAC-SHA256."
                     << " Password hashing is the most expensive operation the backend performs and it"
                     << " dominates CPU usage on a small instance, so the value is lowered on purpose."
                     << " Accounts hashed with fewer iterations are upgraded automatically on their"
                     << " next successful login, so the setting can be raised again at any time.";
        } else {
            LOG_INFO << "PBKDF2 iterations: " << pbkdf2Iters;
        }
#endif
    }
    static const bool g_isDev = []{
        const char* v = std::getenv("ENV");
        return v && std::string(v) == "dev";
    }();
    drogon::app().setTermSignalHandler([]{
        LOG_INFO << "SIGTERM received — stopping worker pools";
        logSink().flush();
        ::utils::WorkerPools::stopAll();
        // Do not run static destructors: AsyncWorker detaches tasks that
        // exceeded the drain deadline, and those still reference g_db,
        // g_ai, the logger etc. Exiting here avoids a use-after-free at
        // shutdown (the DB rolls back any in-flight transaction).
        std::_Exit(0);
    });
    drogon::app().setIntSignalHandler([]{
        LOG_INFO << "SIGINT received — stopping worker pools";
        logSink().flush();
        ::utils::WorkerPools::stopAll();
        std::_Exit(0);
    });
    static std::atomic<unsigned long long> g_corrSeq{0};
    drogon::app().registerPostHandlingAdvice([](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp){
        std::string corr = req->getHeader("X-Correlation-ID");
        if (corr.empty()) corr = req->getHeader("X-Request-ID");
        const bool corrValid = !corr.empty() && corr.size() <= 128 &&
            corr.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._-") == std::string::npos;
        if (!corrValid) {
            char buf[40];
            const auto seq = g_corrSeq.fetch_add(1, std::memory_order_relaxed);
            const auto us = std::chrono::duration_cast<std::chrono::microseconds>(
                                std::chrono::system_clock::now().time_since_epoch())
                                .count();
            std::snprintf(buf, sizeof(buf), "%llx%08llx",
                          static_cast<unsigned long long>(us),
                          static_cast<unsigned long long>(seq & 0xffffffffULL));
            corr.assign(buf);
        }
        resp->addHeader("X-Request-ID", corr);
        const std::string origin = req->getHeader("Origin");
        const bool dev = g_isDev;
        const bool productionOrigin =
            origin == "https://ghassanstore.ma" ||
            origin == "https://www.ghassanstore.ma" ||
            origin == "https://api.ghassanstore.ma";
        auto isLocalhostOrigin = [](const std::string& o) {
            constexpr char kPrefix[] = "http://localhost";
            constexpr size_t kLen = sizeof(kPrefix) - 1;
            if (o.rfind(kPrefix, 0) != 0) return false;
            if (o.size() == kLen) return true;
            char c = o[kLen];
            return c == ':' || c == '/';
        };
        auto isPrivateLanOrigin = [](const std::string& o) {
            constexpr char kPrefix[] = "http://192.168.";
            constexpr size_t kLen = sizeof(kPrefix) - 1;
            if (o.rfind(kPrefix, 0) != 0) return false;
            size_t i = kLen;
            bool hasDigit = false;
            while (i < o.size() && ((o[i] >= '0' && o[i] <= '9') || o[i] == '.')) {
                if (o[i] >= '0' && o[i] <= '9') hasDigit = true;
                ++i;
            }
            if (!hasDigit) return false;
            if (i == o.size()) return true;
            return o[i] == ':' || o[i] == '/';
        };
        auto extractHost = [](const std::string& o) -> std::string {
            auto protoEnd = o.find("://");
            if (protoEnd == std::string::npos) return "";
            auto hostStart = protoEnd + 3;
            auto pathStart = o.find('/', hostStart);
            auto hostEnd = (pathStart != std::string::npos) ? pathStart : o.size();
            return o.substr(hostStart, hostEnd - hostStart);
        };
        auto hostMatchesSuffix = [](const std::string& host, const std::string& suffix) -> bool {
            if (host.size() <= suffix.size()) return host == suffix;
            if (host.compare(host.size() - suffix.size(), suffix.size(), suffix) != 0) return false;
            return host[host.size() - suffix.size() - 1] == '.';
        };
        const std::string originHost = extractHost(origin);
        const bool developmentOrigin = dev && (
            hostMatchesSuffix(originHost, "trycloudflare.com") ||
            hostMatchesSuffix(originHost, "ngrok-free.dev") ||
            hostMatchesSuffix(originHost, "ngrok.io") ||
            isLocalhostOrigin(origin) ||
            isPrivateLanOrigin(origin));
        const bool allowed = origin.empty() || productionOrigin || developmentOrigin;
        if (!origin.empty() && allowed) {
            resp->addHeader("Access-Control-Allow-Origin", origin);
            resp->addHeader("Vary", "Origin");
            resp->addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
            resp->addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Requested-With, X-Correlation-ID, X-Request-ID");
            resp->addHeader("Access-Control-Allow-Credentials", "true");
            resp->addHeader("Access-Control-Max-Age", "86400");
            resp->addHeader("Access-Control-Expose-Headers", "X-Next-Cursor, X-Has-More, X-Total-Count, X-Prefetch-Next, X-Nginx-Cache");
        }
        resp->addHeader("X-Content-Type-Options", "nosniff");
        resp->addHeader("X-Frame-Options", "DENY");
        if (req->method() == drogon::Options) {
            bool methodOk = true;
            const std::string acrm = req->getHeader("Access-Control-Request-Method");
            if (!acrm.empty()) {
                methodOk = (acrm == "GET" || acrm == "POST" || acrm == "PUT" ||
                            acrm == "PATCH" || acrm == "DELETE" || acrm == "OPTIONS");
            }
            if (allowed && methodOk) resp->setStatusCode(drogon::k204NoContent);
        }
    });
    LOG_INFO << "GhassanStore Backend starting — JWT, FCM(drogon::HttpClient), NVIDIA+Gemini AI, Agora only";
    drogon::app().run();
    return 0;
}
