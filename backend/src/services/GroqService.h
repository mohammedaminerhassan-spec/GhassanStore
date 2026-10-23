#pragma once
#include <string>
#include <memory>
#include <vector>
#include "../utils/HttpClient.h"
namespace services {
struct ModerationResult {
    bool isSafe = false;
    bool providerFailed = false;
    std::string reason;
    std::string generatedDescription;
    std::vector<std::string> violations;
    float confidenceScore = 0.0f;
};
class GroqService {
public:
    GroqService(std::string assistantApiKey, std::string moderationApiKey);
    std::string chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext);
    ModerationResult moderate(const std::string& title, const std::string& category,
                              const std::string& description, const std::string& lang,
                              long timeoutSeconds = 20);
    // URL-based visual moderation avoids putting multi-megabyte image payloads
    // into backend RAM. The provider supports at most three images per request.
    ModerationResult moderateImages(const std::vector<std::string>& imageUrls,
                                    const std::string& title,
                                    const std::string& category,
                                    const std::string& description,
                                    const std::string& lang,
                                    long timeoutSeconds = 8);
private:
    std::string assistantApiKey_;
    std::string moderationApiKey_;
    std::unique_ptr<::utils::HttpClient> http_;
};
}
