#pragma once

#include <drogon/orm/DbClient.h>
#include <memory>

// P1 FIX: single home for ALL process-global service handles created in
// main.cc. Controllers/services must include this header instead of repeating
// `extern ... g_jwt;` per file (the old per-file re-externs still compile but
// are redundant — do not add new ones).
// Forward declarations keep this header light: no service headers required
// just to reference the globals.
namespace utils {
class JwtUtil;
} // namespace utils
namespace services {
class AuthService;
class FcmService;
class GeminiService;
class GroqService;
class AgoraService;
} // namespace services

// Global DB client created in main.cc from DATABASE_URL.
// Controllers must use this instead of app().getDbClient(), which is
// unreliable before run() and depends on config-defined client creation.
extern std::shared_ptr<drogon::orm::DbClient> g_db;
// JWT helper (HS256) — created in main.cc from JWT_SECRET.
extern std::shared_ptr<::utils::JwtUtil> g_jwt;
// Auth orchestrator (DB + JWT) — created in main.cc after g_db/g_jwt.
extern std::shared_ptr<services::AuthService> g_authService;
extern std::shared_ptr<services::FcmService> g_fcm;
extern std::shared_ptr<services::GeminiService> g_gemini;
extern std::shared_ptr<services::GroqService> g_groq;
extern std::shared_ptr<services::AgoraService> g_agora;
