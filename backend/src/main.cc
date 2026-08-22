#include <drogon/drogon.h>
#include <drogon/orm/DbClient.h>
#include <drogon/orm/DbConfig.h>
#include "services/AuthService.h"
#include "services/FcmService.h"
#include "services/GeminiService.h"
#include "services/GroqService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include <memory>
#include <cstdlib>
#include <fstream>
#include <filesystem>
#include <regex>
#include <json/json.h>

// ── Global smart pointers — no raw new/delete, no leaks ──
std::shared_ptr<apputils::JwtUtil>         g_jwt;
std::shared_ptr<drogon::orm::DbClient>     g_db;
std::shared_ptr<services::AuthService>  g_authService;
std::shared_ptr<services::FcmService>   g_fcm;
std::shared_ptr<services::GeminiService> g_gemini;
std::shared_ptr<services::GroqService>  g_groq;
std::shared_ptr<services::AgoraService> g_agora;

static std::string env(const char* key, const char* def = "") {
    const char* v = std::getenv(key);
    return v ? std::string(v) : std::string(def);
}

// Parse DATABASE_URL like: postgresql://user:pass@host:5432/dbname?sslmode=require&...
// Returns true if parsed, fills host/port/dbname/user/passwd/sslmode
static bool parseDatabaseUrl(const std::string& url,
                             std::string& host, int &port, std::string& dbname,
                             std::string& user, std::string& passwd, std::string& sslmode) {
    // Regex: postgresql://user:pass@host:port/dbname?query
    std::regex re(R"(postgres(?:ql)?://([^:]+):([^@]+)@([^:/]+)(?::(\d+))?/([^?]+)(?:\?(.*))?)");
    std::smatch m;
    if (!std::regex_match(url, m, re)) return false;
    user = m[1].str();
    passwd = m[2].str();
    host = m[3].str();
    port = m[4].matched ? std::stoi(m[4].str()) : 5432;
    dbname = m[5].str();
    std::string query = m[6].matched ? m[6].str() : "";
    // extract sslmode from query
    sslmode = "require";
    if (!query.empty()) {
        std::regex sslRe(R"(sslmode=([^&]+))");
        std::smatch sq;
        if (std::regex_search(query, sq, sslRe)) sslmode = sq[1].str();
    }
    return true;
}

// If DATABASE_URL env is set, generate config.json dynamically to avoid hardcoding secrets
static void ensureConfigFromEnv() {
    std::string dbUrl = env("DATABASE_URL", "");
    if (dbUrl.empty()) {
        LOG_INFO << "DATABASE_URL not set — using config.json as-is (local file)";
        return;
    }
    std::string host, dbname, user, passwd, sslmode;
    int port = 5432;
    if (!parseDatabaseUrl(dbUrl, host, port, dbname, user, passwd, sslmode)) {
        LOG_WARN << "Failed to parse DATABASE_URL, using config.json fallback";
        return;
    }
    LOG_INFO << "Generating config.json from DATABASE_URL (host=" << host << " db=" << dbname << " user=" << user << ")";

    Json::Value cfg;
    // Try to read existing config.json to preserve listeners/app settings
    try {
        std::ifstream ifs("./config.json");
        if (ifs) {
            Json::CharReaderBuilder rb;
            std::string errs;
            Json::parseFromStream(rb, ifs, &cfg, &errs);
        }
    } catch (...) {}

    // Overwrite db_clients with env-derived connection
    Json::Value db;
    db["name"] = "default";
    db["rdbms"] = "postgresql";
    db["host"] = host;
    db["port"] = port;
    db["dbname"] = dbname;
    db["user"] = user;
    db["passwd"] = passwd;
    db["connection_info"] = "sslmode=" + sslmode;
    db["is_fast"] = true;
    db["number_of_connections"] = 20;
    db["timeout"] = 30;
    cfg["db_clients"] = Json::Value(Json::arrayValue);
    cfg["db_clients"].append(db);

    // Ensure listeners/app exist
    if (!cfg.isMember("listeners")) {
        Json::Value lst(Json::arrayValue);
        Json::Value l; l["address"]="0.0.0.0"; l["port"]=8080; l["https"]=false;
        lst.append(l);
        cfg["listeners"]=lst;
    }
    if (!cfg.isMember("app")) {
        cfg["app"]["number_of_threads"]=0;
        cfg["app"]["document_root"]="./";
        cfg["app"]["enable_session"]=false;
        cfg["app"]["log"]["log_path"]="./";
        cfg["app"]["log"]["logfile_base_name"]="ghassanstore";
        cfg["app"]["log"]["log_size_limit"]=10000000;
        cfg["app"]["log"]["log_level"]="INFO";
    }

    // Write temp file then replace
    std::ofstream ofs("./config.json.tmp");
    Json::StreamWriterBuilder wb;
    wb["indentation"]="  ";
    ofs << Json::writeString(wb, cfg);
    ofs.close();
    std::filesystem::rename("./config.json.tmp", "./config.json");
    LOG_INFO << "config.json regenerated from DATABASE_URL";
}

// ── CORS — strict origin allowlist (exact match or proper subdomain suffix) ──
static bool isAllowedOrigin(const std::string& origin) {
    // Exact matches
    if (origin == "https://ghassanstore.ma" ||
        origin == "https://www.ghassanstore.ma" ||
        origin == "http://localhost" ||
        origin == "http://127.0.0.1") return true;
    // Proper subdomains only: *.ghassanstore.ma, *.trycloudflare.com (dev tunnels)
    if ((origin.rfind("https://", 0) == 0 || origin.rfind("http://", 0) == 0)) {
        const std::string host = origin.substr(origin.find("://") + 3);
        const auto endsWith = [&host](const std::string& suffix) {
            return host.size() >= suffix.size() &&
                   host.compare(host.size() - suffix.size(), suffix.size(), suffix) == 0;
        };
        if (endsWith(".ghassanstore.ma")) return true;
        if (endsWith(".trycloudflare.com")) return true;
        if (endsWith(".localhost:3000") || endsWith(".localhost:5173")) return true;
    }
    // Local network dev ranges (mobile testing on LAN)
    if (origin.rfind("http://192.168.", 0) == 0 ||
        origin.rfind("http://10.", 0) == 0) return true;
    return false;
}

int main() {
    // ── Read env vars ──
    std::string jwtSecret  = env("JWT_SECRET", "");
    const bool insecureAllowed = env("ALLOW_INSECURE_JWT", "") == "1";
    if (jwtSecret.size() < 32) {
        if (!insecureAllowed) {
            LOG_FATAL << "JWT_SECRET missing or too short (<32 chars). "
                         "Set a strong JWT_SECRET env var, or ALLOW_INSECURE_JWT=1 for local dev only.";
            return 1;
        }
        jwtSecret = "dev_jwt_secret_change_in_prod_32chars!";
        LOG_WARN << "ALLOW_INSECURE_JWT=1 — using DEV fallback secret. NEVER use in production!";
    }
    std::string geminiKey  = env("GEMINI_API_KEY");
    std::string groqKey    = env("GROQ_API_KEY");
    std::string agoraId    = env("AGORA_APP_ID");
    std::string agoraCert  = env("AGORA_APP_CERTIFICATE");
    std::string fcmProject = env("FCM_PROJECT_ID", "ghassanstor-6e389");
    std::string fcmJson    = env("FCM_SERVICE_ACCOUNT_JSON");

    // ── FCM JSON may be a file path — load if file exists ──
    if (!fcmJson.empty() && fcmJson.rfind("{", 0) != 0) {
        // Looks like a file path, try to read
        std::ifstream f(fcmJson);
        if (f) {
            std::string content((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
            if (!content.empty() && content.find("private_key") != std::string::npos) {
                fcmJson = content;
                LOG_INFO << "Loaded FCM JSON from file: " << env("FCM_SERVICE_ACCOUNT_JSON", "");
            }
        }
    }

    // ── Generate config from DATABASE_URL if available ──
    ensureConfigFromEnv();

    // ── Init services ──
    g_jwt    = std::make_shared<apputils::JwtUtil>(jwtSecret);
    g_gemini = std::make_shared<services::GeminiService>(geminiKey);
    g_groq   = std::make_shared<services::GroqService>(groqKey);
    g_agora  = std::make_shared<services::AgoraService>(agoraId, agoraCert);
    g_fcm    = std::make_shared<services::FcmService>(fcmProject, fcmJson);

    // ── Load Drogon config (listeners + DB connection to Neon via generated config.json) ──
    try {
        drogon::app().loadConfigFile("./config.json");
    } catch (const std::exception& e) {
        LOG_ERROR << "Failed to load config.json: " << e.what();
        return 1;
    }

    // ── Attach DB client → AuthService ──
    // NOTE: we create ONE global client directly from DATABASE_URL.
    // Controllers use g_db (utils/Globals.h) instead of app().getDbClient().
    std::string dbUrl = env("DATABASE_URL", "");
    if (!dbUrl.empty()) {
        try {
            g_db = drogon::orm::DbClient::newPgClient(dbUrl, 20, false);
            g_db->execSqlSync("SELECT 1");
            LOG_INFO << "Database connection OK (Neon) — pool=20";
        } catch (const std::exception& e) {
            LOG_WARN << "Startup DB check failed (will retry per-query): " << e.what();
        }
    }
    if (!g_db) {
        LOG_FATAL << "No database client available — check DATABASE_URL. Exiting.";
        return 1;
    }
    g_authService = std::make_shared<services::AuthService>(g_db, g_jwt);

    // ── CORS — strict allowlist; no Origin header (native mobile) → no CORS headers needed ──
    drogon::app().registerPostHandlingAdvice(
        [](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp) {
            std::string origin = req->getHeader("Origin");
            if (!origin.empty() && isAllowedOrigin(origin)) {
                resp->addHeader("Access-Control-Allow-Origin", origin);
                resp->addHeader("Vary", "Origin");
                resp->addHeader("Access-Control-Allow-Credentials", "true");
            }
            resp->addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS, PATCH");
            resp->addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, X-App-Version, X-Platform");
            if (req->method() == drogon::Options) {
                resp->setStatusCode(drogon::k204NoContent);
            }
        });

    // ── Static media serving — explicit handler (document_root static router is unreliable here) ──
    drogon::app().registerHandler(
        "/uploads/{filename}",
        [](const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string filename) {
            if (filename.empty() || filename.find('/') != std::string::npos ||
                filename.find('\\') != std::string::npos || filename.find("..") != std::string::npos) {
                auto r = drogon::HttpResponse::newHttpResponse();
                r->setStatusCode(drogon::k400BadRequest);
                cb(r);
                return;
            }
            const std::string path = std::string("./uploads/") + filename;
            // newFileResponse sets Content-Type from extension + supports range requests
            auto resp = drogon::HttpResponse::newFileResponse(path);
            resp->addHeader("Access-Control-Allow-Origin", "*");
            cb(resp);
        },
        {drogon::Get});

    LOG_INFO << "GhassanStore Backend starting on port 8080";
    LOG_INFO << "Auth: email/pass + Facebook + X (Twitter)";
    LOG_INFO << "FCM project: " << fcmProject;
    LOG_INFO << "Agora: " << (agoraId.empty() ? "NOT configured" : "configured");
    LOG_INFO << "Gemini: " << (geminiKey.empty() ? "NOT configured" : "configured");
    LOG_INFO << "Groq: " << (groqKey.empty() ? "NOT configured" : "configured");
    drogon::app().run();
    return 0;
}
