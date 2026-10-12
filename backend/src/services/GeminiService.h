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

class GeminiService {
public:
    explicit GeminiService(std::string apiKey);

    ModerationResult moderate(const std::string& title, const std::string& category,
                              const std::string& description, const std::string& lang);
    std::string chatSalesCoach(const std::string& merchantName, int products, int reels,
                               const std::string& userMessage, const std::string& historyJson);
private:
    std::string apiKey_;
    std::unique_ptr<::utils::HttpClient> http_;
    std::string callGemini(const std::string& prompt);
};

}
