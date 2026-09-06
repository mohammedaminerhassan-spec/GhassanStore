#pragma once
#include <string>

namespace services {

class EmailService {
public:
    // Returns true only when an external email provider accepted the message.
    static bool send(const std::string& to, const std::string& subject, const std::string& textBody);
};

} // namespace services
