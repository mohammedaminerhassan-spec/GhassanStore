#pragma once
#include "AuthGuard.h"
#include "Cache.h"
#include <array>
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
// Local in-process fallback only when Redis is known-unavailable BEFORE the
// attempt; fail-closed when the local map is saturated (evicting live
// counters would let a flood of distinct users reset everyone's quota).
enum class AiQuotaResult { Allowed, Exceeded, NoUser, Suspended };

class LocalAiQuota {
public:
    bool allow(const std::string& key, int cap, int units) {
        if (key.empty() || units < 1) return false;
        const long day = std::chrono::duration_cast<std::chrono::hours>(
                             std::chrono::system_clock::now().time_since_epoch())
                             .count() / 24;
        // H-4: sharded like RedisCache::incrLocalWithTtl (16 shards).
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
        // M-13: single Lua INCRBY atomic check-and-charge. Any Redis failure
        // after the attempt FAILS CLOSED — falling through to the local
        // counter could double-charge (Redis may have committed) or grant
        // budget twice across tiers.
        long long charged = 0;
        const bool ok = RedisCache::instance().incrByCapped(rkey, units, cap, 86400, charged);
        if (!ok) return AiQuotaResult::Exceeded;
        return charged >= 0 ? AiQuotaResult::Allowed : AiQuotaResult::Exceeded;
    }
    static LocalAiQuota quota;
    return quota.allow(rkey, cap, units) ? AiQuotaResult::Allowed : AiQuotaResult::Exceeded;
}
}  // namespace utils
