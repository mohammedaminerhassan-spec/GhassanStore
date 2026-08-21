#include "AuthService.h"
#include <drogon/orm/Criteria.h>
#include <drogon/orm/Mapper.h>
#include <openssl/sha.h>
#include <drogon/utils/Utilities.h>
#include <chrono>
#include <sstream>
#include <iomanip>

namespace services {

static std::string sha256Hex(const std::string& input) {
    unsigned char hash[SHA256_DIGEST_LENGTH];
    SHA256(reinterpret_cast<const unsigned char*>(input.data()), input.size(), hash);
    std::ostringstream oss;
    for (int i = 0; i < SHA256_DIGEST_LENGTH; ++i) oss << std::hex << std::setw(2) << std::setfill('0') << (int)hash[i];
    return oss.str();
}

AuthService::AuthService(std::shared_ptr<drogon::orm::DbClient> db, std::shared_ptr<apputils::JwtUtil> jwt)
    : db_(std::move(db)), jwt_(std::move(jwt)) {}

AuthResult AuthService::buildSuccess(const std::string& userId, const Json::Value& user) {
    AuthResult r;
    r.ok = true;
    r.userId = userId;
    r.userJson = user;
    r.accessToken = jwt_->generateAccessToken(userId, user.get("email", "").asString());
    r.refreshToken = jwt_->generateRefreshToken(userId);
    storeRefreshToken(userId, r.refreshToken);
    return r;
}

AuthResult AuthService::loginNormal(const std::string& email, const std::string& password) {
    if (email.empty() || password.empty())
        return {false, "", "", "", "Email and password required", {}};
    try {
        auto res = db_->execSqlSync(
            "SELECT id,email,name,phone,avatar_uri,password_hash FROM merchants "
            "WHERE email=$1 AND is_banned=false",
            email);
        if (res.empty())
            return {false, "", "", "", "Invalid email or password", {}};
        auto row = res[0];
        std::string stored = row["password_hash"].as<std::string>();
        std::string uid    = row["id"].as<std::string>();
        // Mobile sends PBKDF2-SHA256 base64 hash — we compare stored == sent hash.
        // If stored is empty (social-only account), reject.
        if (stored.empty())
            return {false, "", "", "", "This account uses social login", {}};
        if (stored != password)
            return {false, "", "", "", "Invalid email or password", {}};
        Json::Value u;
        u["id"]         = uid;
        u["email"]      = row["email"].as<std::string>();
        u["name"]       = row["name"].as<std::string>();
        u["phone"]      = row["phone"].as<std::string>();
        u["avatar_uri"] = row["avatar_uri"].as<std::string>();
        return buildSuccess(uid, u);
    } catch (const std::exception& e) {
        return {false, "", "", "", e.what(), {}};
    }
}

AuthResult AuthService::signupNormal(const std::string& email, const std::string& name,
                                      const std::string& phone, const std::string& passwordHash) {
    if (email.empty() || passwordHash.empty())
        return {false, "", "", "", "Email and password required", {}};
    try {
        // Check if email already exists
        auto check = db_->execSqlSync("SELECT id FROM merchants WHERE email=$1", email);
        if (!check.empty())
            return {false, "", "", "", "Email already registered", {}};
        // Use Drogon UUID for uniqueness (proper, not std::hash)
        std::string id = drogon::utils::getUuid();
        db_->execSqlSync(
            "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash) "
            "VALUES ($1,$2,$3,$4,'','',$5)",
            id, name, phone, email, passwordHash);
        Json::Value u;
        u["id"] = id; u["email"] = email; u["name"] = name;
        u["phone"] = phone; u["avatar_uri"] = "";
        return buildSuccess(id, u);
    } catch (const std::exception& e) {
        return {false, "", "", "", e.what(), {}};
    }
}

// Shared social login helper — upsert by provider id prefix
AuthResult AuthService::loginSocial(const std::string& providerId, const std::string& providerType,
                                     const std::string& email, const std::string& name,
                                     const std::string& avatar) {
    if (providerId.empty())
        return {false, "", "", "", "Provider ID missing", {}};
    // Use email if available, else provider-scoped id
    std::string lookupEmail = email.empty() ? (providerType + "_" + providerId + "@noemail.local") : email;
    try {
        // Try to find by email first
        auto res = db_->execSqlSync(
            "SELECT id,email,name,avatar_uri FROM merchants WHERE email=$1 AND is_banned=false",
            lookupEmail);
        std::string uid;
        Json::Value u;
        if (!res.empty()) {
            uid = res[0]["id"].as<std::string>();
            u["id"]         = uid;
            u["email"]      = res[0]["email"].as<std::string>();
            u["name"]       = res[0]["name"].as<std::string>();
            u["avatar_uri"] = res[0]["avatar_uri"].as<std::string>();
        } else {
            // New social user — create account (no password)
            uid = providerType + "_" + providerId;
            std::string displayName = name.empty() ? std::string("User") : name;
            db_->execSqlSync(
                "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash) "
                "VALUES ($1,$2,'',$3,$4,'','')",
                uid, displayName, lookupEmail, avatar);
            u["id"] = uid; u["email"] = lookupEmail;
            u["name"] = name; u["avatar_uri"] = avatar;
        }
        return buildSuccess(uid, u);
    } catch (const std::exception& e) {
        return {false, "", "", "", e.what(), {}};
    }
}

AuthResult AuthService::loginFacebook(const std::string& fbUserId, const std::string& email,
                                       const std::string& name, const std::string& avatar) {
    return loginSocial(fbUserId, "fb", email, name, avatar);
}

AuthResult AuthService::loginX(const std::string& xUserId, const std::string& email,
                                const std::string& name, const std::string& avatar) {
    return loginSocial(xUserId, "x", email, name, avatar);
}

bool AuthService::storeRefreshToken(const std::string& userId, const std::string& token) {
    try {
        std::string id = drogon::utils::getUuid();
        auto exp    = std::chrono::system_clock::now() + std::chrono::hours(24 * 7);
        long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
        std::string hash = sha256Hex(token);
        db_->execSqlSync(
            "INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at) "
            "VALUES ($1,$2,$3,to_timestamp($4)) "
            "ON CONFLICT (id) DO NOTHING",
            id, userId, hash, (long long)expSec);
        return true;
    } catch (...) { return false; }
}

bool AuthService::revokeRefreshToken(const std::string& token) {
    try {
        std::string hash = sha256Hex(token);
        db_->execSqlSync("DELETE FROM refresh_tokens WHERE token_hash=$1", hash);
        return true;
    } catch (...) { return false; }
}

std::string AuthService::refreshAccess(const std::string& refreshToken) {
    try {
        size_t p1 = refreshToken.find('.');
        size_t p2 = refreshToken.find('.', p1 + 1);
        if (p1 == std::string::npos || p2 == std::string::npos) return "";
        std::string encP   = refreshToken.substr(p1 + 1, p2 - p1 - 1);
        std::string payload = apputils::JwtUtil::base64UrlDecode(encP);
        Json::Value j;
        std::string errs;
        std::istringstream iss(payload);
        Json::CharReaderBuilder builder;
        if (!Json::parseFromStream(builder, iss, &j, &errs)) return "";
        std::string userId = j.get("sub", "").asString();
        if (userId.empty()) return "";
        // Verify token exists in DB and not expired — use SHA256
        std::string hash = sha256Hex(refreshToken);
        auto res = db_->execSqlSync(
            "SELECT user_id FROM refresh_tokens WHERE token_hash=$1 AND expires_at > NOW()", hash);
        if (res.empty()) return "";
        return jwt_->generateAccessToken(userId, "");
    } catch (...) { return ""; }
}

} // namespace services
