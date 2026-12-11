#include "Coalescer.h"
#include <trantor/utils/Logger.h>
#include <array>
#include <chrono>
#include <unordered_map>
#include <mutex>
#include <utility>
#include <vector>

namespace utils
{
namespace
{
struct Flight
{
    std::vector<Coalescer::Sink> sinks;
    std::size_t waiters{0};
    std::chrono::steady_clock::time_point startedAt{};
    bool completed{false};
    std::string payload;
    bool ok{false};
    std::chrono::steady_clock::time_point completedAt{};
};
constexpr std::size_t kMaxWaiters = 2048;
constexpr long kCompletedGraceMs = 250;
constexpr long kStaleFlightMs = 30 * 1000;
constexpr std::size_t kShards = 16;
constexpr std::size_t kMaxFlightsTotal = 4096;
constexpr std::size_t kMaxFlightsPerShard = kMaxFlightsTotal / kShards;

struct Shard
{
    std::mutex mtx;
    std::unordered_map<std::string, Flight> flights;
    std::chrono::steady_clock::time_point lastSweep{};
};

std::array<Shard, kShards>& shards()
{
    static std::array<Shard, kShards> s;
    return s;
}
Shard& shardFor(const std::string& key)
{
    return shards()[std::hash<std::string>{}(key) % kShards];
}

using ExpiredSinks = std::vector<Coalescer::Sink>;
void sweepLocked(Shard& sh, std::chrono::steady_clock::time_point now, ExpiredSinks& expired)
{
    if (std::chrono::duration_cast<std::chrono::milliseconds>(now - sh.lastSweep).count() < kCompletedGraceMs)
        return;
    sh.lastSweep = now;
    for (auto it = sh.flights.begin(); it != sh.flights.end();) {
        if (it->second.completed) {
            const auto age = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now - it->second.completedAt)
                                 .count();
            if (age > kCompletedGraceMs) {
                it = sh.flights.erase(it);
                continue;
            }
        } else {
            const auto age = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now - it->second.startedAt)
                                 .count();
            if (age > kStaleFlightMs) {
                LOG_WARN << "Coalescer: sweeping stale incomplete flight (key_len="
                         << it->first.size() << ", age_ms=" << age
                         << ", waiters=" << it->second.waiters << ")";
                for (auto& s : it->second.sinks) expired.push_back(std::move(s));
                it = sh.flights.erase(it);
                continue;
            }
        }
        ++it;
    }
}

void fireExpired(ExpiredSinks& expired)
{
    if (expired.empty()) return;
    LOG_WARN << "Coalescer: releasing " << expired.size() << " followers of stale flights with error";
    for (auto& sink : expired) {
        try { sink(std::string(), false); } catch (...) {}
    }
    expired.clear();
}
}

Coalescer::JoinResult Coalescer::join(const std::string& key, Sink sink)
{
    JoinResult result;
    if (key.empty()) {
        result.role = Role::Leader;
        return result;
    }
    auto& sh = shardFor(key);
    ExpiredSinks expired;
    {
        std::lock_guard<std::mutex> lk(sh.mtx);
        const auto now = std::chrono::steady_clock::now();
        sweepLocked(sh, now, expired);

        auto it = sh.flights.find(key);
        if (it == sh.flights.end()) {
            if (sh.flights.size() >= kMaxFlightsPerShard) {
                result.role = Role::Rejected;
            } else {
                Flight f;
                f.startedAt = now;
                f.sinks.reserve(16);
                f.sinks.push_back(std::move(sink));
                sh.flights.emplace(key, std::move(f));
                result.role = Role::Leader;
            }
        } else if (it->second.completed) {
            const auto age = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now - it->second.completedAt)
                                 .count();
            if (age <= kCompletedGraceMs) {
                result.role = Role::Ready;
                result.payload = it->second.payload;
                result.ok = it->second.ok;
            } else {
                sh.flights.erase(it);
                if (sh.flights.size() >= kMaxFlightsPerShard) {
                    result.role = Role::Rejected;
                } else {
                    Flight f;
                    f.startedAt = now;
                    f.sinks.reserve(16);
                    f.sinks.push_back(std::move(sink));
                    sh.flights.emplace(key, std::move(f));
                    result.role = Role::Leader;
                }
            }
        } else if (it->second.waiters >= kMaxWaiters) {
            result.role = Role::Rejected;
        } else {
            ++it->second.waiters;
            it->second.sinks.push_back(std::move(sink));
            result.role = Role::Follower;
        }
    }
    fireExpired(expired);
    return result;
}

void Coalescer::complete(const std::string& key, const std::string& payload, bool ok)
{
    if (key.empty())
        return;
    auto& sh = shardFor(key);
    std::vector<Sink> sinks;
    {
        std::lock_guard<std::mutex> lk(sh.mtx);
        auto it = sh.flights.find(key);
        if (it == sh.flights.end())
            return;
        if (it->second.completed)
            return;
        sinks = std::move(it->second.sinks);
        it->second.sinks.clear();
        it->second.waiters = 0;
        it->second.completed = true;
        it->second.payload = payload;
        it->second.ok = ok;
        it->second.completedAt = std::chrono::steady_clock::now();
    }
    for (auto& sink : sinks) {
        try {
            sink(payload, ok);
        } catch (const std::exception& e) {
            LOG_WARN << "Coalescer sink failed: " << e.what();
        } catch (...) {
            LOG_WARN << "Coalescer sink failed: unknown exception";
        }
    }
}

std::size_t Coalescer::inFlight()
{
    std::size_t n = 0;
    for (auto& sh : shards()) {
        ExpiredSinks expired;
        {
            std::lock_guard<std::mutex> lk(sh.mtx);
            sweepLocked(sh, std::chrono::steady_clock::now(), expired);
            for (const auto& kv : sh.flights) {
                if (!kv.second.completed)
                    ++n;
            }
        }
        fireExpired(expired);
    }
    return n;
}

std::size_t Coalescer::waiters()
{
    std::size_t n = 0;
    for (auto& sh : shards()) {
        std::lock_guard<std::mutex> lk(sh.mtx);
        for (const auto& kv : sh.flights)
            n += kv.second.waiters;
    }
    return n;
}
}
