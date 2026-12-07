#pragma once
#include <drogon/HttpController.h>
class HealthController : public drogon::HttpController<HealthController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(HealthController::health, "/api/v1/health", drogon::Get);
        ADD_METHOD_TO(HealthController::live, "/api/v1/health/live", drogon::Get);
        ADD_METHOD_TO(HealthController::ready, "/api/v1/health/ready", drogon::Get);
        ADD_METHOD_TO(HealthController::assetLinks, "/.well-known/assetlinks.json", drogon::Get);
        ADD_METHOD_TO(HealthController::shareReel, "/reel/{id}", drogon::Get);
        ADD_METHOD_TO(HealthController::shareProduct, "/product/{id}", drogon::Get);
    METHOD_LIST_END
    void health(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void assetLinks(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void shareReel(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
    void shareProduct(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
};
