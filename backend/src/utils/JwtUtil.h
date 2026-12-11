#pragma once
#include <string>
#include <string_view>
#include <memory>
#include <chrono>
#include <mutex>
#include <list>
#include <array>
#include <unordered_map>
namespace utils {
class JwtUtil {
public:
    JwtUtil(std::string secret, std::string issuer = "ghassanstore",
            std::string audience = "ghassanstore-api");
    ~JwtUtil();
    std::string generateAccessToken(const std::string& userId, const std::string& email);
    std::string generateRefreshToken(const std::string& userId);
    std::string verifyAccessToken(const std::string& token) const;
    struct AccessVerification {
        bool ok{false};
        std::string userId;
        long long expSec{0};
    };
    AccessVerification verifyAccessTokenWithExp(std::string_view token) const;
    AccessVerification verifyAccessTokenWithExp(const std::string& token) const {
        return verifyAccessTokenWithExp(std::string_view(token));
    }
    std::string verifyRefreshToken(const std::string& token) const;
    long long tokenExp(const std::string& token) const;
    std::string hmacWithSecretSuffix(const std::string& suffix, const std::string& data) const;
    static std::string base64UrlEncode(const std::string& input);
    static std::string base64UrlDecode(const std::string& input);
    static std::string hmacSha256(const std::string& key, const std::string& data);
    static const std::string kIssuer;
    static const std::string kAudience;
private:
    std::string secret_;
    std::string issuer_;
    std::string audience_;
    struct VerifyCacheEntry {
        std::string uid;
        long expSec{0};
        std::chrono::steady_clock::time_point cachedAt{};
        std::list<std::string>::iterator lruIt{};
    };
    struct CacheShard {
        mutable std::mutex mtx;
        std::unordered_map<std::string, VerifyCacheEntry> map;
        std::list<std::string> lru;
        std::unordered_map<std::string, std::chrono::steady_clock::time_point> neg;
    };
    static constexpr std::size_t kNegCacheMax = 1024;
    static constexpr long kNegCacheTtlSec = 5;
    static constexpr std::size_t kShards = 4;
    static constexpr std::size_t kVerifyCacheMax = 8192 / kShards;
    static constexpr long kVerifyCacheTtlSec = 60;
    mutable std::array<CacheShard, kShards> shards_;
    size_t shardFor(const std::string& token) const {
        uint32_t h = 2166136261u;
        for (unsigned char c : token) {
            h ^= c;
            h *= 16777619u;
        }
        return h % kShards;
    }
};
}
