#pragma once
#include <cstddef>
#include <functional>
#include <string>

namespace utils
{
class Coalescer
{
  public:
    using Sink = std::function<void(const std::string& payload, bool ok)>;

    enum class Role
    {
        Leader,
        Follower,
        Ready,
        Rejected
    };

    struct JoinResult
    {
        Role role{Role::Leader};
        std::string payload;
        bool ok{false};
    };

    static JoinResult join(const std::string& key, Sink sink);
    static void complete(const std::string& key, const std::string& payload, bool ok);
    static std::size_t inFlight();
    static std::size_t waiters();
};
class FlightGuard
{
  public:
    FlightGuard() = default;
    FlightGuard(std::string key, bool active) : key_(std::move(key)), active_(active)
    {
    }
    FlightGuard(const FlightGuard&) = delete;
    FlightGuard& operator=(const FlightGuard&) = delete;
    ~FlightGuard()
    {
        if (active_)
            Coalescer::complete(key_, std::string(), false);
    }
    void publish(const std::string& payload)
    {
        if (!active_)
            return;
        active_ = false;
        Coalescer::complete(key_, payload, true);
    }
    bool active() const
    {
        return active_;
    }

  private:
    std::string key_;
    bool active_{false};
};
}
