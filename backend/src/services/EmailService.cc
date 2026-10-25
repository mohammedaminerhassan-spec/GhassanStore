#include "EmailService.h"
#include "../utils/HttpClient.h"
#include "../utils/CircuitBreaker.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include <trantor/utils/Logger.h>
#include <cstdlib>
#include <chrono>
#include <mutex>
#include <unordered_map>
#include <iterator>
#include <sstream>
namespace services {
namespace {
// In-process fallback so the send limits never fail open. When Redis is
// unreachable bumpCounter returns -1, which previously skipped both checks
// entirely and turned a Redis outage into an unlimited outbound email blast.
struct LocalCounter {
    long long count{0};
    std::chrono::steady_clock::time_point expires{};
};
std::mutex g_localMtx;
std::unordered_map<std::string, LocalCounter> g_local;

long long bumpLocal(const std::string& key, int windowSec) {
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(g_localMtx);
    // FIX #4: sweep expired entries on every 64th call regardless of map size.
    // The old guard (size > 20000) meant servers with < 20k users never evicted
    // expired buckets, leaking RSS memory continuously.
    static std::size_t sweepTicks = 0;
    if ((++sweepTicks % 64U) == 0U) {
        for (auto it = g_local.begin(); it != g_local.end();) {
            it = (now > it->second.expires) ? g_local.erase(it) : std::next(it);
        }
    }
    auto& e = g_local[key];
    if (now > e.expires) {
        e.count = 1;
        e.expires = now + std::chrono::seconds(windowSec);
    } else {
        ++e.count;
    }
    return e.count;
}
long long bumpCounter(const std::string& key, int windowSec) {
    long long n = 0;
    if (::utils::RedisCache::instance().incrWithTtl(key, windowSec, n)) return n;
    return bumpLocal(key, windowSec);
}
std::string providerReason(const std::string& body) {
    if (body.empty() || body.size() > 4096) return {};
    Json::CharReaderBuilder rb;
    rb["collectComments"] = false;
    Json::Value v;
    std::string errs;
    std::istringstream is(body);
    if (!Json::parseFromStream(rb, is, &v, &errs)) return {};
    const std::string msg = v.get("message", "").asString();
    const std::string name = v.get("name", "").asString();
    std::string out = name.empty() ? msg : (name + ": " + msg);
    if (out.size() > 300) out.resize(300);
    return out;
}
const char* envValue(const char* primary, const char* fallback) {
    const char* v = std::getenv(primary);
    if (v && *v) return v;
    const char* f = std::getenv(fallback);
    return (f && *f) ? f : nullptr;
}
}
bool EmailService::send(const std::string& to, const std::string& subject, const std::string& textBody) {
    try {
        const char* key = std::getenv("RESEND_API_KEY");
        const char* from = envValue("RESEND_FROM_EMAIL", "RESET_FROM_EMAIL");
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
        ::utils::CircuitBreaker::ProbeGuard probeGuard(breaker);
        Json::Value body;
        body["from"] = from;
        body["to"] = Json::arrayValue;
        body["to"][0] = to;
        body["subject"] = subject;
        body["text"] = textBody;
        thread_local Json::StreamWriterBuilder wb; wb["indentation"] = "";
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
        if (resp.code == 0) {
            LOG_WARN << "EmailService: transport failure recipient=" << to
                      << " err=" << resp.error.substr(0, 200);
        } else if (resp.code == 429) {
            LOG_WARN << "EmailService: provider rate limited, recipient=" << to
                      << " reason=" << providerReason(resp.body);
        } else if (resp.code >= 400) {
            LOG_WARN << "EmailService: provider rejected request code=" << resp.code
                      << " recipient=" << to
                      << " from=" << from
                      << " reason=" << providerReason(resp.body);
        }
        return false;
    } catch (...) {
        return false;
    }
}
}
