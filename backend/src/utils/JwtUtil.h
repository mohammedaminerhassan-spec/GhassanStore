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
        const size_t len = token.size();
        const size_t start = len > 32 ? len - 32 : 0;
        for (size_t i = start; i < len; ++i) {
            h ^= static_cast<uint8_t>(token[i]);
            h *= 16777619u;
        }
        return h % kShards;
    }
};
}
