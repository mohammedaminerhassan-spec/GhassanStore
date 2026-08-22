#include "AuthService.h"
#include <drogon/orm/Criteria.h>
#include <drogon/orm/Mapper.h>
#include <openssl/sha.h>
#include <openssl/crypto.h>
#include <drogon/utils/Utilities.h>
#include <chrono>
#include <sstream>
#include <iomanip>
#include <cstring>
#include <cstdlib>

namespace services {

static std::string sha256Hex(const std::string& input) {
    unsigned char hash[SHA256_DIGEST_LENGTH];
    SHA256(reinterpret_cast<const unsigned char*>(input.data()), input.size(), hash);
    std::ostringstream oss;
    for (int i = 0; i < SHA256_DIGEST_LENGTH; ++i) oss << std::hex << std::setw(2) << std::setfill('0') << (int)hash[i];
    return oss.str();
}

static std::string getPepper() {
    const char* p = std::getenv("JWT_SECRET");
    if (p && std::strlen(p) >= 8) return std::string(p);
    return "ghassan_pepper_fallback_32chars!";
}

static std::string pepperHash(const std::string& clientHash) {
    return sha256Hex(clientHash + getPepper());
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
        // P1 fix: server-side pepper — support both legacy plain and new peppered storage
        if (stored.empty())
            return {false, "", "", "", "This account uses social login", {}};
        std::string ph = pepperHash(password);
        bool ok = (stored == ph) || (stored == password);
        if (!ok)
            return {false, "", "", "", "Invalid email or password", {}};
        // Upgrade legacy plain to peppered in background (best-effort)
        if (stored == password && stored != ph) {
            try { db_->execSqlSync("UPDATE merchants SET password_hash=$1 WHERE id=$2", ph, uid); } catch (...) {}
        }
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
        std::string storedHash = pepperHash(passwordHash);
        db_->execSqlSync(
            "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash) "
            "VALUES ($1,$2,$3,$4,'','',$5)",
            id, name, phone, email, storedHash);
        Json::Value u;
        u["id"] = id; u["email"] = email; u["name"] = name;
        u["phone"] = phone; u["avatar_uri"] = "";
        return buildSuccess(id, u);
    } catch (const std::exception& e) {
        return {false, "", "", "", e.what(), {}};
    }
}

// Shared social login helper — SECURE: no email hijack
// Provider id is primary key (fb_<id>/x_<id>). Email is never used to merge accounts.
AuthResult AuthService::loginSocial(const std::string& providerId, const std::string& providerType,
                                     const std::string& email, const std::string& name,
                                     const std::string& avatar) {
    if (providerId.empty())
        return {false, "", "", "", "Provider ID missing", {}};
    std::string providerUid = providerType + "_" + providerId;
    std::string lookupEmail = email.empty() ? (providerUid + "@noemail.local") : email;
    try {
        // 1) Existing provider user -> return it (id is deterministic)
        auto provRes = db_->execSqlSync(
            "SELECT id,email,name,avatar_uri FROM merchants WHERE id=$1 AND is_banned=false",
            providerUid);
        if (!provRes.empty()) {
            Json::Value u;
            u["id"]         = provRes[0]["id"].as<std::string>();
            u["email"]      = provRes[0]["email"].as<std::string>();
            u["name"]       = provRes[0]["name"].as<std::string>();
            u["avatar_uri"] = provRes[0]["avatar_uri"].as<std::string>();
            return buildSuccess(providerUid, u);
        }
        // 2) Email already taken by different account (normal or other provider) -> reject hijack
        if (!email.empty()) {
            auto emailRes = db_->execSqlSync(
                "SELECT id FROM merchants WHERE email=$1 AND is_banned=false", email);
            if (!emailRes.empty()) {
                std::string existingId = emailRes[0]["id"].as<std::string>();
                if (existingId != providerUid) {
                    return {false, "", "", "", "Email already registered with different login method. Please login with email/password or the original provider.", {}};
                }
            }
        }
        // 3) New social user — create account (no password)
        std::string displayName = name.empty() ? std::string("User") : name;
        db_->execSqlSync(
            "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash) "
            "VALUES ($1,$2,'',$3,$4,'','')",
            providerUid, displayName, lookupEmail, avatar);
        Json::Value u;
        u["id"] = providerUid; u["email"] = lookupEmail;
        u["name"] = displayName; u["avatar_uri"] = avatar;
        return buildSuccess(providerUid, u);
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
        // P0 fix: verify JWT signature + type + expiry first (prevent forged tokens)
        std::string userId = jwt_->verifyRefreshToken(refreshToken);
        if (userId.empty()) return "";
        std::string hash = sha256Hex(refreshToken);
        auto res = db_->execSqlSync(
            "SELECT user_id FROM refresh_tokens WHERE token_hash=$1 AND expires_at > NOW()", hash);
        if (res.empty()) return "";
        std::string dbUser = res[0]["user_id"].as<std::string>();
        if (dbUser != userId) return "";
        return jwt_->generateAccessToken(userId, "");
    } catch (...) { return ""; }
}

bool AuthService::changePassword(const std::string& userId, const std::string& newPassword) {
    if (userId.empty() || newPassword.empty()) return false;
    try {
        auto res = db_->execSqlSync("SELECT id FROM merchants WHERE id=$1", userId);
        if (res.empty()) return false;
        db_->execSqlSync(
            "UPDATE merchants SET password_hash=$1 WHERE id=$2",
            pepperHash(newPassword), userId);
        // Invalidate every existing refresh session after a password change.
        try { db_->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId); } catch (...) {}
        return true;
    } catch (...) { return false; }
}

} // namespace services
