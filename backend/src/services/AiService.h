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
class AiService {
public:
    AiService();
    std::string chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext);
    ModerationResult moderate(const std::string& title, const std::string& category,
                              const std::string& description, const std::string& lang,
                              long timeoutSeconds = 20);
    ModerationResult moderateImages(const std::vector<std::string>& imageUrls,
                                    const std::string& title,
                                    const std::string& category,
                                    const std::string& description,
                                    const std::string& lang,
                                    long timeoutSeconds = 8);
    ModerationResult moderateVideo(const std::string& videoUrlOrPath,
                                   const std::string& title,
                                   const std::string& category,
                                   const std::string& description,
                                   const std::string& lang,
                                   long timeoutSeconds = 20);
private:
    std::unique_ptr<::utils::HttpClient> http_;
};
}
