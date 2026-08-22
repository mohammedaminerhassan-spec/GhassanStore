#pragma once
#include <string>
#include <memory>
#include <drogon/orm/DbClient.h>
#include "../utils/JwtUtil.h"
#include <json/json.h>

/**
 * Auth with JWT — normal login (email/pass) + Facebook/X social login.
 * Google Sign-In REMOVED — FCM service account used only for push notifications.
 * Refresh tokens stored in DB (refresh_tokens table).
 */
namespace services {

struct AuthResult {
    bool ok = false;
    std::string userId;
    std::string accessToken;
    std::string refreshToken;
    std::string error;
    Json::Value userJson;
};

class AuthService {
public:
    AuthService(std::shared_ptr<drogon::orm::DbClient> db, std::shared_ptr<apputils::JwtUtil> jwt);

    // Normal auth: email + PBKDF2 password hash (sent by mobile, stored as-is)
    AuthResult loginNormal(const std::string& email, const std::string& password);
    AuthResult signupNormal(const std::string& email, const std::string& name,
                            const std::string& phone, const std::string& passwordHash);

    // Facebook login — trusts fb_user_id + email from SDK, issues our JWT
    AuthResult loginFacebook(const std::string& fbUserId, const std::string& email,
                             const std::string& name, const std::string& avatar);

    // X (Twitter) login — trusts x_user_id + email from SDK, issues our JWT
    AuthResult loginX(const std::string& xUserId, const std::string& email,
                      const std::string& name, const std::string& avatar);

    bool storeRefreshToken(const std::string& userId, const std::string& token);
    bool revokeRefreshToken(const std::string& token);
    std::string refreshAccess(const std::string& refreshToken);

    // Change password for a JWT-authenticated user (server-side peppered hash).
    bool changePassword(const std::string& userId, const std::string& newPassword);

private:
    std::shared_ptr<drogon::orm::DbClient> db_;
    std::shared_ptr<apputils::JwtUtil> jwt_;
    AuthResult buildSuccess(const std::string& userId, const Json::Value& user);
    AuthResult loginSocial(const std::string& providerId, const std::string& providerType,
                           const std::string& email, const std::string& name, const std::string& avatar);
};

} // namespace services
