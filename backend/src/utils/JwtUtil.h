#pragma once
#include <string>
#include <memory>
#include <chrono>

namespace utils {

class JwtUtil {
public:
    explicit JwtUtil(std::string secret);

    ~JwtUtil();

    std::string generateAccessToken(const std::string& userId, const std::string& email);
    std::string generateRefreshToken(const std::string& userId);

    std::string verifyAccessToken(const std::string& token) const;
    static std::string base64UrlEncode(const std::string& input);
    static std::string base64UrlDecode(const std::string& input);
    static std::string hmacSha256(const std::string& key, const std::string& data);
    const std::string& getSecret() const { return secret_; }
private:
    std::string secret_;
};

}
