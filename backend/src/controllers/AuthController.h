#pragma once
#include <drogon/HttpController.h>
#include <memory>
#include "../services/AuthService.h"

using namespace drogon;

class AuthController : public drogon::HttpController<AuthController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(AuthController::login, "/api/v1/auth/login", drogon::Post);
        ADD_METHOD_TO(AuthController::registerUser, "/api/v1/auth/register", drogon::Post);
        ADD_METHOD_TO(AuthController::googleLogin, "/api/v1/auth/google-login", drogon::Post);
        ADD_METHOD_TO(AuthController::facebookLogin, "/api/v1/auth/facebook-login", drogon::Post);
        ADD_METHOD_TO(AuthController::firebaseLogin, "/api/v1/auth/firebase-login", drogon::Post);
        ADD_METHOD_TO(AuthController::logout, "/api/v1/auth/logout", drogon::Post);
        ADD_METHOD_TO(AuthController::refresh, "/api/v1/auth/refresh", drogon::Post);
        ADD_METHOD_TO(AuthController::me, "/api/v1/auth/me", drogon::Get);
        ADD_METHOD_TO(AuthController::deleteAccount, "/api/v1/auth/account", drogon::Delete);
        ADD_METHOD_TO(AuthController::checkEmail, "/api/v1/auth/check-email", drogon::Get);
        ADD_METHOD_TO(AuthController::verifyEmail, "/api/v1/auth/verify-email", drogon::Post);
        ADD_METHOD_TO(AuthController::requestPasswordReset, "/api/v1/auth/request-password-reset", drogon::Post);
        ADD_METHOD_TO(AuthController::verifyResetCode, "/api/v1/auth/verify-reset-code", drogon::Post);
        ADD_METHOD_TO(AuthController::resetPassword, "/api/v1/auth/reset-password", drogon::Post);
        ADD_METHOD_TO(AuthController::pushRegister, "/api/v1/auth/push/register", drogon::Post);
        ADD_METHOD_TO(AuthController::agoraToken, "/api/v1/agora/token", drogon::Post);
    METHOD_LIST_END

    void login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void googleLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb); // verified via Graph API, issues JWT
    void firebaseLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb); // Firebase ID token (Facebook/phone), issues JWT
    void logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    // Session restore for Android fetchMe() — returns LoginResponseDto-compatible body
    void me(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    // Server-authoritative account deletion (cascades via FK ON DELETE CASCADE)
    void deleteAccount(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void verifyEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void requestPasswordReset(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void verifyResetCode(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void resetPassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
