#pragma once
#include <string>

namespace services {

class PasswordService {
public:
    static bool hashPbkdf2(const std::string& password, std::string& outHash);
    static bool verifyPbkdf2(const std::string& password, const std::string& storedHash);
};

} // namespace services
