#pragma once
#include <string>
namespace services {
class PasswordService {
public:
    static bool hashPbkdf2(const std::string& password, std::string& outHash);
    static bool verifyPbkdf2(const std::string& password, const std::string& storedHash);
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
