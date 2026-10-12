#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <chrono>
#include <mutex>
using namespace drogon;

namespace {

struct ReadinessProbe {
    Json::Value body;
    bool ready = false;
    std::chrono::steady_clock::time_point at{};
};

std::mutex g_probeMtx;
ReadinessProbe g_probe;
constexpr auto kProbeTtl = std::chrono::seconds(2);

Json::Value runProbe() {
    Json::Value out;
    out["status"] = "ready";
    out["db"] = "down";
    out["redis"] = false;

    try {
        out["redis"] = ::utils::RedisCache::instance().isAvailable() ||
                       ::utils::RedisCache::instance().probe();
    } catch (...) {}

    auto db = g_db;
    if (!db) {
        try { db = drogon::app().getDbClient(); } catch (...) { db = nullptr; }
    }
    if (db) {
        try {
            auto ping = db->execSqlSync("SELECT 1");
            out["db"] = ping.empty() ? "down" : "up";
        } catch (...) {
            out["db"] = "down";
        }
    }

    if (out["db"].asString() != "up") out["status"] = "not_ready";
    return out;
}

drogon::HttpResponsePtr probeResponse() {
    Json::Value out;
    {
        std::lock_guard<std::mutex> lk(g_probeMtx);
        const auto now = std::chrono::steady_clock::now();
        const bool computed = g_probe.at.time_since_epoch().count() != 0;
        const bool fresh = computed && (now - g_probe.at < kProbeTtl);
        if (fresh) {
            out = g_probe.body;
        } else {
            out = runProbe();
            g_probe.body = out;
            g_probe.ready = out["status"].asString() == "ready";
            g_probe.at = now;
        }
    }
    auto r = drogon::HttpResponse::newHttpJsonResponse(out);
    if (out["status"].asString() != "ready") r->setStatusCode(drogon::k503ServiceUnavailable);
    return r;
}

}

void HealthController::live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value out;
    out["status"] = "ok";
    cb(drogon::HttpResponse::newHttpJsonResponse(out));
}

void HealthController::ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), []() {
        return probeResponse();
    }, std::move(cb));
}

void HealthController::health(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ready(req, std::move(cb));
}
