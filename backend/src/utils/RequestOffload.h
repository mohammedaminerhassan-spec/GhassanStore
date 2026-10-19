#pragma once
#include "WorkerPools.h"
#include <drogon/drogon.h>
#include <atomic>
#include <functional>
#include <memory>
#include <optional>
#include <utility>
#include "../utils/JsonWrite.h"
namespace utils {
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
    try {
        if (drogon::app().isRunning()) {
            try {
                auto* loop = drogon::app().getLoop();
                if (loop) {
                    loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
                    return;
                }
            } catch (...) {}
        }
    } catch (...) {}
    (*responseCb)(response);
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
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    const bool accepted = worker.enqueue([op = std::forward<Fn>(operation), responseCb]() mutable {
        auto once = std::make_shared<OnceResponder>();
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
    });
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        auto once = std::make_shared<OnceResponder>();
        once->send(responseCb, response);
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
    std::optional<drogon::HttpResponsePtr> fast;
    try {
        fast = fastFn();
    } catch (...) {
        fast.reset();
    }
    if (fast.has_value() && fast.value()) {
        cb(*fast);
        return;
    }
    slowFn(std::move(cb));
}
template <typename Worker, typename Fn>
inline void offloadCallback(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto once = std::make_shared<OnceResponder>();
    const bool accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb, once]() mutable {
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
    });
    if (!accepted) {
        auto response = makeError("overloaded", drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        once->send(responseCb, response);
    }
}
}
