#pragma once
#include <drogon/HttpController.h>
#include <memory>
#include "../services/AuthService.h"
#include "../services/AgoraService.h"
#include "../utils/JwtUtil.h"

using namespace drogon;

class AuthController : public drogon::HttpController<AuthController> {
public:
    METHOD_LIST_BEGIN
        // ── Normal auth ──
        ADD_METHOD_TO(AuthController::login,                "/api/v1/auth/login",                   Post);
        ADD_METHOD_TO(AuthController::registerUser,         "/api/v1/auth/register",                Post);
        ADD_METHOD_TO(AuthController::logout,               "/api/v1/auth/logout",                  Post);
        ADD_METHOD_TO(AuthController::refresh,              "/api/v1/auth/refresh",                 Post);
        ADD_METHOD_TO(AuthController::checkEmail,           "/api/v1/auth/check-email",             Get);
        ADD_METHOD_TO(AuthController::verifyEmail,          "/api/v1/auth/verify-email",            Post);
        ADD_METHOD_TO(AuthController::requestPasswordReset, "/api/v1/auth/request-password-reset",  Post);
        ADD_METHOD_TO(AuthController::requestPasswordReset, "/api/v1/auth/request-reset",           Post);  // Kotlin alias
        ADD_METHOD_TO(AuthController::getMe,                "/api/v1/auth/me",                      Get);   // Kotlin: getMe
        // ── Social login — Facebook + X (Kotlin uses /api/v1/auth/facebook) ──
        ADD_METHOD_TO(AuthController::facebookLogin,        "/api/v1/auth/facebook-login",          Post);
        ADD_METHOD_TO(AuthController::facebookLogin,        "/api/v1/auth/facebook",                Post);  // Kotlin alias
        ADD_METHOD_TO(AuthController::xLogin,               "/api/v1/auth/x-login",                 Post);
        ADD_METHOD_TO(AuthController::xLogin,               "/api/v1/auth/x",                       Post);  // alias
        // ── Push token — Kotlin sends to /api/v1/push/register ──
        ADD_METHOD_TO(AuthController::pushRegister,         "/api/v1/auth/push/register",           Post);
        ADD_METHOD_TO(AuthController::pushRegister,         "/api/v1/push/register",                Post);  // Kotlin alias
        // ── Agora ──
        ADD_METHOD_TO(AuthController::agoraToken,           "/api/v1/agora/token",                  Post);
        ADD_METHOD_TO(AuthController::updateMe,             "/api/v1/auth/me",                      Put);
        ADD_METHOD_TO(AuthController::updateMe,             "/api/v1/auth/me",                      Patch);
        ADD_METHOD_TO(AuthController::changePassword,       "/api/v1/auth/password",                Put);
        ADD_METHOD_TO(AuthController::changePassword,       "/api/v1/auth/password",                Post);
    METHOD_LIST_END

    void login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void xLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getMe(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void updateMe(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void changePassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void verifyEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void requestPasswordReset(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
