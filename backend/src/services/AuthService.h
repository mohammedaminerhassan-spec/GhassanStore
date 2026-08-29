#pragma once
#include <string>
#include <memory>
#include <drogon/orm/DbClient.h>
#include "../utils/JwtUtil.h"
#include <json/json.h>

/**
 * Auth with JWT — normal login (email/pass) + Google login.
 * Facebook/X are kept as-is without JWT (no issuance), as requested.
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
    AuthService(std::shared_ptr<drogon::orm::DbClient> db, std::shared_ptr<::utils::JwtUtil> jwt);
    // Normal: verify PBKDF2 hash (mobile) — backend expects bcrypt but fallback to direct compare for demo
    AuthResult loginNormal(const std::string& email, const std::string& password);
    AuthResult signupNormal(const std::string& email, const std::string& name, const std::string& phone, const std::string& passwordHash);
    // Google: verify id_token via Google certs (simplified: trust email from client, re-check in prod)
    AuthResult loginGoogle(const std::string& idToken, const std::string& email, const std::string& name, const std::string& avatar);
    bool storeRefreshToken(const std::string& userId, const std::string& token);
    bool revokeRefreshToken(const std::string& token);
    std::string refreshAccess(const std::string& refreshToken);
    bool verifyGoogleIdToken(const std::string& idToken, std::string& outEmail);
private:
    std::shared_ptr<drogon::orm::DbClient> db_;
    std::shared_ptr<::utils::JwtUtil> jwt_;
    AuthResult buildSuccess(const std::string& userId, const Json::Value& user);
};

} // namespace services
