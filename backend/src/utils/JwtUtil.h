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
    // M-2 combined verification: one HMAC+parse yields both uid and exp.
    // ChatWsController previously called verifyAccessToken() then tokenExp()
    // (a second base64 decode + simdjson parse of the same token per
    // connect); it should migrate to this to remove the double parse.
    // Old APIs above stay working for parallel callers.
    struct AccessVerification {
        bool ok{false};
        std::string userId;
        long long expSec{0};
    };
    AccessVerification verifyAccessTokenWithExp(std::string_view token) const;
    AccessVerification verifyAccessTokenWithExp(const std::string& token) const {
        return verifyAccessTokenWithExp(std::string_view(token));
    }
    // Full verification for type=refresh tokens (signature, exp/iat, iss/aud,
    // sub). Returns the subject userId, or "" on any failure. Callers must
    // use this instead of re-implementing checks against the raw secret.
    std::string verifyRefreshToken(const std::string& token) const;
    // exp claim (epoch seconds) of an ALREADY-VERIFIED token, for bounding
    // long-lived sessions (e.g. WebSocket connections) by the token lifetime.
    // Returns 0 when the payload cannot be parsed. Does NOT verify anything:
    // callers must only use this after verifyAccessToken/verifyRefreshToken
    // succeeded on the same token string.
    long long tokenExp(const std::string& token) const;
    // HMAC-SHA256 keyed with secret+suffix (e.g. email-code hashing), so the
    // secret itself is never exposed to callers.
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
        // M-2 negative cache: digest -> failure time. Forged-token floods
        // repeat the same bad token; caching the rejection for a few
        // seconds (bounded per shard) skips repeat HMAC+parse. Tokens are
        // immutable, so a rejected token cannot become valid later (exp
        // only shrinks validity), making this safe.
        std::unordered_map<std::string, std::chrono::steady_clock::time_point> neg;
    };
    static constexpr std::size_t kNegCacheMax = 1024;
    static constexpr long kNegCacheTtlSec = 5;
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
