#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/WorkerPools.h"
#include "../utils/AsyncWorker.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
using namespace drogon;

void HealthController::live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    // Liveness is deliberately dependency-free. A temporary DB/Redis outage
    // must not make the process look dead to Docker or a tunnel supervisor.
    Json::Value out; out["status"] = "ok"; out["service"] = "ghassanstore-backend";
    cb(drogon::HttpResponse::newHttpJsonResponse(out));
}

void HealthController::ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    // Readiness: fast local state plus a lightweight DB ping. A node with a
    // dead DB pool must not receive traffic.
    // P0 FIX: previously execSqlSync ran directly on the reactor thread — a Neon
    // cold-start (5s) froze the ENTIRE event loop. Now offloaded to criticalPool.
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), []() {
        Json::Value out;
        out["status"] = "ready";
        out["workers"] = static_cast<Json::Int64>(::utils::WorkerPools::cpuPool().queueSize() +
                                                     ::utils::WorkerPools::criticalPool().queueSize() +
                                                     ::utils::WorkerPools::notificationPool().queueSize() +
                                                     ::utils::WorkerPools::mediaPool().queueSize() +
                                                     ::utils::WorkerPools::webhookPool().queueSize() +
                                                     ::utils::WorkerPools::aiPool().queueSize() +
                                                     ::utils::WorkerPools::analyticsPool().queueSize());
        // P1 FIX: Redis probe is fail-fast, never blocking. isAvailable() is a
        // lock-free atomic read; probe() attempts at most one reconnect per 10s
        // (throttled inside RedisCache, 1s socket timeout), so a dead Redis
        // degrades to L1 cache instead of stalling this readiness worker.
        // Redis down does NOT fail readiness (cache is L1+L2); DB down does.
        bool redisUp = ::utils::RedisCache::instance().isAvailable();
        if (!redisUp) redisUp = ::utils::RedisCache::instance().probe();
        out["redis"] = redisUp;
        if (!g_db) {
            out["status"] = "not_ready";
            auto r = drogon::HttpResponse::newHttpJsonResponse(out); r->setStatusCode(drogon::k503ServiceUnavailable); return r;
        }
        try {
            // P1 FIX: DB pool stat — execSqlSync borrows one pooled connection
            // (pool size = DB_CONNS env, default 16) and runs SELECT 1, so this
            // exercises the real pool instead of just null-checking g_db.
            auto ping = g_db->execSqlSync("SELECT 1");
            if (ping.empty()) throw std::runtime_error("empty ping");
            out["db"] = "up";
        } catch (...) {
            out["status"] = "not_ready";
            out["db"] = "down";
            auto resp = drogon::HttpResponse::newHttpJsonResponse(out); resp->setStatusCode(drogon::k503ServiceUnavailable); return resp;
        }
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void HealthController::health(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    // Backward-compatible alias. Keep dependency checks non-blocking.
    if (req->path().find("/live") != std::string::npos) { live(req, std::move(cb)); return; }
    ready(req, std::move(cb));
}