#pragma once
#include <string>
#include <memory>
#include "../utils/HttpClient.h"

namespace services {

class GroqService {
public:
    explicit GroqService(std::string apiKey);
    std::string chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext);
private:
    std::string apiKey_;
    std::unique_ptr<apputils::HttpClient> http_;
};

} // namespace services
