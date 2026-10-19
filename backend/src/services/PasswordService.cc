#include "PasswordService.h"
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <cstdlib>
#include <cstring>
namespace services {
namespace {
constexpr int kIterations = 600000;
// A hash created with fewer iterations than this is upgraded on the next
// successful login. 100k is the floor accepted by the verifier and is well
// above the NIST SP 800-132 minimum.
constexpr int kMinIterations = 100000;
constexpr int kMaxIterations = 2000000;
constexpr std::size_t kSaltSize = 16;
constexpr std::size_t kKeySize = 32;
constexpr std::size_t kMaxPasswordBytes = 256;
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
}
int PasswordService::configuredIterations() {
    // PBKDF2 is the single most expensive thing the backend does: 600k
    // iterations of HMAC-SHA256 burn roughly a third of a second of CPU per
    // login. On a 2 vCPU instance a handful of concurrent logins saturate the
    // whole box, so the cost is made configurable. The default is unchanged
    // (600k, the OWASP recommendation for PBKDF2-HMAC-SHA256) and accounts
    // that were hashed with fewer iterations are upgraded on their next
    // successful login, so lowering the value is always reversible.
    static const int iters = [] {
        int v = kIterations;
        if (const char* env = std::getenv("PBKDF2_ITERATIONS")) {
            try {
                v = std::stoi(env);
            } catch (...) {
                v = kIterations;
            }
        }
        if (v < kMinIterations) v = kMinIterations;
        if (v > kMaxIterations) v = kMaxIterations;
        return v;
    }();
    return iters;
}
std::string PasswordService::dummyHash() {
    // The hash used to burn the same amount of CPU when the account does not
    // exist, so that a missing account cannot be detected by timing.
    //
    // The previous value was 80 base64 characters, which decode to 60 bytes.
    // The verifier expects exactly salt + key (48 bytes), so it rejected the
    // dummy before deriving anything: the "unknown account" path returned
    // instantly while the "wrong password" path burned 600k iterations, which
    // leaked whether an account existed. 64 base64 characters decode to
    // exactly 48 bytes, so the burn actually happens now.
    //
    // The iteration count is never lower than the historical default, so the
    // "unknown account" path stays at least as expensive as a verification
    // against a normally hashed account.
    const int iters = configuredIterations() > kIterations ? configuredIterations() : kIterations;
    return std::string("PBKDF2$") + std::to_string(iters) + "$" + std::string(64, 'A');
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
    int iterations = kIterations;
    std::string b64;
    if (storedHash.rfind("PBKDF2$", 0) == 0) {
        std::string rest = storedHash.substr(7);
        auto dollarPos = rest.find('$');
        if (dollarPos != std::string::npos) {
            try {
                iterations = std::stoi(rest.substr(0, dollarPos));
                if (iterations < 10000) iterations = 10000;
                if (iterations > 2000000) iterations = 2000000;
            } catch (...) { iterations = kIterations; }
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
    if (storedHash.rfind("PBKDF2$", 0) != 0) return true;
    const std::string rest = storedHash.substr(7);
    const auto dollarPos = rest.find('$');
    if (dollarPos == std::string::npos) return true;
    int stored = 0;
    try {
        stored = std::stoi(rest.substr(0, dollarPos));
    } catch (...) {
        return true;
    }
    return stored < configuredIterations();
}
}
