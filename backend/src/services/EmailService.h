#pragma once
#include <string>

namespace services {

class EmailService {
public:

    static constexpr int kPerRecipientHourlyLimit = 3;
    static constexpr int kGlobalPerMinuteLimit = 60;

    static bool send(const std::string& to, const std::string& subject, const std::string& textBody);
};

}