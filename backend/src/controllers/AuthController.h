#pragma once
#include <drogon/HttpController.h>
#include <memory>
#include "../services/AuthService.h"

using namespace drogon;

class AuthController : public drogon::HttpController<AuthController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(AuthController::login, "/api/v1/auth/login", Post);
        ADD_METHOD_TO(AuthController::registerUser, "/api/v1/auth/register", Post);
        ADD_METHOD_TO(AuthController::googleLogin, "/api/v1/auth/google-login", Post);
        ADD_METHOD_TO(AuthController::facebookLogin, "/api/v1/auth/facebook-login", Post);
        ADD_METHOD_TO(AuthController::logout, "/api/v1/auth/logout", Post);
        ADD_METHOD_TO(AuthController::refresh, "/api/v1/auth/refresh", Post);
        ADD_METHOD_TO(AuthController::checkEmail, "/api/v1/auth/check-email", Get);
        ADD_METHOD_TO(AuthController::verifyEmail, "/api/v1/auth/verify-email", Post);
        ADD_METHOD_TO(AuthController::requestPasswordReset, "/api/v1/auth/request-password-reset", Post);
        ADD_METHOD_TO(AuthController::pushRegister, "/api/v1/auth/push/register", Post);
        ADD_METHOD_TO(AuthController::agoraToken, "/api/v1/agora/token", Post);
    METHOD_LIST_END

    void login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void googleLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb); // kept as-is, no JWT
    void logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void verifyEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void requestPasswordReset(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
