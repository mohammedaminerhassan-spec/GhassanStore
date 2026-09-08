#include "EmailService.h"
#include "../utils/HttpClient.h"
#include <json/json.h>
#include <cstdlib>

namespace services {

bool EmailService::send(const std::string& to, const std::string& subject, const std::string& textBody) {
    const char* key = std::getenv("RESEND_API_KEY");
    const char* from = std::getenv("RESET_FROM_EMAIL");
    if (!key || !*key || !from || !*from || to.empty()) return false;
    // P2 FIX: حدود صارمة قبل الذهاب للمزود — عنوان/موضوع ضخم يكلف ويكسر API.
    if (to.size() > 320 || subject.size() > 200 || textBody.size() > 10000) return false;
    Json::Value body;
    body["from"] = from;
    body["to"] = Json::arrayValue;
    body["to"][0] = to;
    body["subject"] = subject;
    body["text"] = textBody;
    Json::StreamWriterBuilder wb; wb["indentation"] = "";
    const std::string payload = Json::writeString(wb, body);
    utils::HttpClient client;
    const auto resp = client.postJsonWithHeaders(
        "https://api.resend.com/emails", payload,
        {"Content-Type: application/json", std::string("Authorization: Bearer ") + key});
    return resp.code >= 200 && resp.code < 300;
}

} // namespace services
