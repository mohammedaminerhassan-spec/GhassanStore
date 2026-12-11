#pragma once
#include "AuthGuard.h"
#include "Cache.h"
#include <array>
#include <chrono>
#include <mutex>
#include <string>
#include <unordered_map>
namespace utils {
enum class AiQuotaResult { Allowed, Exceeded, NoUser, Suspended };

class LocalAiQuota {
public:
    bool allow(const std::string& key, int cap, int units) {
        if (key.empty() || units < 1) return false;
        const long day = std::chrono::duration_cast<std::chrono::hours>(
                             std::chrono::system_clock::now().time_since_epoch())
                             .count() / 24;
        Shard& sh = shards_[std::hash<std::string>{}(key) % kShards];
        std::lock_guard<std::mutex> lk(sh.mtx);
        if (sh.counts.size() >= 50000 / kShards) {
            for (auto it = sh.counts.begin(); it != sh.counts.end();) {
                if (it->second.day != day) it = sh.counts.erase(it);
                else ++it;
            }
            if (sh.counts.size() >= 50000 / kShards) return false;
        }
        auto& e = sh.counts[key];
        if (e.day != day) { e.day = day; e.n = 0; }
        if (e.n + units > cap) return false;
        e.n += units;
        return true;
    }
private:
    static constexpr std::size_t kShards = 16;
    struct Entry { long day{-1}; int n{0}; };
    struct Shard {
        std::mutex mtx;
        std::unordered_map<std::string, Entry> counts;
    };
    std::array<Shard, kShards> shards_;
};
inline AiQuotaResult aiQuotaCheck(const std::string& uid, int cap, const char* quotaClass, int units = 1) {
    if (uid.empty()) return AiQuotaResult::NoUser;
    if (!callerActive(uid)) return AiQuotaResult::Suspended;
    const long day = std::chrono::duration_cast<std::chrono::hours>(
                         std::chrono::system_clock::now().time_since_epoch())
                         .count() / 24;
    const std::string rkey = "ai:quota:" + std::string(quotaClass) + ":" + std::to_string(day) + ":" + uid;
    if (RedisCache::instance().isAvailable()) {
        long long charged = 0;
        const bool ok = RedisCache::instance().incrByCapped(rkey, units, cap, 86400, charged);
        if (!ok) return AiQuotaResult::Exceeded;
        return charged >= 0 ? AiQuotaResult::Allowed : AiQuotaResult::Exceeded;
    }
    static LocalAiQuota quota;
    return quota.allow(rkey, cap, units) ? AiQuotaResult::Allowed : AiQuotaResult::Exceeded;
}
}
