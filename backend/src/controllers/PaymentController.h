#pragma once
#include <drogon/HttpController.h>

class PaymentController : public drogon::HttpController<PaymentController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(PaymentController::plans, "/api/v1/payments/plans", drogon::Get);
        ADD_METHOD_TO(PaymentController::createOrder, "/api/v1/payments/create-order", drogon::Post);
        ADD_METHOD_TO(PaymentController::captureOrder, "/api/v1/payments/capture-order", drogon::Post);
        ADD_METHOD_TO(PaymentController::subscriptionStatus, "/api/v1/payments/subscription/status", drogon::Get);
        ADD_METHOD_TO(PaymentController::cancelSubscription, "/api/v1/payments/subscription/cancel", drogon::Post);
        ADD_METHOD_TO(PaymentController::webhook, "/api/v1/payments/webhook", drogon::Post);
    METHOD_LIST_END

    void plans(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void createOrder(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void captureOrder(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void subscriptionStatus(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void cancelSubscription(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void webhook(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
