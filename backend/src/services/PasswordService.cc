#include "PasswordService.h"
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <cstdlib>
#include <cstring>
#ifdef HAVE_ARGON2
#include <argon2.h>
#endif
namespace services {
namespace {
constexpr int kPbkdf2Iterations = 600000;
constexpr int kPbkdf2MinIterations = 100000;
constexpr int kPbkdf2MaxIterations = 2000000;
constexpr std::size_t kSaltSize = 16;
constexpr std::size_t kKeySize = 32;
constexpr std::size_t kMaxPasswordBytes = 256;

// Argon2id parameters (OWASP recommended for 2024)
constexpr uint32_t kArgon2TimeCost = 1;           // 1 iteration
constexpr uint32_t kArgon2MemoryCost = 19456;     // 19 MiB
constexpr uint32_t kArgon2Parallelism = 1;        // 1 thread
constexpr std::size_t kArgon2SaltSize = 16;
constexpr std::size_t kArgon2HashSize = 32;

std::string base64Encode(const unsigned char* data, int len) {
    std::string out(4 * ((static_cast<std::size_t>(len) + 2) / 3), '\0');
    int n = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(out.data()), data, len);
    if (n <= 0) return {};
    out.resize(static_cast<std::size_t>(n));
    while (!out.empty() && out.back() == '=') out.pop_back();
    return out;
}

bool base64Decode(std::string b64, std::string& out) {
    for (char& c : b64) { if (c == '-') c = '+'; else if (c == '_') c = '/'; }
    while (b64.size() % 4) b64.push_back('=');
    out.resize((b64.size() / 4) * 3);
    int n = EVP_DecodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                            reinterpret_cast<const unsigned char*>(b64.data()),
                            static_cast<int>(b64.size()));
    if (n < 0) return false;
    std::size_t pad = 0;
    if (!b64.empty() && b64.back() == '=') ++pad;
    if (b64.size() > 1 && b64[b64.size()-2] == '=') ++pad;
    if (static_cast<std::size_t>(n) < pad) return false;
    out.resize(static_cast<std::size_t>(n) - pad);
    return true;
}

std::string argon2idEncode(const std::string& salt, const std::string& hash) {
    std::string payload(kArgon2SaltSize + kArgon2HashSize, '\0');
    std::memcpy(payload.data(), salt.data(), kArgon2SaltSize);
    std::memcpy(payload.data() + kArgon2SaltSize, hash.data(), kArgon2HashSize);
    return "ARGON2ID$v=19$m=" + std::to_string(kArgon2MemoryCost) +
           ",t=" + std::to_string(kArgon2TimeCost) +
           ",p=" + std::to_string(kArgon2Parallelism) +
           "$" + base64Encode(reinterpret_cast<const unsigned char*>(payload.data()), static_cast<int>(payload.size()));
}

struct Argon2Params {
    uint32_t m = 0;
    uint32_t t = 0;
    uint32_t p = 0;
};

bool parseStrictUint(const std::string& s, uint32_t& out) {
    if (s.empty() || s.size() > 10) return false;
    uint64_t v = 0;
    for (char c : s) {
        if (c < '0' || c > '9') return false;
        v = v * 10 + static_cast<uint64_t>(c - '0');
        if (v > 0xFFFFFFFFULL) return false;
    }
    out = static_cast<uint32_t>(v);
    return true;
}

// Exact parse of ARGON2ID$v=19$m=<uint>,t=<uint>,p=<uint>$<base64(salt+hash)>.
// Substring searches ("m=19456" inside "m=194560") accepted malformed params,
// and verification must use the STORED params so a future cost upgrade does
// not invalidate existing hashes (needsRehash then migrates them).
bool argon2idDecode(const std::string& stored, std::string& salt, std::string& hash, Argon2Params& params) {
    if (stored.rfind("ARGON2ID$", 0) != 0) return false;
    const std::string rest = stored.substr(9);
    const auto lastDollar = rest.rfind('$');
    if (lastDollar == std::string::npos) return false;
    const std::string head = rest.substr(0, lastDollar);
    const std::string b64 = rest.substr(lastDollar + 1);
    const auto dollarPos = head.find('$');
    if (dollarPos == std::string::npos) return false;
    if (head.substr(0, dollarPos) != "v=19") return false;
    const std::string paramSeg = head.substr(dollarPos + 1);
    params = Argon2Params{};
    std::size_t start = 0;
    while (start <= paramSeg.size()) {
        const auto comma = paramSeg.find(',', start);
        const std::string seg = paramSeg.substr(start, comma == std::string::npos ? std::string::npos : comma - start);
        const auto eq = seg.find('=');
        if (eq == std::string::npos || eq == 0 || eq + 1 >= seg.size()) return false;
        uint32_t value = 0;
        if (!parseStrictUint(seg.substr(eq + 1), value)) return false;
        const std::string key = seg.substr(0, eq);
        if (key == "m") { if (params.m != 0) return false; params.m = value; }
        else if (key == "t") { if (params.t != 0) return false; params.t = value; }
        else if (key == "p") { if (params.p != 0) return false; params.p = value; }
        else return false;
        if (comma == std::string::npos) break;
        start = comma + 1;
    }
    // Sanity bounds: a crafted stored hash must not turn verify() into a
    // memory/CPU bomb (m is KiB per lane). Caps for VERIFY (stored params):
    // m <= 262144 KiB (256 MiB) and total work m*t <= 524288 KiB-passes, so a
    // tampered row cannot force multi-GB/CPU-heavy derivations at login.
    if (params.m < 1024 || params.m > 262144) return false;
    if (params.t < 1 || params.t > 10) return false;
    if (params.p < 1 || params.p > 16) return false;
    if (static_cast<uint64_t>(params.m) * static_cast<uint64_t>(params.t) > 524288ULL) return false;
    std::string decoded;
    if (!base64Decode(b64, decoded) || decoded.size() != kArgon2SaltSize + kArgon2HashSize) return false;
    salt = decoded.substr(0, kArgon2SaltSize);
    hash = decoded.substr(kArgon2SaltSize, kArgon2HashSize);
    return true;
}
} // namespace

int PasswordService::configuredIterations() {
    static const int iters = [] {
        int v = kPbkdf2Iterations;
        if (const char* env = std::getenv("PBKDF2_ITERATIONS")) {
            try { v = std::stoi(env); } catch (...) { v = kPbkdf2Iterations; }
        }
        if (v < kPbkdf2MinIterations) v = kPbkdf2MinIterations;
        if (v > kPbkdf2MaxIterations) v = kPbkdf2MaxIterations;
        return v;
    }();
    return iters;
}

std::string PasswordService::dummyHash() {
    // Same KDF and cost as real hashes, otherwise the "no such account" path is
    // measurably faster than a wrong password and becomes a user-enumeration
    // oracle.
#ifdef HAVE_ARGON2
    static const std::string kDummy = [] {
        std::string payload(kArgon2SaltSize + kArgon2HashSize, '\0');
        for (std::size_t i = 0; i < payload.size(); ++i)
            payload[i] = static_cast<char>('A' + (i % 23));
        return argon2idEncode(payload.substr(0, kArgon2SaltSize),
                              payload.substr(kArgon2SaltSize, kArgon2HashSize));
    }();
    return kDummy;
#else
    return std::string("PBKDF2$") + std::to_string(configuredIterations()) + "$" + std::string(64, 'A');
#endif
}

bool PasswordService::hashPbkdf2(const std::string& password, std::string& outHash) {
    if (password.empty() || password.size() > kMaxPasswordBytes) return false;
    const int iterations = configuredIterations();
    unsigned char salt[kSaltSize]{};
    unsigned char derived[kKeySize]{};
    if (RAND_bytes(salt, sizeof(salt)) != 1) return false;
    if (PKCS5_PBKDF2_HMAC(password.data(), static_cast<int>(password.size()), salt,
                          static_cast<int>(sizeof(salt)), iterations, EVP_sha256(),
                          static_cast<int>(sizeof(derived)), derived) != 1) {
        OPENSSL_cleanse(derived, sizeof(derived));
        return false;
    }
    std::string payload(sizeof(salt) + sizeof(derived), '\0');
    std::memcpy(payload.data(), salt, sizeof(salt));
    std::memcpy(payload.data() + sizeof(salt), derived, sizeof(derived));
    OPENSSL_cleanse(derived, sizeof(derived));
    outHash = "PBKDF2$" + std::to_string(iterations) + "$" + base64Encode(reinterpret_cast<const unsigned char*>(payload.data()), static_cast<int>(payload.size()));
    OPENSSL_cleanse(payload.data(), payload.size());
    return outHash.size() > 12;
}

bool PasswordService::verifyPbkdf2(const std::string& password, const std::string& storedHash) {
    if (password.empty() || password.size() > kMaxPasswordBytes) return false;
    if (storedHash.empty() || storedHash.size() > 256) return false;
    
    // Check if it's Argon2id
    if (storedHash.rfind("ARGON2ID$", 0) == 0) {
#ifdef HAVE_ARGON2
        std::string salt, hash;
        Argon2Params params;
        if (!argon2idDecode(storedHash, salt, hash, params)) return false;
        std::string computedHash(kArgon2HashSize, '\0');
        int rc = argon2id_hash_raw(params.t, params.m, params.p,
                                   password.data(), password.size(),
                                   reinterpret_cast<const uint8_t*>(salt.data()), salt.size(),
                                   reinterpret_cast<uint8_t*>(computedHash.data()), computedHash.size());
        if (rc != ARGON2_OK) return false;
        const bool ok = CRYPTO_memcmp(computedHash.data(), hash.data(), kArgon2HashSize) == 0;
        OPENSSL_cleanse(computedHash.data(), computedHash.size());
        return ok;
#else
        return false; // Argon2 not available
#endif
    }
    
    // PBKDF2 verification (backward compatibility)
    int iterations = kPbkdf2Iterations;
    std::string b64;
    if (storedHash.rfind("PBKDF2$", 0) == 0) {
        std::string rest = storedHash.substr(7);
        auto dollarPos = rest.find('$');
        if (dollarPos != std::string::npos) {
            uint32_t parsed = 0;
            if (!parseStrictUint(rest.substr(0, dollarPos), parsed)) return false;
            // Reject out-of-range STORED iterations; never clamp. Clamping a
            // tampered row (e.g. 1 or 999999999) to a valid count would both
            // accept a weakened hash and turn verify into a CPU bomb.
            if (parsed < static_cast<uint32_t>(kPbkdf2MinIterations) ||
                parsed > static_cast<uint32_t>(kPbkdf2MaxIterations)) return false;
            iterations = static_cast<int>(parsed);
            b64 = rest.substr(dollarPos + 1);
        } else {
            iterations = 600000;
            b64 = rest;
        }
    } else {
        b64 = storedHash;
    }
    std::string decoded;
    if (!base64Decode(b64, decoded) || decoded.size() != kSaltSize + kKeySize) return false;
    unsigned char derived[kKeySize]{};
    const auto* salt = reinterpret_cast<const unsigned char*>(decoded.data());
    if (PKCS5_PBKDF2_HMAC(password.data(), static_cast<int>(password.size()), salt,
                          static_cast<int>(kSaltSize), iterations, EVP_sha256(),
                          static_cast<int>(sizeof(derived)), derived) != 1) {
        OPENSSL_cleanse(derived, sizeof(derived));
        return false;
    }
    const bool ok = CRYPTO_memcmp(derived, decoded.data() + kSaltSize, kKeySize) == 0;
    OPENSSL_cleanse(derived, sizeof(derived));
    OPENSSL_cleanse(decoded.data(), decoded.size());
    return ok;
}

bool PasswordService::needsRehash(const std::string& storedHash) {
    // Argon2id hashes need a rehash only when their stored params differ
    // from the current creation params (exact parse; malformed = rehash).
    if (storedHash.rfind("ARGON2ID$", 0) == 0) {
        std::string salt, hash;
        Argon2Params params;
        if (!argon2idDecode(storedHash, salt, hash, params)) return true;
        return params.m != kArgon2MemoryCost || params.t != kArgon2TimeCost || params.p != kArgon2Parallelism;
    }
    // PBKDF2 needs rehash if iterations < configured
    if (storedHash.rfind("PBKDF2$", 0) != 0) return true;
    const std::string rest = storedHash.substr(7);
    const auto dollarPos = rest.find('$');
    if (dollarPos == std::string::npos) return true;
    uint32_t stored = 0;
    if (!parseStrictUint(rest.substr(0, dollarPos), stored)) return true;
    return static_cast<long long>(stored) < configuredIterations();
}

// New function: hash with Argon2id (preferred for new passwords)
bool PasswordService::hashArgon2id(const std::string& password, std::string& outHash) {
    if (password.empty() || password.size() > kMaxPasswordBytes) return false;
#ifdef HAVE_ARGON2
    std::string salt(kArgon2SaltSize, '\0');
    if (RAND_bytes(reinterpret_cast<unsigned char*>(salt.data()), salt.size()) != 1) return false;
    std::string hash(kArgon2HashSize, '\0');
    int rc = argon2id_hash_raw(kArgon2TimeCost, kArgon2MemoryCost, kArgon2Parallelism,
                               password.data(), password.size(),
                               reinterpret_cast<const uint8_t*>(salt.data()), salt.size(),
                               reinterpret_cast<uint8_t*>(hash.data()), hash.size());
    if (rc != ARGON2_OK) return false;
    outHash = argon2idEncode(salt, hash);
    OPENSSL_cleanse(salt.data(), salt.size());
    OPENSSL_cleanse(hash.data(), hash.size());
    return true;
#else
    // Fallback to PBKDF2 if Argon2 not available
    return hashPbkdf2(password, outHash);
#endif
}

// Overload: use Argon2id by default for new passwords
bool PasswordService::hash(const std::string& password, std::string& outHash) {
    return hashArgon2id(password, outHash);
}

// Unified verify function - detects format and delegates appropriately
bool PasswordService::verify(const std::string& password, const std::string& storedHash) {
    // Hash creation caps passwords at kMaxPasswordBytes, so anything larger
    // can never match; reject before the Argon2 branch hashes it (CPU DoS).
    if (password.empty() || password.size() > kMaxPasswordBytes) return false;
    if (storedHash.rfind("ARGON2ID$", 0) == 0) {
#ifdef HAVE_ARGON2
        std::string salt, hash;
        Argon2Params params;
        if (!argon2idDecode(storedHash, salt, hash, params)) return false;
        std::string computedHash(kArgon2HashSize, '\0');
        int rc = argon2id_hash_raw(params.t, params.m, params.p,
                                   password.data(), password.size(),
                                   reinterpret_cast<const uint8_t*>(salt.data()), salt.size(),
                                   reinterpret_cast<uint8_t*>(computedHash.data()), computedHash.size());
        if (rc != ARGON2_OK) return false;
        const bool ok = CRYPTO_memcmp(computedHash.data(), hash.data(), kArgon2HashSize) == 0;
        OPENSSL_cleanse(computedHash.data(), computedHash.size());
        return ok;
#else
        return false;
#endif
    }
    // PBKDF2 verification (backward compatibility)
    return verifyPbkdf2(password, storedHash);
}
} // namespace services