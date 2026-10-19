#include "Coalescer.h"
#include <chrono>
#include <map>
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

// A single flight never has more than this many followers. Beyond that the
// result is not worth the memory of the sink list, and the caller is better
// off being rejected than parking another closure.
constexpr std::size_t kMaxWaiters = 512;
// How long a completed flight is kept for a late arrival.
constexpr long kCompletedGraceMs = 250;

std::mutex& mutex()
{
    static std::mutex m;
    return m;
}

std::map<std::string, Flight>& flights()
{
    static std::map<std::string, Flight> f;
    return f;
}
}  // namespace

Coalescer::JoinResult Coalescer::join(const std::string& key, Sink sink)
{
    JoinResult result;
    if (key.empty()) {
        result.role = Role::Leader;
        return result;
    }
    std::lock_guard<std::mutex> lk(mutex());
    auto& table = flights();
    const auto now = std::chrono::steady_clock::now();

    // Drop the flights that finished long enough ago.
    for (auto it = table.begin(); it != table.end();) {
        if (it->second.completed) {
            const auto age = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now - it->second.completedAt)
                                 .count();
            if (age > kCompletedGraceMs) {
                it = table.erase(it);
                continue;
            }
        }
        ++it;
    }

    auto it = table.find(key);
    if (it == table.end()) {
        Flight f;
        f.sinks.push_back(std::move(sink));
        table.emplace(key, std::move(f));
        result.role = Role::Leader;
        return result;
    }

    if (it->second.completed) {
        // The leader already finished. Serve this request from the result
        // instead of starting a new flight.
        result.role = Role::Ready;
        result.payload = it->second.payload;
        result.ok = it->second.ok;
        return result;
    }

    if (it->second.waiters >= kMaxWaiters) {
        // Too many followers already. Refuse this one rather than growing
        // the list without bound.
        result.role = Role::Rejected;
        return result;
    }
    ++it->second.waiters;
    it->second.sinks.push_back(std::move(sink));
    result.role = Role::Follower;
    return result;
}

void Coalescer::complete(const std::string& key, const std::string& payload, bool ok)
{
    if (key.empty())
        return;
    std::vector<Sink> sinks;
    {
        std::lock_guard<std::mutex> lk(mutex());
        auto& table = flights();
        auto it = table.find(key);
        if (it == table.end())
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
    // coalescer lock is held.
    for (auto& sink : sinks) {
        try {
            sink(payload, ok);
        } catch (...) {
        }
    }
}

std::size_t Coalescer::inFlight()
{
    std::lock_guard<std::mutex> lk(mutex());
    std::size_t n = 0;
    for (const auto& kv : flights()) {
        if (!kv.second.completed)
            ++n;
    }
    return n;
}

std::size_t Coalescer::waiters()
{
    std::lock_guard<std::mutex> lk(mutex());
    std::size_t n = 0;
    for (const auto& kv : flights())
        n += kv.second.waiters;
    return n;
}
}  // namespace utils
