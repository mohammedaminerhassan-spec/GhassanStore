#pragma once
#include <string>
#include <memory>
#include <chrono>

/**
 * JWT HS256 with smart pointers, no leaks.
 * Generates tokens for normal login + Google login.
 * Facebook/X are kept as-is (no JWT issuance).
 */
namespace apputils {

class JwtUtil {
public:
    explicit JwtUtil(std::string secret);
    // generate access token (15m) + refresh token (7d) — both stored in DB refresh_tokens
    std::string generateAccessToken(const std::string& userId, const std::string& email);
    std::string generateRefreshToken(const std::string& userId);
    // verify access token, returns userId or empty
    std::string verifyAccessToken(const std::string& token) const;
    // verify refresh token, returns userId or empty (P0 fix)
    std::string verifyRefreshToken(const std::string& token) const;
    static std::string base64UrlEncode(const std::string& input);
    static std::string base64UrlDecode(const std::string& input);
    static std::string hmacSha256(const std::string& key, const std::string& data);
private:
    std::string secret_;
};

} // namespace apputils
