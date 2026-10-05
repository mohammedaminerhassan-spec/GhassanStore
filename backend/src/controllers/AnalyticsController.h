#pragma once
#include <drogon/HttpController.h>

class AnalyticsController : public drogon::HttpController<AnalyticsController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(AnalyticsController::overview, "/api/v1/analytics/overview", drogon::Get);
    METHOD_LIST_END

    void overview(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);

private:
    void overviewBlocking(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
