#include "PasswordService.h"
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <cstring>

namespace services {
namespace {
constexpr int kIterations = 600000;
constexpr std::size_t kSaltSize = 16;
constexpr std::size_t kKeySize = 32;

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

bool PasswordService::hashPbkdf2(const std::string& password, std::string& outHash) {
    if (password.empty() || password.size() > 256) return false;
    unsigned char salt[kSaltSize]{};
    unsigned char derived[kKeySize]{};
    if (RAND_bytes(salt, sizeof(salt)) != 1) return false;
    if (PKCS5_PBKDF2_HMAC(password.data(), static_cast<int>(password.size()), salt,
                          static_cast<int>(sizeof(salt)), kIterations, EVP_sha256(),
                          static_cast<int>(sizeof(derived)), derived) != 1) {
        OPENSSL_cleanse(derived, sizeof(derived));
        return false;
    }
    std::string payload(sizeof(salt) + sizeof(derived), '\0');
    std::memcpy(payload.data(), salt, sizeof(salt));
    std::memcpy(payload.data() + sizeof(salt), derived, sizeof(derived));
    OPENSSL_cleanse(derived, sizeof(derived));
    // Format: PBKDF2$iterations$base64(salt+derived) — allows iteration count migration
    outHash = "PBKDF2$" + std::to_string(kIterations) + "$" + base64Encode(reinterpret_cast<const unsigned char*>(payload.data()), static_cast<int>(payload.size()));
    OPENSSL_cleanse(payload.data(), payload.size());
    return outHash.size() > 12;
}

bool PasswordService::verifyPbkdf2(const std::string& password, const std::string& storedHash) {
    if (password.empty() || storedHash.empty()) return false;
    int iterations = kIterations;
    std::string b64;
    // Parse "PBKDF2$iterations$base64" (new) or "PBKDF2$base64" (legacy 600k)
    if (storedHash.rfind("PBKDF2$", 0) == 0) {
        std::string rest = storedHash.substr(7);
        auto dollarPos = rest.find('$');
        if (dollarPos != std::string::npos) {
            // New format: PBKDF2$iterations$base64
            try {
                iterations = std::stoi(rest.substr(0, dollarPos));
                // P0 FIX: clamp attacker-controlled iteration count (DoS: 1B iterations hangs cpuPool).
                if (iterations < 10000) iterations = 10000;
                if (iterations > 2000000) iterations = 2000000;
            } catch (...) { iterations = kIterations; }
            b64 = rest.substr(dollarPos + 1);
        } else {
            // Legacy format: PBKDF2$base64 (assume 600000 from old code)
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

} // namespace services
