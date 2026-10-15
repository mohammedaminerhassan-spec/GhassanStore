#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class CallController : public drogon::HttpController<CallController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(CallController::create, "/api/v1/calls/initiate", drogon::Post);
        ADD_METHOD_TO(CallController::respond, "/api/v1/calls/{id}/respond", drogon::Post);
        ADD_METHOD_TO(CallController::end, "/api/v1/calls/{id}/end", drogon::Post);
        ADD_METHOD_TO(CallController::history, "/api/v1/calls/history", drogon::Get);
    METHOD_LIST_END
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void expireStaleRingingCalls() noexcept;
private:
    void createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void respondBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void endBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void historyBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
