#pragma once

#include <drogon/orm/DbClient.h>
#include <memory>

namespace utils {
class JwtUtil;
}
namespace services {
class AuthService;
class FcmService;
class GeminiService;
class GroqService;
class AgoraService;
}

extern std::shared_ptr<drogon::orm::DbClient> g_db;

extern std::shared_ptr<::utils::JwtUtil> g_jwt;

extern std::shared_ptr<services::AuthService> g_authService;
extern std::shared_ptr<services::FcmService> g_fcm;
extern std::shared_ptr<services::GeminiService> g_gemini;
extern std::shared_ptr<services::GroqService> g_groq;
extern std::shared_ptr<services::AgoraService> g_agora;
