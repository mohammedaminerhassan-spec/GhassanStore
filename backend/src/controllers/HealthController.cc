#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <chrono>
#include <mutex>
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
struct ReadinessProbe {
    Json::Value body;
    bool ready = false;
    std::chrono::steady_clock::time_point at{};
};
std::mutex g_probeMtx;
ReadinessProbe g_probe;
static const auto g_startTime = std::chrono::steady_clock::now();
constexpr auto kProbeTtl = std::chrono::seconds(2);
Json::Value runProbe() {
    Json::Value out;
    out["status"] = "ready";
    out["db"] = "down";
    out["redis"] = false;
    const auto now = std::chrono::steady_clock::now();
    out["uptime_sec"] = static_cast<Json::Int64>(
        std::chrono::duration_cast<std::chrono::seconds>(now - g_startTime).count());
    out["version"] = "1.0.0";
    try {
        out["redis"] = ::utils::RedisCache::instance().probe();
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
    const bool dbUp = out["db"].asString() == "up";
    const bool redisUp = out["redis"].asBool();
    out["redis_required"] = false;
    if (!dbUp) out["status"] = "not_ready";
    else if (!redisUp) out["status"] = "degraded";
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
            g_probe.at = now - kProbeTtl + std::chrono::milliseconds(1);
        }
    }
    if (!out.isObject() || out.empty()) {
        out = runProbe();
        {
            std::lock_guard<std::mutex> lk(g_probeMtx);
            g_probe.body = out;
            g_probe.ready = out["status"].asString() == "ready";
            g_probe.at = std::chrono::steady_clock::now();
        }
    }
    auto r = ::utils::jsonResponse(out);
    if (out["status"].asString() == "not_ready") r->setStatusCode(drogon::k503ServiceUnavailable);
    return r;
}
}
void HealthController::live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value out;
    out["status"] = "ok";
    cb(::utils::jsonResponse(out));
}
void HealthController::ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::offloadResponse(::utils::WorkerPools::healthPool(), []() {
        return probeResponse();
    }, std::move(cb));
}
void HealthController::health(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ready(req, std::move(cb));
}
