#include "EmailService.h"
#include "../utils/HttpClient.h"
#include "../utils/CircuitBreaker.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include <trantor/utils/Logger.h>
#include <cstdlib>
#include <chrono>

namespace services {

namespace {

long long bumpCounter(const std::string& key, int windowSec) {
    long long n = 0;
    if (::utils::RedisCache::instance().incrWithTtl(key, windowSec, n)) return n;
    return -1;
}

}

bool EmailService::send(const std::string& to, const std::string& subject, const std::string& textBody) {
    try {
        const char* key = std::getenv("RESEND_API_KEY");
        const char* from = std::getenv("RESET_FROM_EMAIL");
        if (!key || !*key || !from || !*from || to.empty()) return false;
        if (to.size() > 320 || subject.size() > 200 || textBody.size() > 10000) return false;
        if (to.find('@') == std::string::npos) return false;
        if (to.find_first_of("\r\n") != std::string::npos) return false;
        if (subject.find_first_of("\r\n") != std::string::npos) return false;

        const long long perRecipient = bumpCounter("email:to:" + to, 3600);
        if (perRecipient >= 0 && perRecipient > kPerRecipientHourlyLimit) {
            LOG_WARN << "EmailService: hourly limit reached for recipient";
            return false;
        }
        const long long global = bumpCounter("email:global", 60);
        if (global >= 0 && global > kGlobalPerMinuteLimit) {
            LOG_WARN << "EmailService: global per-minute limit reached";
            return false;
        }

        static ::utils::CircuitBreaker breaker(10, std::chrono::seconds(30));
        if (!breaker.allow()) return false;
        // A 4xx/429 response is neither success nor failure for the breaker, so
        // without this guard the probe granted above would stay in flight and
        // every later email would be rejected until the process restarts.
        ::utils::CircuitBreaker::ProbeGuard probeGuard(breaker);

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
        if (resp.code >= 200 && resp.code < 300) {
            breaker.onSuccess();
            probeGuard.dismiss();
            return true;
        }
        if (resp.code == 0 || resp.code >= 500) {
            breaker.onFailure();
            probeGuard.dismiss();
        }
        if (resp.code == 429) {
            LOG_WARN << "EmailService: provider rate limited, recipient=" << to;
        } else if (resp.code >= 400) {
            LOG_WARN << "EmailService: provider rejected request code=" << resp.code
                      << " recipient=" << to;
        }
        return false;
    } catch (...) {
        return false;
    }
}

}