#pragma once
#include <string>
#include <memory>
#include <chrono>
#include <mutex>
#include <list>
#include <array>
#include <unordered_map>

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
    static const std::string kIssuer;
    static const std::string kAudience;
    const std::string& getSecret() const { return secret_; }
private:
    std::string secret_;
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
    };
    static constexpr std::size_t kShards = 4;
    static constexpr std::size_t kVerifyCacheMax = 4096 / kShards;
    static constexpr long kVerifyCacheTtlSec = 20;
    mutable std::array<CacheShard, kShards> shards_;
    size_t shardFor(const std::string& token) const {
        return std::hash<std::string>{}(token) % kShards;
    }
};

}
