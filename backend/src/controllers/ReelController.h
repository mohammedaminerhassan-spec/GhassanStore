#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ReelController : public drogon::HttpController<ReelController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ReelController::list, "/api/v1/reels", drogon::Get);
        ADD_METHOD_TO(ReelController::create, "/api/v1/reels", drogon::Post);
        ADD_METHOD_TO(ReelController::moderate, "/api/v1/reels/moderate", drogon::Post);
        ADD_METHOD_TO(ReelController::getOne, "/api/v1/reels/{id}", drogon::Get);
        ADD_METHOD_TO(ReelController::remove, "/api/v1/reels/{id}", drogon::Delete);
        ADD_METHOD_TO(ReelController::addView, "/api/v1/reels/{id}/view", drogon::Post);
        ADD_METHOD_TO(ReelController::addView, "/api/ai/reels/{id}/view", drogon::Post);
    METHOD_LIST_END
    void list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void moderate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void addView(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
private:
    void listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void moderateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOneBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void addViewBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
};
