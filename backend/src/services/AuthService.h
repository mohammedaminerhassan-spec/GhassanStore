#pragma once
#include <string>
#include <memory>
#include <drogon/orm/DbClient.h>
#include "../utils/JwtUtil.h"
namespace services {
struct AuthResult {
    bool ok = false;
    std::string userId;
    std::string accessToken;
    std::string refreshToken;
    std::string error;
    // Serialized user object (JsonBuilder string built in buildSuccess);
    // controllers embed it verbatim with rawField("user", ...).
    std::string userJson;
    std::string userEmail{};
};
class AuthService {
public:
    AuthService(std::shared_ptr<drogon::orm::DbClient> db, std::shared_ptr<::utils::JwtUtil> jwt);
    AuthResult loginNormal(const std::string& email, const std::string& password);
    AuthResult signupNormal(const std::string& email, const std::string& name, const std::string& phone, const std::string& password);
    AuthResult loginGoogle(const std::string& idToken, const std::string& email, const std::string& name, const std::string& avatar);
    AuthResult loginFacebook(const std::string& accessToken);
    AuthResult loginFirebase(const std::string& idToken);
    bool verifyFirebaseIdToken(const std::string& idToken, std::string& outEmail, std::string& outName, std::string& outAvatar, bool* outEmailVerified = nullptr, std::string* outSubject = nullptr, std::string* outPhone = nullptr);
    bool storeRefreshToken(const std::string& userId, const std::string& token);
    static bool hasRefreshFamilyColumn();
    static std::string jtiOf(const std::string& token);
    bool revokeRefreshToken(const std::string& token);
    struct RefreshResult { std::string accessToken; std::string refreshToken; std::string userId; bool ok=false; };
    RefreshResult refreshAccessRotating(const std::string& refreshToken);
    // outName/outAvatar (optional) receive the VERIFIED name/picture claims
    // from the token payload; callers must prefer them over any
    // client-supplied profile fields.
    bool verifyGoogleIdToken(const std::string& idToken, std::string& outEmail, std::string& outSubject,
                             std::string* outName = nullptr, std::string* outAvatar = nullptr);
private:
    std::shared_ptr<drogon::orm::DbClient> db_;
    std::shared_ptr<::utils::JwtUtil> jwt_;
    struct UserFields {
        std::string email;
        std::string name;
        std::string phone;
        std::string avatarUri;
        bool isGoogle = false;
    };
    AuthResult buildSuccess(const std::string& userId, const UserFields& user, const char* provider);
};
}
