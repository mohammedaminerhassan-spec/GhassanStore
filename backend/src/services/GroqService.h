#pragma once
#include <string>
#include <memory>
#include "../utils/HttpClient.h"
namespace services {

struct ModerationResult {
    bool isSafe = false;
    bool providerFailed = false;
    std::string reason;
    std::string generatedDescription;
};

class GroqService {
public:
    explicit GroqService(std::string apiKey);
    std::string chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext);
    ModerationResult moderate(const std::string& title, const std::string& category,
                              const std::string& description, const std::string& lang,
                              long timeoutSeconds = 20);
private:
    std::string apiKey_;
    std::unique_ptr<::utils::HttpClient> http_;
};

}
