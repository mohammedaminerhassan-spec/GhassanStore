#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
using namespace drogon;

void HealthController::live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value out;
    out["status"] = "ok";
    cb(drogon::HttpResponse::newHttpJsonResponse(out));
}

void HealthController::ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {

    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), []() {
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

        if (out["db"].asString() != "up") {
            out["status"] = "not_ready";
            auto r = drogon::HttpResponse::newHttpJsonResponse(out);
            r->setStatusCode(drogon::k503ServiceUnavailable);
            return r;
        }
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void HealthController::health(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ready(req, std::move(cb));
}
