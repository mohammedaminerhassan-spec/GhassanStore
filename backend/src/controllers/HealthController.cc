#include "HealthController.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/AsyncWorker.h"
#include <json/json.h>
void HealthController::health(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    Json::Value out; out["status"]="ok"; out["service"]="ghassanstore-backend"; out["version"]="1.0";
    // DB check — real health for docker
    try { auto db = g_db ? g_db : drogon::app().getDbClient(); auto r=db->execSqlSync("SELECT 1"); out["db"]="up"; } catch(...) { out["db"]="down"; out["status"]="degraded"; }
    out["queue"]= (int)::utils::AsyncWorker::instance().queueSize();
    out["cache"]= ::utils::RedisCache::instance().isAvailable() ? "redis+LRU" : "LRU";
    auto resp = HttpResponse::newHttpJsonResponse(out);
    resp->setStatusCode(k200OK);
    cb(resp);
}
