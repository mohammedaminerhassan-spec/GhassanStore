#pragma once
#include <string>
namespace services {
class PasswordService {
public:
    static bool hashPbkdf2(const std::string& password, std::string& outHash);
    static bool verifyPbkdf2(const std::string& password, const std::string& storedHash);
    static bool hashArgon2id(const std::string& password, std::string& outHash);
    static bool hash(const std::string& password, std::string& outHash);
    static bool verify(const std::string& password, const std::string& storedHash);
    static int configuredIterations();
    static std::string dummyHash();
    static bool needsRehash(const std::string& storedHash);
};
}