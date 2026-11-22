#pragma once
#include <string>
namespace services {
class PasswordService {
public:
    // PBKDF2-HMAC-SHA256 (legacy - for verification of existing hashes)
    static bool hashPbkdf2(const std::string& password, std::string& outHash);
    static bool verifyPbkdf2(const std::string& password, const std::string& storedHash);
    
    // Argon2id (preferred for new password hashes - OWASP recommended)
    static bool hashArgon2id(const std::string& password, std::string& outHash);
    
    // Default hash function - uses Argon2id when available, falls back to PBKDF2
    static bool hash(const std::string& password, std::string& outHash);
    
    // Verify any supported hash format (PBKDF2 or Argon2id)
    static bool verify(const std::string& password, const std::string& storedHash);
    
    // PBKDF2 iteration count used for new hashes. Read once from the
    // PBKDF2_ITERATIONS environment variable, clamped to a safe range.
    static int configuredIterations();
    
    // A hash used to burn the same amount of CPU as a real verification when
    // the account does not exist, so that a missing account cannot be
    // detected by timing.
    static std::string dummyHash();
    
    // True when the stored hash was created with fewer iterations than the
    // configured value, so it can be upgraded on the next successful login.
    static bool needsRehash(const std::string& storedHash);
};
}