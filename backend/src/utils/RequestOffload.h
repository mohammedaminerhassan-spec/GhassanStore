#pragma once
#include "WorkerPools.h"
#include <drogon/drogon.h>
#include <functional>
#include <memory>
#include <utility>

namespace utils {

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
    const bool accepted = worker.enqueue([op = std::forward<Fn>(operation), responseCb]() mutable {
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
        auto* loop = drogon::app().getLoop();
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
        auto* loop = drogon::app().getLoop();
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
    const bool accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb]() mutable {
        auto safeCb = [responseCb](const drogon::HttpResponsePtr& response) {
            auto* loop = drogon::app().getLoop();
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
        auto* loop = drogon::app().getLoop();
        if (loop) loop->queueInLoop([responseCb, response]() { (*responseCb)(response); });
        else (*responseCb)(response);
    }
}

} // namespace utils
