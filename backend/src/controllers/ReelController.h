#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ReelController : public drogon::HttpController<ReelController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ReelController::list, "/api/v1/reels", Get);
        ADD_METHOD_TO(ReelController::create, "/api/v1/reels", Post);
        ADD_METHOD_TO(ReelController::moderate, "/api/v1/reels/moderate", Post);
    METHOD_LIST_END
    void list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void moderate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
