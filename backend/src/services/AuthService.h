#pragma once
#include <string>
#include <memory>
#include <drogon/orm/DbClient.h>
#include "../utils/JwtUtil.h"
#include <json/json.h>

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

    AuthResult loginNormal(const std::string& email, const std::string& password);
    AuthResult signupNormal(const std::string& email, const std::string& name, const std::string& phone, const std::string& password);

    AuthResult loginGoogle(const std::string& idToken, const std::string& email, const std::string& name, const std::string& avatar);
    AuthResult loginFacebook(const std::string& accessToken);

    AuthResult loginFirebase(const std::string& idToken);
    bool verifyFirebaseIdToken(const std::string& idToken, std::string& outEmail, std::string& outName, std::string& outAvatar);
    bool storeRefreshToken(const std::string& userId, const std::string& token);
    static bool hasRefreshFamilyColumn();
    // Extracts the "jti" claim from a refresh JWT without verifying it. Used
    // only to seed the token family when persisting a freshly minted token.
    static std::string jtiOf(const std::string& token);
    bool revokeRefreshToken(const std::string& token);

    struct RefreshResult { std::string accessToken; std::string refreshToken; bool ok=false; };
    RefreshResult refreshAccessRotating(const std::string& refreshToken);
    bool verifyGoogleIdToken(const std::string& idToken, std::string& outEmail);
    bool verifyGoogleIdToken(const std::string& idToken, std::string& outEmail, std::string& outSubject);
private:
    std::shared_ptr<drogon::orm::DbClient> db_;
    std::shared_ptr<::utils::JwtUtil> jwt_;
    AuthResult buildSuccess(const std::string& userId, const Json::Value& user);
};

}
