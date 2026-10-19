#pragma once
#include <cstddef>
#include <functional>
#include <string>

namespace utils
{
// Collapses concurrent identical work into a single execution.
//
// The scenario
// ------------
// Two hundred users open the app at the same time and all ask for the same
// product feed page. The page is not in the cache yet (the cache entry
// lives for ten seconds), so without coalescing the backend runs two
// hundred identical database queries, produces two hundred identical 40 KB
// payloads and holds all of them in memory at the same time. With
// coalescing one query runs, one payload is produced, and the other 199
// requests are answered from that single result.
//
// This is the cheapest possible answer to "a lot of people are doing the
// same thing at the same time": the work is done once instead of N times,
// and the memory held at any moment is one payload instead of N.
//
// How it is used
// --------------
//     auto r = ::utils::Coalescer::join(key, sink);
//     if (r.role == ::utils::Coalescer::Role::Ready) {
//         serve(r.payload, r.ok);      // the flight had already finished
//         return;
//     }
//     if (r.role != ::utils::Coalescer::Role::Leader)
//         return;                      // a follower: the sink will fire
//     // Leader: do the work, then publish it.
//     ::utils::Coalescer::complete(key, payload, true);
//
// The leader registers its own sink as well, so the leader and the
// followers are served through exactly the same code path.
//
// Sinks are invoked outside the internal lock, on the thread that
// completed the flight. A sink that answers an HTTP request must hop back
// to the event loop first, which is what the controllers do.
class Coalescer
{
  public:
    // Called with the result of the flight. `ok` is false when the leader
    // failed, in which case the payload is empty.
    using Sink = std::function<void(const std::string& payload, bool ok)>;

    enum class Role
    {
        // This caller must run the work and then call complete().
        Leader,
        // A flight is already running. The sink was registered and will be
        // invoked when the leader completes. The caller must not do the
        // work.
        Follower,
        // The flight had already finished. The result is in the returned
        // struct and can be served straight away.
        Ready,
        // Too many followers are already parked on this flight. The caller
        // should shed the request instead of adding to the pile.
        Rejected
    };

    struct JoinResult
    {
        Role role{Role::Leader};
        std::string payload;
        bool ok{false};
    };

    static JoinResult join(const std::string& key, Sink sink);

    // Publishes the result of the flight and wakes up every follower.
    // Safe to call with ok=false to release the followers with an error.
    static void complete(const std::string& key, const std::string& payload, bool ok);

    // Number of flights currently in progress.
    static std::size_t inFlight();

    // Number of followers currently parked on a flight.
    static std::size_t waiters();
};

// Releases a flight exactly once, whether the work succeeded or not.
//
// The leader must always publish a result: a leader that dies without
// publishing leaves every follower parked on the flight forever, which is
// worse than the problem the coalescer solves. The guard publishes an error
// result from its destructor, and publish() cancels that.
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
}  // namespace utils
