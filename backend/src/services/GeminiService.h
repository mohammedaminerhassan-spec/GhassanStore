#pragma once
#include <string>
#include <memory>
#include "../utils/HttpClient.h"

/**
 * Gemini 2.5 Flash via libcurl — direct API, no server proxy needed in backend?
 * Backend uses this to moderate Reels before publish: if not allowed, reject.
 */
namespace services {

struct ModerationResult {
    bool isSafe = false;
    std::string reason;
    std::string generatedDescription;
};

class GeminiService {
public:
    explicit GeminiService(std::string apiKey);
    // moderate reels/content — gemini-2.5-flash
    ModerationResult moderate(const std::string& title, const std::string& category,
                              const std::string& description, const std::string& lang);
    std::string chatSalesCoach(const std::string& merchantName, int products, int reels,
                               const std::string& userMessage, const std::string& historyJson);
private:
    std::string apiKey_;
    std::unique_ptr<apputils::HttpClient> http_;
    std::string callGemini(const std::string& prompt);
};

} // namespace services
