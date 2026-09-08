#pragma once
#include <string>
#include <memory>
#include <chrono>

/**
 * JWT HS256 with smart pointers, no leaks.
 * Generates tokens for normal login + Google login.
 * Facebook/X are kept as-is (no JWT issuance).
 */
namespace utils {

class JwtUtil {
public:
    explicit JwtUtil(std::string secret);
    // P2 FIX: امسح السر من RAM عند التدمير (كان يبقى في الذاكرة بعد الإغلاق).
    ~JwtUtil();
    // generate access token (15m) + refresh token (7d) — both stored in DB refresh_tokens
    std::string generateAccessToken(const std::string& userId, const std::string& email);
    std::string generateRefreshToken(const std::string& userId);
    // verify access token, returns userId or empty
    std::string verifyAccessToken(const std::string& token) const;
    static std::string base64UrlEncode(const std::string& input);
    static std::string base64UrlDecode(const std::string& input);
    static std::string hmacSha256(const std::string& key, const std::string& data);
    const std::string& getSecret() const { return secret_; }
private:
    std::string secret_;
};

} // namespace utils
