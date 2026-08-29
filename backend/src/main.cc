#include <drogon/drogon.h>
#include "services/AuthService.h"
#include "services/FcmService.h"
#include "services/GeminiService.h"
#include "services/GroqService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include "utils/Globals.h"
#include "utils/AsyncWorker.h"
#include "utils/Cache.h"
#include <memory>
#include <cstdlib>
#include <filesystem>

// Global smart pointers — no leaks
std::shared_ptr<::utils::JwtUtil> g_jwt;
std::shared_ptr<services::AuthService> g_authService;
std::shared_ptr<services::FcmService> g_fcm;
std::shared_ptr<services::GeminiService> g_gemini;
std::shared_ptr<services::GroqService> g_groq;
std::shared_ptr<services::AgoraService> g_agora;
std::shared_ptr<drogon::orm::DbClient> g_db;

int main() {
    // Env — fail-closed for JWT (no weak fallback in prod)
    const char* jwtEnv = std::getenv("JWT_SECRET");
    std::string jwtSecret;
    if (jwtEnv && std::string(jwtEnv).size() >= 32) jwtSecret = jwtEnv;
    else {
        // In test allow fallback but warn; in prod (PORT set or ENV=prod) abort
        const char* env = std::getenv("ENV");
        bool isProd = env && std::string(env)=="prod";
        if (isProd || std::getenv("RENDER") || std::getenv("ORACLE_CLOUD")) {
            LOG_FATAL << "JWT_SECRET missing or <32 chars — aborting (set 64 hex)";
            return 1;
        }
        jwtSecret = jwtEnv ? std::string(jwtEnv) : "dev_jwt_secret_change_in_prod_32chars!";
        LOG_WARN << "Using dev JWT_SECRET — generate 64 hex for prod: openssl rand -hex 32";
    }
    std::string geminiKey = std::getenv("GEMINI_API_KEY") ? std::getenv("GEMINI_API_KEY") : "";
    std::string groqKey = std::getenv("GROQ_API_KEY") ? std::getenv("GROQ_API_KEY") : "";
    std::string agoraId = std::getenv("AGORA_APP_ID") ? std::getenv("AGORA_APP_ID") : "";
    std::string agoraCert = std::getenv("AGORA_APP_CERTIFICATE") ? std::getenv("AGORA_APP_CERTIFICATE") : "";
    std::string fcmProject = std::getenv("FCM_PROJECT_ID") ? std::getenv("FCM_PROJECT_ID") : "ghassanstor-1f3cbk";
    std::string fcmJson = std::getenv("FCM_SERVICE_ACCOUNT_JSON") ? std::getenv("FCM_SERVICE_ACCOUNT_JSON") : "";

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

    // Attach DB client — create directly from DATABASE_URL (getDbClient() requires app().run() in newer drogon)
    {
        const char* dbUrlEnv = std::getenv("DATABASE_URL");
        std::string connInfo;
        if (dbUrlEnv && std::string(dbUrlEnv).size() > 10) {
            // Parse postgresql://user:pass@host:port/dbname
            std::string url = dbUrlEnv;
            // Remove query params (?sslmode=...)
            auto qpos = url.find('?');
            if (qpos != std::string::npos) url = url.substr(0, qpos);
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
            auto c2 = hostPort.find(':');
            if (c2 != std::string::npos) { host = hostPort.substr(0,c2); port = hostPort.substr(c2+1); } else host = hostPort;
            // URL decode user/pass minimally
            connInfo = "host=" + host + " port=" + port + " dbname=" + dbname + " user=" + user + " password=" + pass;
            LOG_INFO << "Creating DB client from DATABASE_URL host=" << host << " db=" << dbname;
        } else {
            connInfo = "host=db port=5432 dbname=ghassanstore user=ghassan password=ghassan_pass";
            LOG_INFO << "Creating DB client from default connInfo";
        }
        try {
            g_db = drogon::orm::DbClient::newPgClient(connInfo, 10);
            LOG_INFO << "DB client created (10 conns) -> " << connInfo.substr(0, connInfo.find("password")) << "***";
        } catch (const std::exception& e) {
            LOG_FATAL << "Failed to create DB client: " << e.what();
            return 1;
        }
    }
    if (!g_db) { LOG_FATAL << "DB client null after newPgClient"; return 1; }
    g_authService = std::make_shared<services::AuthService>(g_db, g_jwt);
    // Start lightweight async queue (2 threads = minimal RAM, handles FCM/AI without blocking)
    ::utils::AsyncWorker::instance().start(2);
    LOG_INFO << "AsyncWorker started (2 threads) + LRU cache ready" << (::utils::RedisCache::instance().isAvailable() ? " + Redis L2" : " (in-memory only)");

    // CORS - restricted to known origins (api.ghassanstore.ma + localhost for dev)
    // Also handle OPTIONS preflight quickly
    drogon::app().registerPostHandlingAdvice([](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp){
        std::string origin = req->getHeader("Origin");
        // allowlist
        bool allowed = origin.empty() ||
                       origin == "https://ghassanstore.ma" ||
                       origin == "https://api.ghassanstore.ma" ||
                       origin == "https://www.ghassanstore.ma" ||
                       origin.find("http://localhost") == 0 ||
                       origin.find("http://192.168.") == 0 ||
                       origin.find("http://10.0.") == 0;
        if (allowed && !origin.empty()) {
            resp->addHeader("Access-Control-Allow-Origin", origin);
            resp->addHeader("Vary", "Origin");
        } else if (origin.empty()) {
            // mobile apps send no Origin, allow via * but still secure
            resp->addHeader("Access-Control-Allow-Origin", "https://api.ghassanstore.ma");
        }
        resp->addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        resp->addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Requested-With");
        resp->addHeader("Access-Control-Allow-Credentials", "true");
        if (req->method() == drogon::Options) {
            resp->setStatusCode(drogon::k204NoContent);
        }
    });

    LOG_INFO << "GhassanStore Backend starting — JWT, FCM(libcurl), Gemini2.5, Groq, Agora only";
    drogon::app().run();
    return 0;
}
