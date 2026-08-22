#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ProductController : public drogon::HttpController<ProductController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ProductController::list, "/api/v1/products", Get);
        ADD_METHOD_TO(ProductController::create, "/api/v1/products", Post);
        ADD_METHOD_TO(ProductController::getOne, "/api/v1/products/{id}", Get);
        ADD_METHOD_TO(ProductController::remove, "/api/v1/products/{id}", Delete);
        ADD_METHOD_TO(ProductController::zones, "/api/v1/zones", Get);
    METHOD_LIST_END
    void list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void zones(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
