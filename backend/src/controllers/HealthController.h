#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class HealthController : public drogon::HttpController<HealthController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(HealthController::health, "/api/v1/health", Get);
    METHOD_LIST_END
    void health(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
