#pragma once
#include <drogon/HttpController.h>
using namespace drogon;

class CallController : public drogon::HttpController<CallController> {
public:
    METHOD_LIST_BEGIN
        // Primary routes (matching Kotlin AuthApiService)
        ADD_METHOD_TO(CallController::create,  "/api/v1/calls/call",       Post);  // Kotlin: createCall
        ADD_METHOD_TO(CallController::create,  "/api/v1/calls",            Post);  // alias
        ADD_METHOD_TO(CallController::create,  "/api/v1/calls/initiate",   Post);  // alias
        ADD_METHOD_TO(CallController::respond, "/api/v1/calls/{id}/respond", Post);
        ADD_METHOD_TO(CallController::end,     "/api/v1/calls/{id}/end",   Post);
        ADD_METHOD_TO(CallController::history, "/api/v1/calls/history",    Get);
    METHOD_LIST_END

    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
