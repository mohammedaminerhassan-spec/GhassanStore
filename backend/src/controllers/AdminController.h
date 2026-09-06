#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class AdminController : public drogon::HttpController<AdminController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(AdminController::stats, "/api/v1/admin/stats", drogon::Get);
        ADD_METHOD_TO(AdminController::users, "/api/v1/admin/users", drogon::Get);
        ADD_METHOD_TO(AdminController::revenue, "/api/v1/admin/revenue", drogon::Get);
    METHOD_LIST_END
    void stats(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void users(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void revenue(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
private:
    void statsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void usersBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void revenueBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    std::string checkAdmin(const HttpRequestPtr& req);
};
