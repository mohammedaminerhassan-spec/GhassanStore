#pragma once
#include <drogon/HttpController.h>

class MetricsController : public drogon::HttpController<MetricsController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(MetricsController::metrics, "/metrics", drogon::Get);
    METHOD_LIST_END

    void metrics(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
