#pragma once
#include <drogon/HttpController.h>
#include <memory>
#include "../services/AuthService.h"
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
        ADD_METHOD_TO(AuthController::activateProfessionalMode, "/api/v1/auth/professional-mode", drogon::Post);
        ADD_METHOD_TO(AuthController::updateProfile, "/api/v1/auth/profile", drogon::Put);
        ADD_METHOD_TO(AuthController::deleteAccount, "/api/v1/auth/account", drogon::Delete);
        ADD_METHOD_TO(AuthController::checkEmail, "/api/v1/auth/check-email", drogon::Get);
        ADD_METHOD_TO(AuthController::verifyEmail, "/api/v1/auth/verify-email", drogon::Post);
        ADD_METHOD_TO(AuthController::requestPasswordReset, "/api/v1/auth/request-password-reset", drogon::Post);
        ADD_METHOD_TO(AuthController::verifyResetCode, "/api/v1/auth/verify-reset-code", drogon::Post);
        ADD_METHOD_TO(AuthController::resetPassword, "/api/v1/auth/reset-password", drogon::Post);
        ADD_METHOD_TO(AuthController::pushRegister, "/api/v1/auth/push/register", drogon::Post);
        ADD_METHOD_TO(AuthController::agoraToken, "/api/v1/agora/token", drogon::Post);
    METHOD_LIST_END
    void login(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void registerUser(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void googleLogin(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void facebookLogin(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void firebaseLogin(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void logout(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void refresh(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void me(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void activateProfessionalMode(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void updateProfile(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void deleteAccount(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void checkEmail(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void verifyEmail(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void requestPasswordReset(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void verifyResetCode(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void resetPassword(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void pushRegister(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void agoraToken(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    static void periodicCleanup();
};
