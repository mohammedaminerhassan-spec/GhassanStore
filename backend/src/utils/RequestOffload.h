#pragma once
#include "WorkerPools.h"
#include <drogon/drogon.h>
#include <functional>
#include <memory>
#include <utility>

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
    // P0 FIX (Oracle stability): never trust a captured raw EventLoop* across
    // threads — Drogon may restart/quit between enqueue and execution (UAF).
    // Resolve lazily + check isRunning before queueInLoop.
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
        queueToLoopSafe(responseCb, response);
    });
    if (!accepted) {

        Json::Value err; err["error"] = "overloaded";
        auto response = drogon::HttpResponse::newHttpJsonResponse(err);
        response->setStatusCode(drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        queueToLoopSafe(responseCb, response);
    }
}

template <typename Worker, typename Fn>
inline void offloadCallback(Worker& worker,
                            Fn&& operation,
                            std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));

    const bool accepted = worker.enqueue([
        op = std::forward<Fn>(operation), responseCb]() mutable {
        auto safeCb = [responseCb](const drogon::HttpResponsePtr& response) {
            queueToLoopSafe(responseCb, response);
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
        queueToLoopSafe(responseCb, response);
    }
}

template <typename T, typename Worker, typename Fn>
inline void offloadShared(std::weak_ptr<T> weakOwner,
                          Worker& worker,
                          Fn&& operation,
                          std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    auto responseCb = std::make_shared<std::function<void(const drogon::HttpResponsePtr&)>>(std::move(cb));
    const bool accepted = worker.enqueue([weakOwner, op = std::forward<Fn>(operation), responseCb]() mutable {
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
        queueToLoopSafe(responseCb, response);
    });
    if (!accepted) {
        Json::Value err; err["error"] = "overloaded";
        auto response = drogon::HttpResponse::newHttpJsonResponse(err);
        response->setStatusCode(drogon::k503ServiceUnavailable);
        response->addHeader("Retry-After", "2");
        queueToLoopSafe(responseCb, response);
    }
}

}
