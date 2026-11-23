#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <chrono>
#include <mutex>
#include <condition_variable>
#include <utility>
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
struct ReadinessProbe {
    Json::Value body;
    bool ready = false;
    std::chrono::steady_clock::time_point at{};
    // True while one caller is running the real probe. Other callers wait for
    // it instead of being handed the previous (expired) body.
    bool refreshing = false;
};
std::mutex g_probeMtx;
std::condition_variable g_probeCv;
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
    // The timestamp is now published only together with the body it describes.
    // Previously an expired probe faked a fresh timestamp under the mutex, so a
    // concurrent caller could copy the stale body during the ~1 ms window
    // before the real probe finished. Only one caller refreshes at a time; the
    // others wait for the published result and re-check its freshness.
    for (;;) {
        bool refresh = false;
        {
            std::unique_lock<std::mutex> lk(g_probeMtx);
            const bool computed = g_probe.at.time_since_epoch().count() != 0;
            const bool fresh = computed &&
                               (std::chrono::steady_clock::now() - g_probe.at < kProbeTtl);
            if (fresh) {
                out = g_probe.body;
                break;
            }
            if (g_probe.refreshing) {
                g_probeCv.wait(lk, [] { return !g_probe.refreshing; });
                continue;  // re-evaluate freshness after the in-flight probe
            }
            g_probe.refreshing = true;
            refresh = true;
        }
        if (refresh) {
            Json::Value probed;
            try {
                probed = runProbe();
            } catch (...) {
                // Never leave waiters blocked and never publish a half probe.
                probed = Json::Value(Json::objectValue);
                probed["status"] = "not_ready";
                probed["db"] = "down";
                probed["redis"] = false;
            }
            {
                std::lock_guard<std::mutex> lk(g_probeMtx);
                g_probe.body = probed;
                g_probe.ready = probed["status"].asString() == "ready";
                g_probe.at = std::chrono::steady_clock::now();
                g_probe.refreshing = false;
            }
            g_probeCv.notify_all();
            out = std::move(probed);
            break;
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
