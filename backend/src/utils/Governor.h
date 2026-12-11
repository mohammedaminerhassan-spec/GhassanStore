#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <string>
#include "Config.h"  // strictEnvInt: the single strict env parser (H-8/H-10)

namespace utils
{
// Admission control for the whole process.
//
// The problem this solves
// ----------------------
// Drogon gives every request to a thread, and this backend runs inside a
// CPU-limited container (BACKEND_CPUS in docker-compose.yml; production
// Postgres is remote Neon, so local CPU serves only this process). When a
// burst of expensive work lands (a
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

    // Built-in defaults must match the GOVERNOR_*_LIMIT defaults in
    // docker-compose.yml so env-less runs and compose runs cannot diverge.
    //
    // Light = 192 retained-slot math (M-1): DB-backed Light endpoints (feeds
    // on the read pool) can retain at most queue+threads slots
    // (READ_QUEUE_CAPACITY 128 queued + 8 running = 136 in WorkerPools
    // defaults). The old 1024 admitted ~890 requests past retention that
    // were then queue-rejected 503 anyway — class assignment theatre.
    // 192 = 136 retained + margin for the genuinely cheap in-memory
    // cache-hit path, which should not be throttled to exactly 136.
    // Beyond 192, DB-backed Light requests shed at the Governor (with
    // class-aware Retry-After, RequestOffload H-7) instead of piling into
    // worker queues. Env override (GOVERNOR_LIGHT_LIMIT) still wins;
    // compose parity requires docker-compose.yml :-1024 -> :-192.
    struct Limits
    {
        int light{192};
        int normal{64};
        int heavy{12};
        int bulk{1};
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
        // current == 0: nothing held to release. Never store(0) here: that
        // could clobber a concurrent admit() increment racing this loop.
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
        // Admission class, for class-aware Retry-After on rejection (H-7).
        Class cls() const
        {
            return class_;
        }

      private:
        Class class_;
        bool held_;
    };

    // Configures limits from environment variables. Startup-only (called
    // once from main before workers start); limits_ is read lock-free by
    // admit(), so it must never be reconfigured at runtime.
    void configureFromEnv()
    {
        // Startup-only invariant: limits_ is read lock-free by admit(), so
        // this (the only writer) must run once before workers start and
        // never again (see declaration comment above).
        Limits l = limits_;
        l.light = static_cast<int>(strictEnvInt("GOVERNOR_LIGHT_LIMIT", l.light, 1, 100000));
        l.normal = static_cast<int>(strictEnvInt("GOVERNOR_NORMAL_LIMIT", l.normal, 1, 10000));
        l.heavy = static_cast<int>(strictEnvInt("GOVERNOR_HEAVY_LIMIT", l.heavy, 1, 1000));
        l.bulk = static_cast<int>(strictEnvInt("GOVERNOR_BULK_LIMIT", l.bulk, 1, 100));
        limits_ = l;
        LOG_INFO << "[Governor] effective limits light=" << l.light << " normal=" << l.normal
                 << " heavy=" << l.heavy << " bulk=" << l.bulk;
    }
    // limits() accessor deleted (H-8 dead symbol, zero callers): effective
    // values are logged by configureFromEnv() above.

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
