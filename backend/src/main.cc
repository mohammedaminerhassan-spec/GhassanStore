#include <drogon/drogon.h>
#include <drogon/utils/Utilities.h>
#include "services/AuthService.h"
#include "services/FcmService.h"
#include "services/GeminiService.h"
#include "services/GroqService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include "utils/Globals.h"
#include "utils/AsyncWorker.h"
#include "utils/WorkerPools.h"
#include "utils/Cache.h"
#include <memory>
#include <cstdlib>
#include <chrono>
#include <filesystem>

// P1 FIX: startup sweeper — chunked/resumable uploads stage *.part files under
// uploads/tmp; a crash leaves orphans that would pile up forever. Delete
// *.part files older than 24h at startup. Best-effort: never fatal, never
// touches finished objects (only *.part in tmp dirs).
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

// Global smart pointers — no leaks
std::shared_ptr<::utils::JwtUtil> g_jwt;
std::shared_ptr<services::AuthService> g_authService;
std::shared_ptr<services::FcmService> g_fcm;
std::shared_ptr<services::GeminiService> g_gemini;
std::shared_ptr<services::GroqService> g_groq;
std::shared_ptr<services::AgoraService> g_agora;
std::shared_ptr<drogon::orm::DbClient> g_db;

// P0 FIX: libpq keyword/value connInfo breaks on space/quote in password.
// Quote values with single quotes, escaping backslash and single-quote.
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

// P1 FIX: فك ترميز %XX في user/pass من DATABASE_URL — باسورد فيه @/%/space
// كان يكسر التحليل اليدوي (atPos/hostPort) فيفشل الإقلاع بصمت.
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
    // Env — fail-closed for JWT (64 hex = 32 bytes, OWASP strong)
    const char* jwtEnv = std::getenv("JWT_SECRET");
    std::string jwtSecret;
    if (jwtEnv && std::string(jwtEnv).size() >= 64) jwtSecret = jwtEnv;
    else if (jwtEnv && std::string(jwtEnv).size() >= 32) {
        LOG_WARN << "JWT_SECRET is 32-63 chars — weak, please rotate to 64 hex (openssl rand -hex 32)";
        jwtSecret = jwtEnv;
        const char* envVal = std::getenv("ENV");
        bool isProd = envVal && std::string(envVal)=="prod";
        if (isProd || std::getenv("RENDER") || std::getenv("ORACLE_CLOUD")) {
            LOG_FATAL << "JWT_SECRET must be >=64 hex in prod — aborting (openssl rand -hex 32)";
            return 1;
        }
    } else {
        const char* envVal = std::getenv("ENV");
        bool isProd = envVal && std::string(envVal)=="prod";
        if (isProd || std::getenv("RENDER") || std::getenv("ORACLE_CLOUD")) {
            LOG_FATAL << "JWT_SECRET missing or <32 chars — aborting (set 64 hex)";
            return 1;
        }
        jwtSecret = jwtEnv ? std::string(jwtEnv) : "dev_jwt_secret_change_in_prod_must_be_64_hex_0123456789abcdef0123456789ab";
        LOG_WARN << "Using dev JWT_SECRET — generate 64 hex for prod: openssl rand -hex 32";
    }
    const char* eGemini = std::getenv("GEMINI_API_KEY"); std::string geminiKey = eGemini ? eGemini : "";
    const char* eGroq = std::getenv("GROQ_API_KEY"); std::string groqKey = eGroq ? eGroq : "";
    const char* eAgora = std::getenv("AGORA_APP_ID"); std::string agoraId = eAgora ? eAgora : "";
    const char* eAgoraCert = std::getenv("AGORA_APP_CERTIFICATE"); std::string agoraCert = eAgoraCert ? eAgoraCert : "";
    const char* eFcmProj = std::getenv("FCM_PROJECT_ID"); std::string fcmProject = eFcmProj ? eFcmProj : "ghassanstore-1c431";
    const char* eFcmJson = std::getenv("FCM_SERVICE_ACCOUNT_JSON"); std::string fcmJson = eFcmJson ? eFcmJson : "";
    const char* ePayId = std::getenv("PAYPAL_CLIENT_ID"); std::string paypalId = ePayId ? ePayId : "";
    const char* ePaySecret = std::getenv("PAYPAL_SECRET"); std::string paypalSecret = ePaySecret ? ePaySecret : "";
    const char* ePayMode = std::getenv("PAYPAL_MODE"); std::string paypalMode = ePayMode ? ePayMode : "sandbox";
    const char* ePayWebhook = std::getenv("PAYPAL_WEBHOOK_ID"); std::string paypalWebhookId = ePayWebhook ? ePayWebhook : "";
    if (paypalId.empty() || paypalSecret.empty()) {
        LOG_WARN << "PAYPAL_CLIENT_ID/SECRET not set — payments will be disabled (set in .env for prod)";
    } else {
        LOG_INFO << "PayPal configured (" << paypalMode << ", webhook " << (paypalWebhookId.empty()?"none":"set") << ")";
    }

    // Init global services with shared_ptr
    g_jwt = std::make_shared<::utils::JwtUtil>(jwtSecret);
    g_gemini = std::make_shared<services::GeminiService>(geminiKey);
    g_groq = std::make_shared<services::GroqService>(groqKey);
    g_agora = std::make_shared<services::AgoraService>(agoraId, agoraCert);
    g_fcm = std::make_shared<services::FcmService>(fcmProject, fcmJson);

    // Drogon setup — try both relative and absolute paths
    try {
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

    // Attach DB client from DATABASE_URL. Production must never use source-controlled credentials.
    {
        const char* dbUrlEnv = std::getenv("DATABASE_URL");
        std::string connInfo;
        if (dbUrlEnv && std::string(dbUrlEnv).size() > 10) {
            // Parse postgresql://user:pass@host:port/dbname?sslmode=require&pgbouncer=true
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
            // P1 FIX: فك %XX قبل البناء (user/pass قد يحملان @/% مرمزة).
            user = urlDecodeUserinfo(user);
            pass = urlDecodeUserinfo(pass);
            auto c2 = hostPort.find(':');
            if (c2 != std::string::npos) { host = hostPort.substr(0,c2); port = hostPort.substr(c2+1); } else host = hostPort;
            bool isNeon = host.find("neon.tech") != std::string::npos || query.find("neon") != std::string::npos;
            bool needSSL = query.find("sslmode=require") != std::string::npos || isNeon;
            // URL decode user/pass minimally
            connInfo = "host=" + host + " port=" + port + " dbname=" + escapeConnArg(dbname) + " user=" + escapeConnArg(user) + " password=" + escapeConnArg(pass);
            if (needSSL) connInfo += " sslmode=require";
            // Neon pooler + scale-to-zero يحتاج timeout أطول (cold start 5s)
            connInfo += isNeon ? " connect_timeout=30 keepalives=1 keepalives_idle=30" : " connect_timeout=10";
            // Neon pooler (pgbouncer) REJECTS startup options like statement_timeout:
            // "unsupported startup parameter in options ... remove this parameter".
            // Drogon newPgClient auto-reconnects forever, so a rejected startup
            // package hangs every execSqlSync (nginx 504). Set timeouts per-query
            // with SET LOCAL inside transactions instead (see controllers).
            const bool isPooled = isNeon || host.find("-pooler.") != std::string::npos || query.find("pgbouncer") != std::string::npos;
            if (!isPooled) connInfo += " options='-c statement_timeout=30000 -c idle_in_transaction_session_timeout=30000'";
            LOG_INFO << "Creating DB client from DATABASE_URL host=" << host << " db=" << dbname << (isNeon ? " (Neon pooled, 30s timeout)" : "");
        } else {
            const char* env = std::getenv("ENV");
            const bool isProd = env && std::string(env) == "prod";
            if (isProd) {
                LOG_FATAL << "DATABASE_URL is required in production; refusing to start with source-controlled credentials";
                return 1;
            }
            connInfo = "host=db port=5432 dbname=ghassanstore user=ghassan password=dev_only_change_me";
            LOG_WARN << "DATABASE_URL missing: using development-only local database credentials";
        }
        try {
            int dbConns = 10;
            if (const char* envConns = std::getenv("DB_CONNS")) { try{ dbConns = std::stoi(envConns); if(dbConns<1) dbConns=1; if(dbConns>50) dbConns=50; } catch(...){ LOG_ERROR<<"Invalid DB_CONNS, using 10"; } }
            g_db = drogon::orm::DbClient::newPgClient(connInfo, dbConns);
            LOG_INFO << "DB client created (" << dbConns << " conns, RAM-aware) -> " << connInfo.substr(0, connInfo.find("password")) << "***";
            // P0 FIX: Neon pooler مشترك — أكثر من 10 كونيكسيون لكل نسخة يستنزف
            // الحد تحت التوسع (2 replicas × 16 = 32). لا ترفع بلا benchmark §18.
            if (dbConns > 10) LOG_WARN << "DB_CONNS=" << dbConns << " exceeds Neon-safe default 10 — monitor pool wait before scaling";
        } catch (const std::exception& e) {
            LOG_FATAL << "Failed to create DB client: " << e.what();
            return 1;
        }
    }
    if (!g_db) { LOG_FATAL << "DB client null after newPgClient"; return 1; }
    g_authService = std::make_shared<services::AuthService>(g_db, g_jwt);
    // P1 FIX (documented in config.json.template): config.json
    // number_of_threads is only the fallback — DROGON_THREADS env wins here
    // (CPU_THREADS tunes WorkerPools instead, not the reactors).
    // Oracle Free 2 OCPU/12GB — حتى مع 2 cores نحتاج 4 threads للـ WS لأنها I/O bound
    // لـ 50k concurrent WS: 4 threads * 16384 = 65536, 6 threads = 98304
    if (const char* envThreads = std::getenv("DROGON_THREADS")) {
        try { int t = std::stoi(envThreads); if(t>=1 && t<=32) drogon::app().setThreadNum(t); } catch(...){ LOG_ERROR<<"Invalid DROGON_THREADS, using default"; }
    } else {
        unsigned hc = std::thread::hardware_concurrency();
        if (hc >= 8) drogon::app().setThreadNum(6);
        else if (hc >= 4) drogon::app().setThreadNum(4);
        else if (hc >= 2) drogon::app().setThreadNum(4); // Oracle Free A1 Flex 2 OCPU => 4 threads I/O
        else drogon::app().setThreadNum(2);
    }
    // Start segregated worker pools — per spec B.2 (5 pools)
    ::utils::WorkerPools::startAll();
    // P1 FIX: drop crashed-upload orphans before serving traffic.
    sweepStaleUploadTmp();
    // P0 FIX: startup diagnostics — اطبع السعة الفعلية الفائزة (بعد clamp)
    // حتى لا يكذب docker-compose على الأوپيراتور. مصدر الحقيقة هو هنا.
    LOG_INFO << "WorkerPools effective capacity cpu=" << ::utils::WorkerPools::cpuPool().capacity()
             << " critical=" << ::utils::WorkerPools::criticalPool().capacity()
             << " notif=" << ::utils::WorkerPools::notificationPool().capacity()
             << " media=" << ::utils::WorkerPools::mediaPool().capacity()
             << " webhook=" << ::utils::WorkerPools::webhookPool().capacity()
             << " ai=" << ::utils::WorkerPools::aiPool().capacity()
             << " analytics=" << ::utils::WorkerPools::analyticsPool().capacity();
    LOG_INFO << "WorkerPools started (cpu/critical/notif/media/webhook/ai/analytics) + LRU ready "
               << (::utils::RedisCache::instance().isAvailable() ? " + Redis L2" : " (in-memory only)");
    // Cache ENV value once at startup for per-request handlers (std::getenv is not thread-safe).
    static const bool g_isDev = []{
        const char* v = std::getenv("ENV");
        return v && std::string(v) == "dev";
    }();
    // Graceful shutdown via Drogon signal handlers — stop WorkerPools first so
    // in-flight tasks drain before Drogon tears down listeners and global
    // shared_ptrs.  The old std::atexit handler raced with reactor threads
    // that still held references to g_db etc.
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

    // CORS: browser origins are explicit; native Android requests usually omit Origin.
    drogon::app().registerPostHandlingAdvice([](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp){
        // Correlation: nginx forwards X-Correlation-ID when the caller sets one.
        // Guarantee EVERY response carries X-Request-ID (generate when absent) so
        // clients can quote it in bug reports and future log pipelines can join
        // nginx access logs ↔ backend logs on a single key.
        std::string corr = req->getHeader("X-Correlation-ID");
        if (corr.empty()) corr = req->getHeader("X-Request-ID");
        // P0 FIX: reflected header — strip CRLF injection (replace with fresh UUID).
        if (corr.empty() || corr.size() > 128 || corr.find('\r') != std::string::npos || corr.find('\n') != std::string::npos) corr = drogon::utils::getUuid();
        resp->addHeader("X-Request-ID", corr);
        const std::string origin = req->getHeader("Origin");
        const bool dev = g_isDev;
        const bool productionOrigin =
            origin == "https://ghassanstore.ma" ||
            origin == "https://www.ghassanstore.ma" ||
            origin == "https://api.ghassanstore.ma";
        // Development tunnels/local origins are accepted only when ENV=dev.
        // Never expose a wildcard tunnel-origin policy in production.
        // P1 FIX: boundary check — a plain "http://localhost" prefix match also
        // accepted "http://localhost.evil.com". Require end-of-string, ':' or
        // '/' right after the host.
        auto isLocalhostOrigin = [](const std::string& o) {
            constexpr char kPrefix[] = "http://localhost";
            constexpr size_t kLen = sizeof(kPrefix) - 1;
            if (o.rfind(kPrefix, 0) != 0) return false;
            if (o.size() == kLen) return true;
            char c = o[kLen];
            return c == ':' || c == '/';
        };
        // Extract hostname from origin URL for precise suffix matching.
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
            origin.rfind("http://192.168.", 0) == 0);
        const bool allowed = origin.empty() || productionOrigin || developmentOrigin;
        if (!origin.empty() && allowed) {
            resp->addHeader("Access-Control-Allow-Origin", origin);
            resp->addHeader("Vary", "Origin");
            // P1 FIX: policy headers previously attached even for REJECTED origins
            // (misleading preflight cache). Now scoped strictly to allowed origins.
            resp->addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
            resp->addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Requested-With, X-Correlation-ID");
            resp->addHeader("Access-Control-Allow-Credentials", "true");
            // Cache preflights for a day; expose cursor pagination headers so
            // browser clients can read X-Next-Cursor/X-Has-More/X-Total-Count.
            resp->addHeader("Access-Control-Max-Age", "86400");
            resp->addHeader("Access-Control-Expose-Headers", "X-Next-Cursor, X-Has-More, X-Total-Count");
        }
        // P1 FIX: hardening headers — defense in depth. nginx is the authority
        // (it sets X-Frame-Options DENY + X-Content-Type-Options nosniff
        // globally, see nginx.conf server block); the backend repeats the two
        // that are safe without TLS so direct-to-backend traffic (dev, health
        // probes) is covered too. HSTS is intentionally NOT set here — the
        // backend listener is plain HTTP and HSTS without TLS would be wrong;
        // enable it at the TLS edge (nginx/Cloudflare) only.
        resp->addHeader("X-Content-Type-Options", "nosniff");
        resp->addHeader("X-Frame-Options", "DENY");
        // P1 FIX: unconditional OPTIONS→204 masked 404s (a preflight to a
        // nonexistent path looked like success). Answer 204 only for allowed
        // origins + allowed methods; otherwise passthrough so the routed
        // status (typically 404) reaches the caller.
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

    LOG_INFO << "GhassanStore Backend starting — JWT, FCM(libcurl), Gemini2.5, Groq, Agora only";
    drogon::app().run();
    return 0;
}
