#pragma once
#include "WorkerPools.h"
#include "Governor.h"
#include <drogon/drogon.h>
#include <atomic>
#include <chrono>
#include <functional>
#include <memory>
#include <optional>
#include <utility>
#include "../utils/JsonWrite.h"
#include "JsonIn.h"
namespace utils {
// Request counters, exposed through /metrics.
//
// "The backend is slow" is not actionable on its own. These numbers answer
// the two questions that actually matter: how much traffic the process is
// serving, and how much of it is being served without touching a worker
// thread, a Redis round trip or the database.
struct RequestStats {
    std::atomic<unsigned long long> total{0};
    std::atomic<unsigned long long> fastPath{0};
    std::atomic<unsigned long long> offloaded{0};
    std::atomic<unsigned long long> rejected{0};
    std::atomic<unsigned long long> totalMicros{0};
    std::atomic<unsigned long long> maxMicros{0};
    static RequestStats& instance() {
        static RequestStats stats;
        return stats;
    }
    static void recordFast(unsigned long long micros) {
        auto& s = instance();
        s.total.fetch_add(1, std::memory_order_relaxed);
        s.fastPath.fetch_add(1, std::memory_order_relaxed);
        s.totalMicros.fetch_add(micros, std::memory_order_relaxed);
        bumpMax(s.maxMicros, micros);
    }
    static void recordOffloaded(unsigned long long micros) {
        auto& s = instance();
        s.total.fetch_add(1, std::memory_order_relaxed);
        s.offloaded.fetch_add(1, std::memory_order_relaxed);
        s.totalMicros.fetch_add(micros, std::memory_order_relaxed);
        bumpMax(s.maxMicros, micros);
    }
    static void recordRejected() {
        auto& s = instance();
        s.total.fetch_add(1, std::memory_order_relaxed);
        s.rejected.fetch_add(1, std::memory_order_relaxed);
    }
  private:
    static void bumpMax(std::atomic<unsigned long long>& slot, unsigned long long v) {
        auto prev = slot.load(std::memory_order_relaxed);
        while (v > prev &&
               !slot.compare_exchange_weak(prev, v, std::memory_order_relaxed, std::memory_order_relaxed)) {
        }
    }
};
inline unsigned long long nowMicros() {
    return static_cast<unsigned long long>(
        std::chrono::duration_cast<std::chrono::microseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count());
}
inline trantor::EventLoop* reactorLoop() {
    trantor::EventLoop* loop = nullptr;
    try {
        loop = drogon::app().getLoop();
    } catch (...) {
        loop = nullptr;
    }
    if (!loop) {
        try {
            loop = drogon::app().getIOLoop(0);
        } catch (...) {
            loop = nullptr;
        }
    }
    return loop;
}
inline void queueToLoopSafe(std::shared_ptr<std::function<void(const drogon::HttpResponsePtr&)>> responseCb,
                             drogon::HttpResponsePtr response) {
    if (!response) {
        response = ::utils::jsonError("internal_error");
        response->setStatusCode(drogon::k500InternalServerError);
    }
    // Offloaded workers call this from pool threads: hop back onto the
    // reactor loop before invoking the Drogon callback instead of running
    // it on the worker thread.
    if (auto* loop = reactorLoop()) {
        loop->queueInLoop([responseCb, response]() {
            try {
                if (responseCb && *responseCb) {
                    (*responseCb)(response);
                }
            } catch (const std::exception& e) {
                LOG_ERROR << "offload response callback failed: " << e.what();
            } catch (...) {
                LOG_ERROR << "offload response callback failed: unknown exception";
            }
        });
        return;
    }
    // No loop available (pre-start/shutdown): fall back to a direct invoke
    // so the request is never dropped silently.
    try {
        if (responseCb && *responseCb) {
            (*responseCb)(response);
        }
    } catch (const std::exception& e) {
        LOG_ERROR << "offload response callback failed: " << e.what();
    } catch (...) {
        LOG_ERROR << "offload response callback failed: unknown exception";
    }
}
class OnceResponder {
public:
    void send(const std::shared_ptr<std::function<void(const drogon::HttpResponsePtr&)>>& cb,
              const drogon::HttpResponsePtr& response) {
        if (!cb) return;
        if (fired_.exchange(true, std::memory_order_acq_rel)) return;
        queueToLoopSafe(cb, response);
    }
private:
    std::atomic<bool> fired_{false};
};
inline drogon::HttpResponsePtr makeError(const char* code, drogon::HttpStatusCode status) {
    auto response = ::utils::jsonError(code);
    response->setStatusCode(status);
    return response;
}
// H-7 class-aware Retry-After with jitter: heavier classes back off longer;
// jitter (splitmix over an atomic counter + time, no syscall RNG) spreads
// thundering-herd retries. Replaces the flat "2" everywhere offload rejects.
inline std::string retryAfterFor(Governor::Class cls) {
    static std::atomic<unsigned long long> seq{0};
    long long base = 2;
    switch (cls) {
        case Governor::Class::Light: base = 1; break;
        case Governor::Class::Normal: base = 2; break;
        case Governor::Class::Heavy: base = 5; break;
        case Governor::Class::Bulk: base = 10; break;
        default: base = 2; break;
    }
    unsigned long long x = seq.fetch_add(0x9e3779b97f4a7c15ULL, std::memory_order_relaxed);
    x ^= static_cast<unsigned long long>(
        std::chrono::steady_clock::now().time_since_epoch().count());
    x ^= x >> 30; x *= 0xbf58476d1ce4e5b9ULL; x ^= x >> 27; x *= 0x94d049bb133111ebULL; x ^= x >> 31;
    const long long jitter = static_cast<long long>(x % static_cast<unsigned long long>(base / 4 + 1));
    return std::to_string(base + jitter);
}

template <typename Worker, typename Fn>
inline void offloadResponse(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb,
                            Governor::Class cls = Governor::Class::Normal) {
    Governor::Ticket ticket(cls);
    offloadResponse(worker, std::forward<Fn>(operation), std::move(cb), std::move(ticket));
}
// Pre-admission overload: the caller acquires the ticket at handler entry
// (before any parse/verify work on the I/O thread) and hands it over here;
// the slot is held across queue + execution exactly as with `cls`.
template <typename Worker, typename Fn>
inline void offloadResponse(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb,
                            Governor::Ticket&& admission) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto once = std::make_shared<OnceResponder>();
    // Admission happens before the task is queued. A queued task holds its
    // request, its captured state and - for an upload - up to a megabyte of
    // body buffer in memory, so refusing now is what keeps the resident set
    // flat when the load is above what this machine can serve.
    auto ticket = std::make_shared<Governor::Ticket>(std::move(admission));
    if (!ticket->admitted()) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", retryAfterFor(ticket->cls()));
        once->send(responseCb, response);
        RequestStats::recordRejected();
        return;
    }
    const auto startedAt = nowMicros();
    bool accepted = false;
    try {
        accepted = worker.enqueue(
        [op = std::forward<Fn>(operation), responseCb, once, startedAt, ticket]() mutable {
            drogon::HttpResponsePtr response;
            try {
                response = op();
            } catch (const ::utils::JsonInTypeError& e) {
                // M-4: type-mismatched payloads are client errors (400), not
                // server faults — mirrors offloadCallback below.
                LOG_WARN << "offload invalid payload: " << e.what();
                response = makeError("invalid_payload", drogon::k400BadRequest);
            } catch (const std::exception& e) {
                LOG_ERROR << "offload task failed: " << e.what();
                response = makeError("internal_error", drogon::k500InternalServerError);
            } catch (...) {
                LOG_ERROR << "offload task failed: unknown exception";
                response = makeError("internal_error", drogon::k500InternalServerError);
            }
            once->send(responseCb, response);
            RequestStats::recordOffloaded(nowMicros() - startedAt);
        });
    } catch (const std::exception& e) {
        LOG_ERROR << "offload enqueue failed: " << e.what();
    } catch (...) {
        LOG_ERROR << "offload enqueue failed: unknown exception";
    }
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", retryAfterFor(ticket->cls()));
        once->send(responseCb, response);
        RequestStats::recordRejected();
    }
}
// Serves a response produced by `fastFn` without ever occupying a worker-pool
// thread, and falls back to `slowFn` when the fast path cannot answer.
//
// Why this exists: every read endpoint used to be routed through a worker pool
// *before* the cache was consulted. A request that is answered entirely from
// the in-process L1 map therefore still had to acquire one of the (very few)
// pool threads, which capped the whole read path at READ_THREADS concurrent
// requests regardless of how cheap the work actually was. The L1 lookup is a
// hash lookup behind a sharded mutex, so it is safe and cheap to perform
// directly on the Drogon I/O thread.
//
// `fastFn` must return std::nullopt when it cannot answer. It must not perform
// any blocking I/O (no Redis round-trip, no database call).
template <typename FastFn, typename SlowFn>
inline void serveFastOrOffload(FastFn&& fastFn,
                               SlowFn&& slowFn,
                               std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const auto startedAt = nowMicros();
    std::optional<drogon::HttpResponsePtr> fast;
    try {
        fast = fastFn();
    } catch (const std::exception& e) {
        LOG_WARN << "fast path failed, falling back to slow path: " << e.what();
        fast.reset();
    } catch (...) {
        LOG_WARN << "fast path failed, falling back to slow path: unknown exception";
        fast.reset();
    }
    if (fast.has_value() && fast.value()) {
        cb(*fast);
        RequestStats::recordFast(nowMicros() - startedAt);
        return;
    }
    // The slow path is counted by the offload helper it ends up in.
    slowFn(std::move(cb));
}
template <typename Worker, typename Fn>
inline void offloadCallback(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb,
                            Governor::Class cls = Governor::Class::Normal) {
    Governor::Ticket ticket(cls);
    offloadCallback(worker, std::forward<Fn>(operation), std::move(cb), std::move(ticket));
}
// Pre-admission overload (see offloadResponse): ticket acquired by the
// caller at handler entry, held across queue + execution.
template <typename Worker, typename Fn>
inline void offloadCallback(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb,
                            Governor::Ticket&& admission) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto once = std::make_shared<OnceResponder>();
    auto ticket = std::make_shared<Governor::Ticket>(std::move(admission));
    if (!ticket->admitted()) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", retryAfterFor(ticket->cls()));
        once->send(responseCb, response);
        RequestStats::recordRejected();
        return;
    }
    const auto startedAt = nowMicros();
    bool accepted = false;
    try {
        accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb, once, startedAt, ticket]() mutable {
        auto recorded = std::make_shared<std::atomic<bool>>(false);
        auto safeCb = [responseCb, once, startedAt, recorded](const drogon::HttpResponsePtr& response) {
            once->send(responseCb, response);
            // Duration recorded at callback completion, not op() return,
            // so async operations are measured end-to-end (exactly once).
            if (!recorded->exchange(true, std::memory_order_acq_rel))
                RequestStats::recordOffloaded(nowMicros() - startedAt);
        };
        try {
            op(safeCb);
        } catch (const ::utils::JsonInTypeError& e) {
            LOG_WARN << "offload invalid payload: " << e.what();
            once->send(responseCb, makeError("invalid_payload", drogon::k400BadRequest));
        } catch (const std::exception& e) {
            LOG_ERROR << "offload task failed: " << e.what();
            once->send(responseCb, makeError("internal_error", drogon::k500InternalServerError));
        } catch (...) {
            LOG_ERROR << "offload task failed: unknown exception";
            once->send(responseCb, makeError("internal_error", drogon::k500InternalServerError));
        }
    });
    } catch (const std::exception& e) {
        LOG_ERROR << "offload enqueue failed: " << e.what();
    } catch (...) {
        LOG_ERROR << "offload enqueue failed: unknown exception";
    }
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", retryAfterFor(ticket->cls()));
        once->send(responseCb, response);
        RequestStats::recordRejected();
    }
}
}
