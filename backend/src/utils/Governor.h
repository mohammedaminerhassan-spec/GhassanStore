#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <string>

namespace utils
{
// Admission control for the whole process.
//
// The problem this solves
// ----------------------
// Drogon gives every request to a thread, and this backend runs inside a
// container limited to 1.5 CPUs. When a burst of expensive work lands (a
// reel upload, an AI call, a moderation sweep), the worker queues fill up,
// the threads block on the database, and the cheap reads that arrive in
// parallel end up queued behind them.
//
// Two things go wrong at the same time:
//
//   1. Latency collapse. A cached read that takes 40 microseconds waits
//      behind a 4 second database call, because they share a queue.
//   2. Memory growth. Every queued request holds its HttpRequest, its
//      captured state and - for uploads - up to 1 MB of body buffer in
//      memory. 100 queued uploads is 100 MB of resident memory that the
//      process cannot get rid of, and the container gets OOM killed long
//      before the work is done.
//
// The fix
// -------
// A weighted admission budget. Every route declares the class of work it
// does, each class has its own concurrency limit, and a request that does
// not fit is rejected immediately with 503 and a Retry-After header. The
// request is refused in microseconds instead of being queued for minutes,
// and the client can retry somewhere else or later.
//
// A light read is not allowed to be starved by a heavy upload, because the
// two classes draw from separate budgets.
//
// Budgets are deliberately small. The free tier cannot be rescued by
// adding concurrency: more threads on 1.5 CPUs only moves the queue from
// the heap to the run queue. The point of a budget is to keep the resident
// set flat and the p99 latency flat while the load is above what the
// machine can serve.
class Governor
{
  public:
    enum class Class
    {
        // Served entirely from the in-process cache. No database, no Redis.
        Light = 0,
        // One database round trip, or one Redis round trip. The normal case.
        Normal = 1,
        // Long and memory hungry: media upload, AI calls, exports, batches.
        Heavy = 2,
        // Maintenance work that must not run at the same time as anything
        // else: schema jobs, bulk repairs.
        Bulk = 3,
        kClassCount = 4
    };

    struct Limits
    {
        int light{2048};
        int normal{128};
        int heavy{12};
        int bulk{2};
    };

    struct Stats
    {
        unsigned long long admitted{0};
        unsigned long long rejected{0};
        int inFlight[static_cast<std::size_t>(Class::kClassCount)]{};
    };

    static Governor& instance()
    {
        static Governor governor;
        return governor;
    }

    // Tries to reserve a slot for the given class. Returns false when the
    // budget for that class is exhausted, in which case the caller must
    // answer with 503 instead of doing the work.
    bool admit(Class c)
    {
        const auto idx = static_cast<std::size_t>(c);
        if (idx >= static_cast<std::size_t>(Class::kClassCount))
            return false;
        int current = inFlight_[idx].load(std::memory_order_relaxed);
        const int limit = limitFor(c);
        while (current < limit) {
            if (inFlight_[idx].compare_exchange_weak(current,
                                                      current + 1,
                                                      std::memory_order_acq_rel,
                                                      std::memory_order_relaxed)) {
                admitted_.fetch_add(1, std::memory_order_relaxed);
                return true;
            }
        }
        rejected_.fetch_add(1, std::memory_order_relaxed);
        return false;
    }

    void release(Class c)
    {
        const auto idx = static_cast<std::size_t>(c);
        if (idx >= static_cast<std::size_t>(Class::kClassCount))
            return;
        int current = inFlight_[idx].load(std::memory_order_relaxed);
        while (current > 0) {
            if (inFlight_[idx].compare_exchange_weak(current,
                                                      current - 1,
                                                      std::memory_order_acq_rel,
                                                      std::memory_order_relaxed)) {
                return;
            }
        }
        if (current < 0) {
            inFlight_[idx].store(0, std::memory_order_relaxed);
        }
    }

    // RAII helper: reserves a slot on construction and gives it back on
    // destruction, so an early return or an exception cannot leak capacity.
    class Ticket
    {
      public:
        explicit Ticket(Class c) : class_(c), held_(Governor::instance().admit(c))
        {
        }
        ~Ticket()
        {
            if (held_)
                Governor::instance().release(class_);
        }
        Ticket(const Ticket&) = delete;
        Ticket& operator=(const Ticket&) = delete;
        Ticket(Ticket&& other) noexcept : class_(other.class_), held_(other.held_)
        {
            other.held_ = false;
        }
        Ticket& operator=(Ticket&& other) noexcept
        {
            if (this != &other) {
                if (held_)
                    Governor::instance().release(class_);
                class_ = other.class_;
                held_ = other.held_;
                other.held_ = false;
            }
            return *this;
        }
        bool admitted() const
        {
            return held_;
        }

      private:
        Class class_;
        bool held_;
    };

    // Configures limits dynamically from environment variables
    void configureFromEnv()
    {
        Limits l = limits_;
        if (const char* e = std::getenv("GOVERNOR_LIGHT_LIMIT")) {
            try { int v = std::stoi(e); if (v > 0) l.light = v; } catch (...) {}
        }
        if (const char* e = std::getenv("GOVERNOR_NORMAL_LIMIT")) {
            try { int v = std::stoi(e); if (v > 0) l.normal = v; } catch (...) {}
        }
        if (const char* e = std::getenv("GOVERNOR_HEAVY_LIMIT")) {
            try { int v = std::stoi(e); if (v > 0) l.heavy = v; } catch (...) {}
        }
        if (const char* e = std::getenv("GOVERNOR_BULK_LIMIT")) {
            try { int v = std::stoi(e); if (v > 0) l.bulk = v; } catch (...) {}
        }
        limits_ = l;
    }

    // Overrides the defaults. Called once at startup from the environment.
    void configure(const Limits& limits)
    {
        limits_ = limits;
    }

    Limits limits() const
    {
        return limits_;
    }

    Stats stats() const
    {
        Stats s;
        s.admitted = admitted_.load(std::memory_order_relaxed);
        s.rejected = rejected_.load(std::memory_order_relaxed);
        for (std::size_t i = 0; i < static_cast<std::size_t>(Class::kClassCount); ++i)
            s.inFlight[i] = inFlight_[i].load(std::memory_order_relaxed);
        return s;
    }

  private:
    Governor() = default;

    int limitFor(Class c) const
    {
        switch (c)
        {
            case Class::Light:
                return limits_.light;
            case Class::Normal:
                return limits_.normal;
            case Class::Heavy:
                return limits_.heavy;
            case Class::Bulk:
                return limits_.bulk;
            default:
                return limits_.normal;
        }
    }

    Limits limits_{};
    std::array<std::atomic<int>, static_cast<std::size_t>(Class::kClassCount)> inFlight_{};
    std::atomic<unsigned long long> admitted_{0};
    std::atomic<unsigned long long> rejected_{0};
};
}  // namespace utils
