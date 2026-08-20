#include <drogon/drogon.h>
#include "services/AuthService.h"
#include "services/FcmService.h"
#include "services/GeminiService.h"
#include "services/GroqService.h"
#include "services/AgoraService.h"
#include "utils/JwtUtil.h"
#include <memory>
#include <cstdlib>

// Global smart pointers — no leaks
std::shared_ptr<utils::JwtUtil> g_jwt;
std::shared_ptr<services::AuthService> g_authService;
std::shared_ptr<services::FcmService> g_fcm;
std::shared_ptr<services::GeminiService> g_gemini;
std::shared_ptr<services::GroqService> g_groq;
std::shared_ptr<services::AgoraService> g_agora;

int main() {
    // Env
    std::string jwtSecret = std::getenv("JWT_SECRET") ? std::getenv("JWT_SECRET") : "dev_jwt_secret_change_in_prod_32chars!";
    std::string geminiKey = std::getenv("GEMINI_API_KEY") ? std::getenv("GEMINI_API_KEY") : "";
    std::string groqKey = std::getenv("GROQ_API_KEY") ? std::getenv("GROQ_API_KEY") : "";
    std::string agoraId = std::getenv("AGORA_APP_ID") ? std::getenv("AGORA_APP_ID") : "";
    std::string agoraCert = std::getenv("AGORA_APP_CERTIFICATE") ? std::getenv("AGORA_APP_CERTIFICATE") : "";
    std::string fcmProject = std::getenv("FCM_PROJECT_ID") ? std::getenv("FCM_PROJECT_ID") : "ghassanstor-1f3cbk";
    std::string fcmJson = std::getenv("FCM_SERVICE_ACCOUNT_JSON") ? std::getenv("FCM_SERVICE_ACCOUNT_JSON") : "";

    // Init global services with shared_ptr
    g_jwt = std::make_shared<utils::JwtUtil>(jwtSecret);
    g_gemini = std::make_shared<services::GeminiService>(geminiKey);
    g_groq = std::make_shared<services::GroqService>(groqKey);
    g_agora = std::make_shared<services::AgoraService>(agoraId, agoraCert);
    g_fcm = std::make_shared<services::FcmService>(fcmProject, fcmJson);

    // Drogon setup
    drogon::app().loadConfigFile("./config.json");

    // Attach DB client after loading config — AuthService needs it
    auto db = drogon::app().getDbClient();
    g_authService = std::make_shared<services::AuthService>(db, g_jwt);

    // CORS for Flutter/Android
    drogon::app().registerPostHandlingAdvice([](const drogon::HttpRequestPtr& req, const drogon::HttpResponsePtr& resp){
        resp->addHeader("Access-Control-Allow-Origin", "*");
        resp->addHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
        resp->addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
    });

    LOG_INFO << "GhassanStore Backend starting — JWT, FCM(libcurl), Gemini2.5, Groq, Agora only";
    drogon::app().run();
    return 0;
}
