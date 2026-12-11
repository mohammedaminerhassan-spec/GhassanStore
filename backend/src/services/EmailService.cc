#include "EmailService.h"
#include "../utils/HttpClient.h"
#include "../utils/CircuitBreaker.h"
#include "../utils/Cache.h"
#include "../utils/JsonWrite.h"
#include <trantor/utils/Logger.h>
#include <cctype>
#include <cstdlib>
#include <chrono>
#include <mutex>
#include <unordered_map>
#include <iterator>
#include <sstream>
namespace services {
namespace {
struct LocalCounter {
    long long count{0};
    std::chrono::steady_clock::time_point expires{};
};
std::mutex g_localMtx;
std::unordered_map<std::string, LocalCounter> g_local;

long long bumpLocal(const std::string& key, int windowSec) {
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(g_localMtx);
    static std::size_t sweepTicks = 0;
    if ((++sweepTicks % 64U) == 0U) {
        for (auto it = g_local.begin(); it != g_local.end();) {
            it = (now > it->second.expires) ? g_local.erase(it) : std::next(it);
        }
    }
    constexpr std::size_t kMaxLocalCounters = 50000;
    if (g_local.find(key) == g_local.end() && g_local.size() >= kMaxLocalCounters) {
        for (auto it = g_local.begin(); it != g_local.end();) {
            it = (now > it->second.expires) ? g_local.erase(it) : std::next(it);
        }
        if (g_local.size() >= kMaxLocalCounters) return (1LL << 40);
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
long long bumpCounter(const std::string& key, int windowSec, bool& fromRedis) {
    long long n = 0;
    fromRedis = ::utils::RedisCache::instance().incrWithTtl(key, windowSec, n);
    if (fromRedis) return n;
    return bumpLocal(key, windowSec);
}
void refundCounter(const std::string& key, int windowSec, bool fromRedis) {
    if (!fromRedis) {
        std::lock_guard<std::mutex> lk(g_localMtx);
        auto it = g_local.find(key);
        if (it != g_local.end() && it->second.count > 0) --it->second.count;
        return;
    }
    std::string cur;
    if (!::utils::RedisCache::instance().get(key, cur)) return;
    long long n = 0;
    try { n = std::stoll(cur); } catch (...) { return; }
    if (n <= 0) return;
    ::utils::RedisCache::instance().set(key, std::to_string(n - 1), windowSec);
}
bool isValidEmailAddress(const std::string& to) {
    if (to.size() < 3 || to.size() > 320) return false;
    const auto at = to.find('@');
    if (at == std::string::npos || at != to.rfind('@')) return false;
    if (at == 0 || at > 64) return false;
    const std::string local = to.substr(0, at);
    const std::string domain = to.substr(at + 1);
    if (domain.empty() || domain.size() > 253) return false;
    if (local.front() == '.' || local.back() == '.' || local.find("..") != std::string::npos) return false;
    for (unsigned char c : local) {
        if (c <= 0x20 || c == 0x7f || c == '"' || c == '(' || c == ')' || c == ',' ||
            c == ':' || c == ';' || c == '<' || c == '>' || c == '[' || c == ']' || c == '\\') return false;
    }
    if (domain.find('.') == std::string::npos) return false;
    size_t start = 0;
    std::string tld;
    while (start <= domain.size()) {
        const size_t dot = domain.find('.', start);
        const std::string label = domain.substr(start, dot == std::string::npos ? std::string::npos : dot - start);
        if (label.empty() || label.size() > 63) return false;
        if (label.front() == '-' || label.back() == '-') return false;
        for (unsigned char c : label) {
            if (!(std::isalnum(c) || c == '-')) return false;
        }
        tld = label;
        if (dot == std::string::npos) break;
        start = dot + 1;
    }
    if (tld.size() < 2) return false;
    for (unsigned char c : tld) if (!std::isalpha(c)) return false;
    return true;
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
        if (!isValidEmailAddress(to)) return false;
        if (to.find_first_of("\r\n") != std::string::npos) return false;
        if (subject.find_first_of("\r\n") != std::string::npos) return false;
        std::string toKey = to;
        for (char& c : toKey) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        static ::utils::CircuitBreaker breaker(10, std::chrono::seconds(30));
        if (!breaker.allow()) return false;
        ::utils::CircuitBreaker::ProbeGuard probeGuard(breaker);
        bool recipientFromRedis = false, globalFromRedis = false;
        const long long perRecipient = bumpCounter("email:to:" + toKey, 3600, recipientFromRedis);
        if (perRecipient >= 0 && perRecipient > kPerRecipientHourlyLimit) {
            LOG_WARN << "EmailService: hourly limit reached for recipient";
            return false;
        }
        const long long global = bumpCounter("email:global", 60, globalFromRedis);
        if (global >= 0 && global > kGlobalPerMinuteLimit) {
            LOG_WARN << "EmailService: global per-minute limit reached";
            refundCounter("email:to:" + toKey, 3600, recipientFromRedis);
            return false;
        }
        ::utils::JsonBuilder bodyB;
        bodyB.beginObj().strField("from", from).key("to").beginArr().str(to).endArr()
            .strField("subject", subject).strField("text", textBody).endObj();
        const std::string payload = bodyB.take();
        utils::HttpClient client;
        const auto resp = client.postJsonWithHeaders(
            "https://api.resend.com/emails", payload,
            {"Content-Type: application/json", std::string("Authorization: Bearer ") + key});
        if (resp.code >= 200 && resp.code < 300) {
            breaker.onSuccess();
            probeGuard.dismiss();
            return true;
        }
        if (resp.code == 0 || resp.code >= 500 || resp.code == 401 || resp.code == 403) {
            breaker.onFailure();
            probeGuard.dismiss();
        }
        if (resp.code >= 400 && resp.code < 500) {
            refundCounter("email:to:" + toKey, 3600, recipientFromRedis);
            refundCounter("email:global", 60, globalFromRedis);
        }
        if (resp.code == 0) {
            LOG_WARN << "EmailService: transport failure err=" << resp.error.substr(0, 120);
        } else if (resp.code == 429) {
            LOG_WARN << "EmailService: provider rate limited";
        } else if (resp.code >= 400) {
            LOG_WARN << "EmailService: provider rejected request code=" << resp.code;
        }
        return false;
    } catch (const std::exception& e) {
        LOG_WARN << "EmailService: send threw: " << e.what();
        return false;
    } catch (...) {
        LOG_WARN << "EmailService: send threw unknown exception";
        return false;
    }
}
}
