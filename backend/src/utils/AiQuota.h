#pragma once
#include "AuthGuard.h"
#include "Cache.h"
#include <chrono>
#include <mutex>
#include <string>
#include <unordered_map>
namespace utils {
// Single shared per-user AI quota service (replaces the divergent AiQuota
// copies that lived in AiController.cc and ModerationController.cc, whose
// separate Redis keys/local maps made budgets additive per system instead
// of per user). One Redis bucket per (class, day, user):
//   ai:quota:<class>:<day>:<uid>
// Local in-process fallback only when Redis is unreachable; fail-closed
// when the local map is saturated (evicting live counters would let a
// flood of distinct users reset everyone's quota).
enum class AiQuotaResult { Allowed, Exceeded, NoUser, Suspended };

class LocalAiQuota {
public:
    bool allow(const std::string& key, int cap, int units) {
        if (key.empty() || units < 1) return false;
        const long day = std::chrono::duration_cast<std::chrono::hours>(
                             std::chrono::system_clock::now().time_since_epoch())
                             .count() / 24;
        std::lock_guard<std::mutex> lk(mtx_);
        if (counts_.size() >= 50000) {
            for (auto it = counts_.begin(); it != counts_.end();) {
                if (it->second.day != day) it = counts_.erase(it);
                else ++it;
            }
            if (counts_.size() >= 50000) return false;
        }
        auto& e = counts_[key];
        if (e.day != day) { e.day = day; e.n = 0; }
        if (e.n + units > cap) return false;
        e.n += units;
        return true;
    }
private:
    std::mutex mtx_;
    struct Entry { long day{-1}; int n{0}; };
    std::unordered_map<std::string, Entry> counts_;
};

// Performs a blocking Redis round-trip: call only on worker-pool threads,
// never on a Drogon I/O thread. `units` charges multi-call endpoints
// (analyze-images fans out to up to 4 provider calls) honestly.
inline AiQuotaResult aiQuotaCheck(const std::string& uid, int cap, const char* quotaClass, int units = 1) {
    if (uid.empty()) return AiQuotaResult::NoUser;
    if (!callerActive(uid)) return AiQuotaResult::Suspended;
    const long day = std::chrono::duration_cast<std::chrono::hours>(
                         std::chrono::system_clock::now().time_since_epoch())
                         .count() / 24;
    const std::string rkey = "ai:quota:" + std::string(quotaClass) + ":" + std::to_string(day) + ":" + uid;
    if (RedisCache::instance().isAvailable()) {
        long long current = 0;
        bool ok = true;
        for (int i = 0; i < units; ++i) {
            ok = RedisCache::instance().incrWithTtl(rkey, 86400, current);
            if (!ok) break;
        }
        if (ok) return current > cap ? AiQuotaResult::Exceeded : AiQuotaResult::Allowed;
    }
    static LocalAiQuota quota;
    return quota.allow(rkey, cap, units) ? AiQuotaResult::Allowed : AiQuotaResult::Exceeded;
}
}  // namespace utils
