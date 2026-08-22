#include "HealthController.h"
#include "../utils/Globals.h"
#include <json/json.h>

void HealthController::health(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    Json::Value out;
    out["status"] = "ok";
    out["service"] = "ghassanstore-backend";
    out["version"] = "1.0";

    try {
        if (!g_db) throw std::runtime_error("database client not initialized");
        g_db->execSqlSync("SELECT 1");
        out["database"] = "ok";
    } catch (const std::exception& e) {
        out["database"] = "error";
        out["database_error"] = e.what();
        auto resp = HttpResponse::newHttpJsonResponse(out);
        resp->setStatusCode(k503ServiceUnavailable);
        cb(resp);
        return;
    }

    auto resp = HttpResponse::newHttpJsonResponse(out);
    resp->setStatusCode(k200OK);
    cb(resp);
}
