#pragma once
#include <string>

namespace services {

class EmailService {
public:

    static bool send(const std::string& to, const std::string& subject, const std::string& textBody);
};

}
