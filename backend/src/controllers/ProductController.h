#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ProductController : public drogon::HttpController<ProductController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ProductController::list, "/api/v1/products", drogon::Get);
        ADD_METHOD_TO(ProductController::create, "/api/v1/products", drogon::Post);
        ADD_METHOD_TO(ProductController::getOne, "/api/v1/products/{id}", drogon::Get);
        ADD_METHOD_TO(ProductController::update, "/api/v1/products/{id}", drogon::Put);
        ADD_METHOD_TO(ProductController::remove, "/api/v1/products/{id}", drogon::Delete);
    METHOD_LIST_END
    void list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void update(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    // Re-queue pending products whose async moderation was interrupted
    // (restart, pool saturation, provider outage). Called from main.cc.
    static void recoverPendingModeration();
private:
    void listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOneBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void updateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
};
