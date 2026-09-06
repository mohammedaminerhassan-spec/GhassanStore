#pragma once
#include <drogon/HttpController.h>

// P0 FIX: server-side orders. Previously checkout was local-only SharedPrefs
// (`orders_json`) — wiped on clear-data, no stock decrement, no merchant view.
// Endpoints:
//   POST   /api/v1/orders              {product_id, quantity, idempotency_key?} → 201 {order}
//   GET    /api/v1/orders              ?role=buyer|merchant&limit&offset → {orders[],hasMore}
//   GET    /api/v1/orders/{id}         → {order}
//   PATCH  /api/v1/orders/{id}/status  {status} (merchant only, pending→confirmed→shipped→delivered, or cancelled)
class OrderController : public drogon::HttpController<OrderController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(OrderController::create, "/api/v1/orders", drogon::Post);
        ADD_METHOD_TO(OrderController::list, "/api/v1/orders", drogon::Get);
        ADD_METHOD_TO(OrderController::getOne, "/api/v1/orders/{id}", drogon::Get);
        ADD_METHOD_TO(OrderController::updateStatus, "/api/v1/orders/{id}/status", drogon::Patch);
        ADD_METHOD_TO(OrderController::updateStatusPost, "/api/v1/orders/{id}/status", drogon::Post);
    METHOD_LIST_END

    void create(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void list(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb);
    void getOne(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id);
    void updateStatus(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id);
    void updateStatusPost(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id);
};
