#include "JwtUtil.h"
#include "JsonIn.h"
#include "JsonWrite.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/sha.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <chrono>
#include <cstdlib>
#include <stdexcept>
#include <sstream>
#include <iomanip>
namespace utils {
namespace {
// Token lifetimes are configuration, not constants: Config reads
// JWT_ACCESS_TTL_MIN / JWT_REFRESH_TTL_DAYS, so the signer must use the same
// values instead of silently ignoring them.
long long envClamped(const char* name, long long fallback, long long lo, long long hi) {
    if (const char* e = std::getenv(name)) {
        try {
            const long long v = std::stoll(e);
            return v < lo ? lo : (v > hi ? hi : v);
        } catch (...) {}
    }
    return fallback;
}
std::chrono::minutes accessTtl() {
    static const auto ttl = std::chrono::minutes(envClamped("JWT_ACCESS_TTL_MIN", 15, 1, 1440));
    return ttl;
}
std::chrono::hours refreshTtl() {
    static const auto ttl = std::chrono::hours(24 * envClamped("JWT_REFRESH_TTL_DAYS", 7, 1, 365));
    return ttl;
}
// Minimal JWT payload writer: {"k":v,...} with jsoncpp-compatible escaping
// and number spelling, but no value tree per token.
void appendJwtString(std::string& out, bool& first, const char* key, const std::string& value) {
    if (!first) out.push_back(',');
    first = false;
    out.push_back('"');
    out.append(key);
    out.append("\":");
    detail::appendEscaped(out, value.data(), value.size());
}
void appendJwtInt(std::string& out, bool& first, const char* key, long long value) {
    if (!first) out.push_back(',');
    first = false;
    out.push_back('"');
    out.append(key);
    out.append("\":");
    detail::appendInteger(out, value);
}
void openJwtObject(std::string& out, bool& first) {
    out.reserve(192);
    out.push_back('{');
    first = true;
}
void closeJwtObject(std::string& out) {
    out.push_back('}');
}
} // namespace
const std::string JwtUtil::kIssuer = "ghassanstore";
const std::string JwtUtil::kAudience = "ghassanstore-api";
JwtUtil::JwtUtil(std::string secret, std::string issuer, std::string audience)
    : secret_(std::move(secret)), issuer_(std::move(issuer)), audience_(std::move(audience)) {
    if (secret_.size() < 32) throw std::invalid_argument("JWT secret too short (min 32 chars)");
}
std::string JwtUtil::hmacWithSecretSuffix(const std::string& suffix, const std::string& data) const {
    return hmacSha256(secret_ + suffix, data);
}
std::string JwtUtil::verifyRefreshToken(const std::string& token) const {
    if (token.empty() || token.size() > 8192) return "";
    const size_t p1 = token.find('.');
    if (p1 == std::string::npos) return "";
    const size_t p2 = token.find('.', p1 + 1);
    if (p2 == std::string::npos) return "";
    const std::string encH = token.substr(0, p1);
    const std::string encP = token.substr(p1 + 1, p2 - p1 - 1);
    const std::string sig = token.substr(p2 + 1);
    const std::string headerJson = base64UrlDecode(encH);
    if (headerJson.empty()) return "";
    if (headerJson != "{\"alg\":\"HS256\",\"typ\":\"JWT\"}") {
        const auto h = JsonIn::parse(headerJson);
        if (!h) return "";
        if (h->get("alg", "").asString() != "HS256") return "";
        if (h->get("typ", "").asString() != "JWT") return "";
    }
    const std::string signing = encH + "." + encP;
    const std::string expected = base64UrlEncode(hmacSha256(secret_, signing));
    if (expected.empty() || sig.empty()) return "";
    if (expected.size() != sig.size() || CRYPTO_memcmp(expected.data(), sig.data(), expected.size()) != 0) return "";
    const std::string payloadJson = base64UrlDecode(encP);
    if (payloadJson.empty()) return "";
    const auto payload = JsonIn::parse(payloadJson);
    if (!payload) return "";
    const long long exp = payload->get("exp", 0).asInt64();
    const long long now = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    if (exp <= now) return "";
    const long long iat = payload->get("iat", 0).asInt64();
    if (iat > now + 60) return "";
    if (payload->get("type", "").asString() != "refresh") return "";
    if (payload->get("iss", "").asString() != issuer_) return "";
    if (payload->get("aud", "").asString() != audience_) return "";
    return payload->get("sub", "").asString();
}
long long JwtUtil::tokenExp(const std::string& token) const {
    // Unverified payload read for session bounding ONLY (see JwtUtil.h):
    // callers must have verified this exact token string first.
    try {
        if (token.empty() || token.size() > 8192) return 0;
        const size_t p1 = token.find('.');
        if (p1 == std::string::npos) return 0;
        const size_t p2 = token.find('.', p1 + 1);
        if (p2 == std::string::npos) return 0;
        const std::string payloadJson = base64UrlDecode(token.substr(p1 + 1, p2 - p1 - 1));
        if (payloadJson.empty()) return 0;
        const auto payload = JsonIn::parse(payloadJson);
        if (!payload) return 0;
        return payload->get("exp", 0).asInt64();
    } catch (...) {
        return 0;
    }
}
JwtUtil::~JwtUtil() {
    try { OPENSSL_cleanse(secret_.data(), secret_.size()); } catch (...) {}
}
std::string JwtUtil::base64UrlEncode(const std::string& input) {
    int inLen = static_cast<int>(input.size());
    int outLen = 4 * ((inLen + 2) / 3);
    std::string out;
    out.resize(outLen);
    int actual = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                                 reinterpret_cast<const unsigned char*>(input.data()), inLen);
    if (actual < 0) return {};
    out.resize(static_cast<size_t>(actual));
    for (auto &c : out) { if (c == '+') c = '-'; else if (c == '/') c = '_'; }
    while (!out.empty() && out.back() == '=') out.pop_back();
    return out;
}
std::string JwtUtil::base64UrlDecode(const std::string& input) {
    if (input.empty()) return "";
    if (input.size() > 8192) return "";
    std::string b64 = input;
    for (auto &c : b64) { if (c == '-') c = '+'; else if (c == '_') c = '/'; }
    size_t mod = b64.size() % 4;
    if (mod) b64.append(4 - mod, '=');
    std::string out;
    out.resize((b64.size()/4)*3);
    int len = EVP_DecodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                              reinterpret_cast<const unsigned char*>(b64.data()), static_cast<int>(b64.size()));
    if (len < 0) return "";
    size_t padCount = 0;
    if (!b64.empty() && b64.back() == '=') padCount++;
    if (b64.size() >= 2 && b64[b64.size()-2] == '=') padCount++;
    if ((size_t)len >= padCount) len -= (int)padCount;
    out.resize(len);
    return out;
}
std::string JwtUtil::hmacSha256(const std::string& key, const std::string& data) {
    unsigned char result[EVP_MAX_MD_SIZE];
    unsigned int len = 0;
    const unsigned char* ok = HMAC(EVP_sha256(),
         reinterpret_cast<const unsigned char*>(key.data()), static_cast<int>(key.size()),
         reinterpret_cast<const unsigned char*>(data.data()), data.size(),
         result, &len);
    // Fail closed: on HMAC()` failure len may stay 0 and the empty string
    // would otherwise compare equal to an empty signature in verify paths.
    if (!ok || len != 32) {
        OPENSSL_cleanse(result, sizeof(result));
        return {};
    }
    std::string out(reinterpret_cast<char*>(result), len);
    OPENSSL_cleanse(result, sizeof(result));
    return out;
}
std::string JwtUtil::generateAccessToken(const std::string& userId, const std::string& email) {
    // Static header never changes — pre-encode once (same bytes jsoncpp wrote).
    static const std::string kEncHeader = base64UrlEncode("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
    const auto now = std::chrono::system_clock::now();
    const auto exp = now + accessTtl();
    const long long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
    const long long iatSec = std::chrono::duration_cast<std::chrono::seconds>(now.time_since_epoch()).count();
    std::string payload;
    bool first = true;
    openJwtObject(payload, first);
    appendJwtString(payload, first, "sub", userId);
    appendJwtString(payload, first, "email", email);
    appendJwtInt(payload, first, "iat", iatSec);
    appendJwtInt(payload, first, "exp", expSec);
    appendJwtString(payload, first, "type", "access");
    appendJwtString(payload, first, "iss", issuer_);
    appendJwtString(payload, first, "aud", audience_);
    closeJwtObject(payload);
    const std::string encP = base64UrlEncode(payload);
    const std::string signing = kEncHeader + "." + encP;
    const std::string sig = base64UrlEncode(hmacSha256(secret_, signing));
    if (sig.empty()) return {};
    return signing + "." + sig;
}
std::string JwtUtil::generateRefreshToken(const std::string& userId) {
    static const std::string kEncHeader = base64UrlEncode("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
    const auto now = std::chrono::system_clock::now();
    const auto exp = now + refreshTtl();
    const long long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
    const long long iatSec = std::chrono::duration_cast<std::chrono::seconds>(now.time_since_epoch()).count();
    unsigned char jbuf[16] = {0};
    if (RAND_bytes(jbuf, sizeof(jbuf)) != 1) {
        OPENSSL_cleanse(jbuf, sizeof(jbuf));
        return {};
    }
    static constexpr char hexd[] = "0123456789abcdef";
    std::string jti;
    jti.reserve(32);
    for (unsigned char c : jbuf) { jti.push_back(hexd[c >> 4]); jti.push_back(hexd[c & 15]); }
    OPENSSL_cleanse(jbuf, sizeof(jbuf));
    std::string payload;
    bool first = true;
    openJwtObject(payload, first);
    appendJwtString(payload, first, "sub", userId);
    appendJwtString(payload, first, "jti", jti);
    appendJwtInt(payload, first, "iat", iatSec);
    appendJwtInt(payload, first, "exp", expSec);
    appendJwtString(payload, first, "type", "refresh");
    appendJwtString(payload, first, "iss", issuer_);
    appendJwtString(payload, first, "aud", audience_);
    closeJwtObject(payload);
    const std::string encP = base64UrlEncode(payload);
    const std::string signing = kEncHeader + "." + encP;
    const std::string sig = base64UrlEncode(hmacSha256(secret_, signing));
    if (sig.empty()) return {};
    return signing + "." + sig;
}
JwtUtil::AccessVerification JwtUtil::verifyAccessTokenWithExp(std::string_view token) const {
    AccessVerification fail;
    if (token.empty() || token.size() > 8192) return fail;

    // Hash the token for the cache key: never store raw tokens, and use a
    // cryptographic digest so a collision cannot return another user's uid.
    unsigned char digest[SHA256_DIGEST_LENGTH];
    SHA256(reinterpret_cast<const unsigned char*>(token.data()), token.size(), digest);
    static const char* kHex = "0123456789abcdef";
    std::string cacheKey;
    cacheKey.reserve(SHA256_DIGEST_LENGTH * 2);
    for (unsigned char b : digest) {
        cacheKey.push_back(kHex[b >> 4]);
        cacheKey.push_back(kHex[b & 0x0F]);
    }
    OPENSSL_cleanse(digest, sizeof(digest));

    const size_t shIdx = shardFor(cacheKey);
    auto& shard = shards_[shIdx];
    const auto negInsert = [&]() {
        std::lock_guard<std::mutex> lk(shard.mtx);
        if (shard.neg.size() >= kNegCacheMax) shard.neg.erase(shard.neg.begin());
        shard.neg[cacheKey] = std::chrono::steady_clock::now();
    };
    {
        const long nowSec = std::chrono::duration_cast<std::chrono::seconds>(
            std::chrono::system_clock::now().time_since_epoch()).count();
        std::lock_guard<std::mutex> lk(shard.mtx);
        auto it = shard.map.find(cacheKey);
        if (it != shard.map.end()) {
            const auto age = std::chrono::steady_clock::now() - it->second.cachedAt;
            if (age < std::chrono::seconds(kVerifyCacheTtlSec) && it->second.expSec > nowSec) {
                shard.lru.splice(shard.lru.begin(), shard.lru, it->second.lruIt);
                return AccessVerification{true, it->second.uid, it->second.expSec};
            }
            shard.lru.erase(it->second.lruIt);
            shard.map.erase(it);
        }
        // M-2 negative cache: skip repeat HMAC+parse for forged tokens.
        auto nit = shard.neg.find(cacheKey);
        if (nit != shard.neg.end()) {
            if (std::chrono::steady_clock::now() - nit->second < std::chrono::seconds(kNegCacheTtlSec))
                return fail;
            shard.neg.erase(nit);
        }
    }
    const auto failNeg = [&]() { negInsert(); return fail; };
    const size_t p1 = token.find('.');
    size_t p2 = std::string_view::npos;
    if (p1 != std::string_view::npos) p2 = token.find('.', p1+1);
    if (p1==std::string_view::npos || p2==std::string_view::npos) return failNeg();
    const std::string_view encHv = token.substr(0,p1);
    const std::string_view encPv = token.substr(p1+1, p2-p1-1);
    const std::string_view sigv = token.substr(p2+1);
    const std::string encH(encHv.data(), encHv.size());
    const std::string encP(encPv.data(), encPv.size());
    const std::string sig(sigv.data(), sigv.size());
    std::string headerJson = base64UrlDecode(encH);
    if (headerJson.empty()) return failNeg();
    if (headerJson != "{\"alg\":\"HS256\",\"typ\":\"JWT\"}") {
        const auto h = JsonIn::parse(headerJson);
        if (!h) return failNeg();
        if (h->get("alg", "").asString() != "HS256") return failNeg();
        if (h->get("typ", "").asString() != "JWT") return failNeg();
    }
    std::string signing = encH + "." + encP;
    std::string expected = base64UrlEncode(hmacSha256(secret_, signing));
    if (expected.empty() || sig.empty()) return failNeg();
    if (expected.size() != sig.size() || CRYPTO_memcmp(expected.data(), sig.data(), expected.size()) != 0) return failNeg();
    std::string payloadJson = base64UrlDecode(encP);
    if (payloadJson.empty()) return failNeg();
    const auto payload = JsonIn::parse(payloadJson);
    if (!payload) return failNeg();
    long exp = payload->get("exp", 0).asInt64();
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    if (exp <= now) return failNeg();
    long iat = payload->get("iat", 0).asInt64();
    if (iat > now + 60) return failNeg();
    if (payload->get("type","").asString() != "access") return failNeg();
    // iss and aud are mandatory - reject tokens missing them (security hardening)
    const std::string iss = payload->get("iss","").asString();
    const std::string aud = payload->get("aud","").asString();
    if (iss.empty() || iss != issuer_) return failNeg();
    if (aud.empty() || aud != audience_) return failNeg();
    std::string sub = payload->get("sub","").asString();
    if (sub.empty()) return failNeg();
    {
        std::lock_guard<std::mutex> lk(shard.mtx);
        shard.neg.erase(cacheKey);
        // Concurrent verifies of the same token must not push a second LRU
        // node: map.emplace() would keep the old iterator while the new node
        // leaked into the list, diverging lru/map and growing unbounded.
        auto existing = shard.map.find(cacheKey);
        if (existing != shard.map.end()) {
            existing->second.uid = sub;
            existing->second.expSec = exp;
            existing->second.cachedAt = std::chrono::steady_clock::now();
            shard.lru.splice(shard.lru.begin(), shard.lru, existing->second.lruIt);
        } else {
            if (shard.map.size() >= kVerifyCacheMax && !shard.lru.empty()) {
                const std::string oldest = shard.lru.back();
                shard.map.erase(oldest);
                shard.lru.pop_back();
            }
            // Lookups use the hashed cacheKey; storing under the raw token made
            // every lookup miss and re-do HMAC + JSON parsing on each request.
            shard.lru.push_front(cacheKey);
            VerifyCacheEntry entry;
            entry.uid = sub;
            entry.expSec = exp;
            entry.cachedAt = std::chrono::steady_clock::now();
            entry.lruIt = shard.lru.begin();
            shard.map.emplace(cacheKey, std::move(entry));
        }
    }
    return AccessVerification{true, sub, exp};
}
std::string JwtUtil::verifyAccessToken(const std::string& token) const {
    return verifyAccessTokenWithExp(std::string_view(token)).userId;
}
}
