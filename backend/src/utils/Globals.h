#pragma once
#include <drogon/orm/DbClient.h>
#include <memory>
namespace utils {
class JwtUtil;
}
namespace services {
class AuthService;
class FcmService;
class AiService;
class AgoraService;
}
// Process-wide singletons. Publication contract: main() assigns these once
// during startup, before any worker/reactor thread can read them, and never
// reassigns afterwards — so plain shared_ptr reads are safe without atomics
// (converting to std::atomic<std::shared_ptr<T>> would change the type at
// every call site for no current benefit). Do not add runtime reassignment
// without converting these to atomics first.
extern std::shared_ptr<drogon::orm::DbClient> g_db;
extern std::shared_ptr<::utils::JwtUtil> g_jwt;
extern std::shared_ptr<services::AuthService> g_authService;
extern std::shared_ptr<services::FcmService> g_fcm;
extern std::shared_ptr<services::AiService> g_ai;
extern std::shared_ptr<services::AgoraService> g_agora;
