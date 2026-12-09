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
        Json::Value err;
        err["error"] = "internal_error";
        response = ::utils::jsonResponse(err);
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
            } catch (...) {}
        });
        return;
    }
    // No loop available (pre-start/shutdown): fall back to a direct invoke
    // so the request is never dropped silently.
    try {
        if (responseCb && *responseCb) {
            (*responseCb)(response);
        }
    } catch (...) {}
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
    Json::Value err;
    err["error"] = code;
    auto response = ::utils::jsonResponse(err);
    response->setStatusCode(status);
    return response;
}
template <typename Worker, typename Fn>
inline void offloadResponse(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb,
                            Governor::Class cls = Governor::Class::Normal) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto once = std::make_shared<OnceResponder>();
    // Admission happens before the task is queued. A queued task holds its
    // request, its captured state and - for an upload - up to a megabyte of
    // body buffer in memory, so refusing now is what keeps the resident set
    // flat when the load is above what this machine can serve.
    auto ticket = std::make_shared<Governor::Ticket>(cls);
    if (!ticket->admitted()) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        once->send(responseCb, response);
        RequestStats::recordRejected();
        return;
    }
    const auto startedAt = nowMicros();
    const bool accepted = worker.enqueue(
        [op = std::forward<Fn>(operation), responseCb, once, startedAt, ticket]() mutable {
            drogon::HttpResponsePtr response;
            try {
                response = op();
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
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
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
    } catch (...) {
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
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto once = std::make_shared<OnceResponder>();
    auto ticket = std::make_shared<Governor::Ticket>(cls);
    if (!ticket->admitted()) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        once->send(responseCb, response);
        RequestStats::recordRejected();
        return;
    }
    const auto startedAt = nowMicros();
    const bool accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb, once, startedAt, ticket]() mutable {
        auto safeCb = [responseCb, once](const drogon::HttpResponsePtr& response) {
            once->send(responseCb, response);
        };
        try {
            op(safeCb);
        } catch (const Json::LogicError& e) {
            LOG_WARN << "offload invalid payload: " << e.what();
            once->send(responseCb, makeError("invalid_payload", drogon::k400BadRequest));
        } catch (const std::exception& e) {
            LOG_ERROR << "offload task failed: " << e.what();
            once->send(responseCb, makeError("internal_error", drogon::k500InternalServerError));
        } catch (...) {
            LOG_ERROR << "offload task failed: unknown exception";
            once->send(responseCb, makeError("internal_error", drogon::k500InternalServerError));
        }
        RequestStats::recordOffloaded(nowMicros() - startedAt);
    });
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        once->send(responseCb, response);
        RequestStats::recordRejected();
    }
}
}
