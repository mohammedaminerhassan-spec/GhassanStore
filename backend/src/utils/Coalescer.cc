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
    // A completed flight is kept for a short while so that a request that
    // arrives a few milliseconds after the leader finished is served from
    // the result instead of starting a second query. The window is tiny on
    // purpose: the point is to absorb the burst, not to keep a stale answer
    // around.
    bool completed{false};
    std::string payload;
    bool ok{false};
    std::chrono::steady_clock::time_point completedAt{};
};

// A single flight can now accommodate larger bursts without shedding requests prematurely.
constexpr std::size_t kMaxWaiters = 2048;
// How long a completed flight is kept for a late arrival.
constexpr long kCompletedGraceMs = 250;
// H-1: an incomplete flight older than this is swept and its followers are
// released with an error instead of parking forever behind a dead leader.
constexpr long kStaleFlightMs = 30 * 1000;
// H-1/M-7: sharded by key hash; distinct-flight cap is global (per-shard
// share), so a flood of distinct keys cannot grow the table without bound.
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

// Evicts completed flights past the grace window and incomplete flights
// older than kStaleFlightMs. Caller must hold the shard lock; expired
// sinks are MOVED OUT so the caller can fire them after unlocking
// (firing under the shard lock could deadlock on re-entrant join()).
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
}  // namespace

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
                // The leader already finished and result is fresh.
                result.role = Role::Ready;
                result.payload = it->second.payload;
                result.ok = it->second.ok;
            } else {
                // Flight expired; replace with new leader flight.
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
            // Too many followers already. Refuse this one rather than growing
            // the list without bound.
            result.role = Role::Rejected;
        } else {
            ++it->second.waiters;
            it->second.sinks.push_back(std::move(sink));
            result.role = Role::Follower;
        }
    }
    // Expired-flight sinks fire after unlocking (a sink may re-enter join()).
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
        // Exactly-once publish: a second complete() (e.g. FlightGuard dtor
        // racing publish()) must not overwrite the delivered payload.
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
    // The sinks run outside the lock: a sink answers an HTTP request and
    // may call back into the cache, which must not happen while the
    // coalescer lock is held. Payload copies are taken after unlocking
    // (M-7): the flight record above is what late Ready arrivals read.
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
}  // namespace utils
