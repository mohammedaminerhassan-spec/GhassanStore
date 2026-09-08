#pragma once
#include "WorkerPools.h"
#include <drogon/drogon.h>
#include <functional>
#include <memory>
#include <utility>

namespace utils {

// P1 FIX: resolve the reply EventLoop on the REACTOR thread (here, before
// enqueue). All offload* callers are controller handlers running ON a reactor
// thread, so getLoop() returns the connection's own loop — the balanced choice.
// The old order (getIOLoop(0) first) piled every reply onto loop0. getIOLoop(0)
// stays as fallback for non-reactor callers. Never call this from a worker:
// getLoop() there returns the calling thread's loop (nullptr off-loop).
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

/**
 * Run a blocking/CPU-heavy operation outside Drogon's latency-sensitive reactor.
 * The operation returns a response, and the final callback is always bounced back
 * onto the Drogon event loop. Saturation is explicit instead of silently dropping work.
 */
template <typename Worker, typename Fn>
inline void offloadResponse(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    // Captured on the reactor thread — must NOT be resolved inside the worker.
    auto* loop = reactorLoop();
    const bool accepted = worker.enqueue([op = std::forward<Fn>(operation), responseCb, loop]() mutable {
        drogon::HttpResponsePtr response;
        try {
            response = op();
        } catch (const std::exception& e) {
            Json::Value err;
            err["error"] = "internal_error";
            response = drogon::HttpResponse::newHttpJsonResponse(err);
            response->setStatusCode(drogon::k500InternalServerError);
        } catch (...) {
            Json::Value err;
            err["error"] = "internal_error";
            response = drogon::HttpResponse::newHttpJsonResponse(err);
            response->setStatusCode(drogon::k500InternalServerError);
        }
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    });
    if (!accepted) {
        // Root-cause fix: an empty 503 body broke JSON clients (converter
        // throws before they can read the status). Always answer JSON.
        Json::Value err; err["error"] = "overloaded";
        auto response = drogon::HttpResponse::newHttpJsonResponse(err);
        response->setStatusCode(drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    }
}

/**
 * Adapter used when migrating legacy callback-style handlers. The legacy handler
 * may continue to call its callback from a worker; this adapter safely re-enters
 * Drogon's reactor before the callback reaches the framework.
 */
template <typename Worker, typename Fn>
inline void offloadCallback(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    // Captured on the reactor thread — must NOT be resolved inside the worker.
    auto* loop = reactorLoop();
    const bool accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb, loop]() mutable {
        auto safeCb = [responseCb, loop](const drogon::HttpResponsePtr& response) {
            if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
            else (*responseCb)(response);
        };
        try {
            op(std::move(safeCb));
        } catch (const std::exception& e) {
            Json::Value err;
            err["error"] = "internal_error";
            auto response = drogon::HttpResponse::newHttpJsonResponse(err);
            response->setStatusCode(drogon::k500InternalServerError);
            safeCb(response);
        } catch (...) {
            Json::Value err;
            err["error"] = "internal_error";
            auto response = drogon::HttpResponse::newHttpJsonResponse(err);
            response->setStatusCode(drogon::k500InternalServerError);
            safeCb(response);
        }
    });

    if (!accepted) {
        Json::Value err; err["error"] = "overloaded";
        auto response = drogon::HttpResponse::newHttpJsonResponse(err);
        response->setStatusCode(drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    }
}

/**
 * P1 FIX: owner-safe offload for non-singleton owners (shared_from_this/weak_ptr).
 * HttpControllers are process-lifetime singletons (DrClassMap holds them until
 * process exit, after WorkerPools::stopAll), so their existing [this, req]
 * captures cannot dangle in practice. Any future handler owned by a SHORT-LIVED
 * object must NOT capture raw `this` — pass weak_from_this() here instead: the
 * operation receives a locked shared_ptr and is skipped with 503 if expired.
 * The reply loop is captured on the reactor thread like the overloads above.
 */
template <typename T, typename Worker, typename Fn>
inline void offloadShared(std::weak_ptr<T> weakOwner,
                          Worker& worker,
                          Fn&& operation,
                          std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    auto* loop = reactorLoop();
    const bool accepted = worker.enqueue([weakOwner, op = std::forward<Fn>(operation), responseCb, loop]() mutable {
        drogon::HttpResponsePtr response;
        if (auto owner = weakOwner.lock()) {
            try {
                response = op(std::move(owner));
            } catch (const std::exception& e) {
                Json::Value err;
                err["error"] = "internal_error";
                response = drogon::HttpResponse::newHttpJsonResponse(err);
                response->setStatusCode(drogon::k500InternalServerError);
            } catch (...) {
                Json::Value err;
                err["error"] = "internal_error";
                response = drogon::HttpResponse::newHttpJsonResponse(err);
                response->setStatusCode(drogon::k500InternalServerError);
            }
        } else {
            Json::Value err; err["error"] = "shutting_down";
            response = drogon::HttpResponse::newHttpJsonResponse(err);
            response->setStatusCode(drogon::k503ServiceUnavailable);
        }
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    });
    if (!accepted) {
        Json::Value err; err["error"] = "overloaded";
        auto response = drogon::HttpResponse::newHttpJsonResponse(err);
        response->setStatusCode(drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    }
}

} // namespace utils
