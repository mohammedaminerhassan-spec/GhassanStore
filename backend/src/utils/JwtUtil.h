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
    JwtUtil(std::string secret, std::string issuer = "ghassanstore",
            std::string audience = "ghassanstore-api");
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
    const std::string& getIssuer() const { return issuer_; }
    const std::string& getAudience() const { return audience_; }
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
    };
    static constexpr std::size_t kShards = 4;
    // The cache was 4096 entries with a 20 s TTL. With a 15 minute access
    // token lifetime and a busy marketplace, that is a 3x miss rate on every
    // authenticated request, and a miss costs a full HMAC-SHA256 plus a
    // jsoncpp parse of the payload. 8192 entries with a 60 s TTL keeps the hit
    // rate high for a few MB of RAM. Access tokens are not revocable (only
    // refresh tokens are), so a longer verification cache does not extend the
    // lifetime of anything.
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
