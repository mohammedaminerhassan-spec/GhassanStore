#include "HealthController.h"
#include <json/json.h>
void HealthController::health(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    Json::Value out; out["status"]="ok"; out["service"]="ghassanstore-backend"; out["version"]="1.0";
    auto resp = HttpResponse::newHttpJsonResponse(out);
    resp->setStatusCode(k200OK);
    cb(resp);
}
