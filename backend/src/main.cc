#include <drogon/drogon.h>
#include <drogon/utils/Utilities.h>
#include "services/AuthService.h"
#include "services/FcmService.h"
#include "services/GroqService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include "utils/Globals.h"
#include "utils/AsyncWorker.h"
#include "utils/WorkerPools.h"
#include "utils/Cache.h"
#include "controllers/AuthController.h"
#include "controllers/ChatWsController.h"
#include "controllers/MediaController.h"
#include "controllers/CallController.h"
#include <memory>
#include <cstdlib>
#include <chrono>
#include <filesystem>
#include <thread>
#include <atomic>
#include <mutex>
#include <string>
#include <cstdio>

static bool envFlag(const char* name) {
    const char* v = std::getenv(name);
    return v != nullptr && *v != '\0';
}

// Hard ceiling for the Postgres connection pool. Each connection is a real
// backend process on the server, so a runaway value does not just waste memory
// here: the managed provider starts terminating connections once its own budget
// is exhausted, which shows up as a mass "SSL SYSCALL error: EOF" and a total
// API outage. A mobile API backed by a small instance needs a handful.
static constexpr int kMaxDbConns = 32;

// Window used by the log flood guard in main().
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
std::shared_ptr<services::GroqService> g_groq;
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

int main() {

    // The container's stdout is a pipe, and libstdc++ fully buffers a piped
    // stdout. Without this, every INFO/WARN/ERROR line produced by trantor sits
    // in the process buffer and `docker compose logs backend` stays empty until
    // the process dies. Line buffering makes the log stream actually observable.
    setvbuf(stdout, nullptr, _IOLBF, 0);
    setvbuf(stderr, nullptr, _IOLBF, 0);

    // Flood guard. One transient database outage made trantor emit 35,700
    // identical "Failed to create Postgres connection" lines in 82 seconds
    // (7.8 MB), which buried every other signal an operator needs. Repeated
    // identical lines are collapsed to one line plus a periodic count; every
    // distinct line is still emitted verbatim.
    {
        static std::mutex logMx;
        static std::string lastLine;
        static unsigned long long dupes = 0;
        static std::chrono::steady_clock::time_point lastAt;
        trantor::Logger::setOutputFunction(
            [](const char* msg, const uint64_t len) {
                std::string line(msg, len);
                while (!line.empty() && (line.back() == '\n' || line.back() == '\r'))
                    line.pop_back();
                std::lock_guard<std::mutex> lk(logMx);
                const auto now = std::chrono::steady_clock::now();
                if (!lastLine.empty() && line == lastLine) {
                    ++dupes;
                    if (now - lastAt < std::chrono::seconds(kLogFloodWindowSec))
                        return;
                    char buf[192];
                    std::snprintf(buf, sizeof(buf),
                                  "%s [flood-guard] %llu identical lines suppressed\n",
                                  lastLine.c_str(), dupes);
                    std::fputs(buf, stdout);
                    std::fflush(stdout);
                    dupes = 0;
                    lastAt = now;
                    return;
                }
                if (dupes > 0) {
                    char buf[192];
                    std::snprintf(buf, sizeof(buf),
                                  "%s [flood-guard] %llu identical lines suppressed\n",
                                  lastLine.c_str(), dupes);
                    std::fputs(buf, stdout);
                    dupes = 0;
                }
                lastLine = std::move(line);
                lastAt = now;
                std::fwrite(msg, 1, static_cast<size_t>(len), stdout);
                std::fflush(stdout);
            },
            []() { std::fflush(stdout); });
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
    // P1-2.1: Fail-closed — treat every environment as production unless explicitly
    // set to "dev" or "staging". A missing or unrecognized ENV defaults to prod guards.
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
        // No usable JWT_SECRET. There is deliberately no built-in fallback
        // secret here: any string compiled into this binary is public to
        // anyone with the source, so a default would let them mint valid
        // tokens for any user whenever the variable is unset. Fail closed
        // in every environment, not just prod.
        LOG_FATAL << "JWT_SECRET missing or <32 chars — aborting (set 64 hex: openssl rand -hex 32)";
        return 1;
    }
    const char* eGroq = std::getenv("GROQ_API_KEY"); std::string groqKey = eGroq ? eGroq : "";
    const char* eAgora = std::getenv("AGORA_APP_ID"); std::string agoraId = eAgora ? eAgora : "";
    const char* eAgoraCert = std::getenv("AGORA_APP_CERTIFICATE"); std::string agoraCert = eAgoraCert ? eAgoraCert : "";
// No built-in project id: it must match the Firebase project the Android app
    // is actually registered against (see app/google-services.json project_id) and
    // the service account below. A wrong value makes AuthService reject valid
    // Firebase ID tokens and makes FCM sends target the wrong project.
    const char* eFcmProj = std::getenv("FCM_PROJECT_ID"); std::string fcmProject = eFcmProj ? eFcmProj : "";
    const char* eFcmJson = std::getenv("FCM_SERVICE_ACCOUNT_JSON"); std::string fcmJson = eFcmJson ? eFcmJson : "";
    if (fcmProject.empty()) {
        LOG_WARN << "FCM_PROJECT_ID not set — push notifications and Firebase login will be disabled";
    } else if (!fcmJson.empty()) {
        // Catch the mismatch that actually happened here: a service account
        // from one project with a project id from another.
        const std::string svcProjectField = "\"project_id\":\"";
        const size_t at = fcmJson.find(svcProjectField);
        if (at == std::string::npos) {
            const std::string spaced = "\"project_id\": \"";
            const size_t at2 = fcmJson.find(spaced);
            if (at2 != std::string::npos) {
                const std::string svcProject = fcmJson.substr(
                    at2 + spaced.size(),
                    fcmJson.find('"', at2 + spaced.size()) - (at2 + spaced.size()));
                if (!svcProject.empty() && svcProject != fcmProject) {
                    LOG_FATAL << "FCM_PROJECT_ID (" << fcmProject << ") does not match FCM_SERVICE_ACCOUNT_JSON project_id ("
                              << svcProject << ") — push and Firebase login would target the wrong project. Fix backend/.env.";
                    return 1;
                }
                LOG_INFO << "FCM project verified: " << fcmProject;
            }
        }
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

    g_jwt = std::make_shared<::utils::JwtUtil>(jwtSecret);
    g_groq = std::make_shared<services::GroqService>(groqKey);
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

    // LOG_LEVEL overrides the baked config level so production can run at WARN
    // without editing the image, and ops can still get INFO for one restart.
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
            bool needSSL = query.find("sslmode=require") != std::string::npos || isNeon;

            connInfo = "host=" + host + " port=" + port + " dbname=" + escapeConnArg(dbname) + " user=" + escapeConnArg(user) + " password=" + escapeConnArg(pass);
            if (needSSL) connInfo += " sslmode=require";

            connInfo += isNeon ? " connect_timeout=30 keepalives=1 keepalives_idle=30" : " connect_timeout=10";

            const bool isPooled = host.find("-pooler.") != std::string::npos || query.find("pgbouncer") != std::string::npos;
            if (!isPooled) connInfo += " options='-c statement_timeout=30000 -c idle_in_transaction_session_timeout=30000'";
            LOG_INFO << "Creating DB client from DATABASE_URL host=" << host << " db=" << dbname << (isNeon ? " (Neon pooled, 30s timeout)" : "") << (isPooled ? " [pooler: no statement_timeout]" : " [direct: statement_timeout=30s]");
        } else {
            // No DATABASE_URL. Never fall back to a compiled-in credential.
            // Read the password from the environment so local docker-compose
            // runs work, but fail closed if even that is missing.
            const char* pw = std::getenv("POSTGRES_PASSWORD");
            if (isProdEnv || !pw || std::string(pw).size() < 8) {
                LOG_FATAL << "DATABASE_URL is required (and POSTGRES_PASSWORD >=8 chars when falling back); refusing to start with baked-in credentials";
                return 1;
            }
            connInfo = "host=db port=5432 dbname=ghassanstore user=ghassan password=" + std::string(pw);
            LOG_WARN << "DATABASE_URL missing: using development-only local database credentials from POSTGRES_PASSWORD";
        }
        try {

            int dbConns = 10;
            if (const char* envConns = std::getenv("DB_CONNS")) {
                try {
                    dbConns = std::stoi(envConns);
                    if (dbConns < 1) dbConns = 1;
                    if (dbConns > kMaxDbConns) {
                        LOG_ERROR << "DB_CONNS=" << dbConns << " clamped to " << kMaxDbConns
                                  << ": every extra connection is a separate Postgres backend process"
                                     " (~5-8 MB each) and a managed plan will start terminating"
                                     " connections once its budget is exceeded";
                        dbConns = kMaxDbConns;
                    }
                } catch (...) { LOG_ERROR << "Invalid DB_CONNS, using 10"; dbConns = 10; }
            }
            g_db = drogon::orm::DbClient::newPgClient(connInfo, dbConns);
            LOG_INFO << "DB client created (" << dbConns << " conns) -> " << connInfo.substr(0, connInfo.find("password")) << "***";
        } catch (const std::exception& e) {
            LOG_FATAL << "Failed to create DB client: " << e.what();
            return 1;
        }
    }
    if (!g_db) { LOG_FATAL << "DB client null after newPgClient"; return 1; }
    g_authService = std::make_shared<services::AuthService>(g_db, g_jwt);

    if (const char* envThreads = std::getenv("DROGON_THREADS")) {
        try { int t = std::stoi(envThreads); if(t>=1 && t<=32) drogon::app().setThreadNum(t); } catch(...){ LOG_ERROR<<"Invalid DROGON_THREADS, using default"; }
    } else {
        unsigned hc = std::thread::hardware_concurrency();
        if (hc >= 8) drogon::app().setThreadNum(6);
        else if (hc >= 4) drogon::app().setThreadNum(4);
        else if (hc >= 2) drogon::app().setThreadNum(4);
        else drogon::app().setThreadNum(2);
    }
    try {
        drogon::app().setClientMaxBodySize(17u * 1024u * 1024u);
        drogon::app().setClientMaxMemoryBodySize(1u * 1024u * 1024u);
    } catch (...) {}

    ::utils::WorkerPools::startAll();

    drogon::app().registerBeginningAdvice([]() {
        try {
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
                        try {
                            if (g_db) g_db->execSqlSync(
                                "DELETE FROM push_tokens WHERE last_seen_at < NOW() - INTERVAL '90 days'");
                        } catch (...) {}
                    }))
                    LOG_WARN << "main: push_tokens prune skipped (metrics queue full)";
            });
            // P2.1: Periodic sweep of stale ringing calls every 30s independently of incoming requests
            drogon::app().getLoop()->runEvery(30, [] {
                if (!::utils::WorkerPools::callPool().enqueue([] { CallController::expireStaleRingingCalls(); }))
                    LOG_WARN << "main: call expiry sweep skipped (call queue full)";
            });
            drogon::app().getLoop()->runEvery(600, [] {
                if (!::utils::WorkerPools::mediaPool().enqueue([] { sweepStaleUploadTmp(); }))
                    LOG_WARN << "main: stale upload tmp sweep skipped (media queue full)";
                if (!::utils::WorkerPools::mediaPool().enqueue([] { MediaController::periodicCleanup(); }))
                    LOG_WARN << "main: media cleanup skipped (media queue full)";
            });
            drogon::app().getLoop()->runEvery(21600, [] {
                if (!::utils::WorkerPools::analyticsPool().enqueue([] {
                        if (!g_db) return;
                        try {
                            g_db->execSqlSync("DELETE FROM analytics_events WHERE event_at < NOW() - INTERVAL '18 months'");
                        } catch (const std::exception& e) {
                            LOG_WARN << "main: analytics_events prune failed: " << e.what();
                        }
                        try {
                            g_db->execSqlSync("DELETE FROM calls WHERE created_at < NOW() - INTERVAL '180 days'");
                        } catch (const std::exception& e) {
                            LOG_WARN << "main: calls prune failed: " << e.what();
                        }
                        try {
                            g_db->execSqlSync(
                                "INSERT INTO analytics_events_daily (day, merchant_id, event_type, n) "
                                "SELECT (e.event_at AT TIME ZONE 'UTC')::date, p.merchant_id, e.event_type, "
                                "       COUNT(*) "
                                "FROM analytics_events e JOIN products p ON p.id = e.product_id "
                                "WHERE e.product_id IS NOT NULL "
                                "  AND e.event_at >= COALESCE((SELECT MAX(day) + INTERVAL '1 day' FROM analytics_events_daily), DATE '2000-01-01') "
                                "  AND e.event_at >= NOW() - INTERVAL '7 days' "
                                "GROUP BY 1,2,3 "
                                "ON CONFLICT (day, merchant_id, event_type) DO UPDATE "
                                "SET n = EXCLUDED.n");
                            g_db->execSqlSync("ANALYZE analytics_events_daily;");
                        } catch (const std::exception& e) {
                            LOG_WARN << "main: analytics_events_daily rollup failed: " << e.what();
                        }
                    }))
                    LOG_WARN << "main: 6h retention job skipped (analytics queue full)";
            });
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

    static const bool g_isDev = []{
        const char* v = std::getenv("ENV");
        return v && std::string(v) == "dev";
    }();

    drogon::app().setTermSignalHandler([]{
        LOG_INFO << "SIGTERM received — stopping worker pools";
        ::utils::WorkerPools::stopAll();
        drogon::app().quit();
    });
    drogon::app().setIntSignalHandler([]{
        LOG_INFO << "SIGINT received — stopping worker pools";
        ::utils::WorkerPools::stopAll();
        drogon::app().quit();
    });

    // Correlation id: counter+clock beats a uuid here (no OpenSSL RNG, no locks) and
    // stays unique per process, which is all a trace id needs.
    static std::atomic<unsigned long long> g_corrSeq{0};
    drogon::app().registerPostHandlingAdvice([](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp){

        std::string corr = req->getHeader("X-Correlation-ID");
        if (corr.empty()) corr = req->getHeader("X-Request-ID");

        if (corr.empty() || corr.size() > 128 || corr.find('\r') != std::string::npos || corr.find('\n') != std::string::npos) {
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

    LOG_INFO << "GhassanStore Backend starting — JWT, FCM(libcurl), Groq, Agora only";
    drogon::app().run();
    return 0;
}
