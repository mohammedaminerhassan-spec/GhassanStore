#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ReelController : public drogon::HttpController<ReelController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ReelController::list, "/api/v1/reels", drogon::Get);
        ADD_METHOD_TO(ReelController::create, "/api/v1/reels", drogon::Post);
        ADD_METHOD_TO(ReelController::getOne, "/api/v1/reels/{id}", drogon::Get);
        ADD_METHOD_TO(ReelController::remove, "/api/v1/reels/{id}", drogon::Delete);
        ADD_METHOD_TO(ReelController::update, "/api/v1/reels/{id}", drogon::Patch);
        ADD_METHOD_TO(ReelController::addView, "/api/v1/reels/{id}/view", drogon::Post);
    METHOD_LIST_END
    void list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void update(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void addView(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    static void recoverPendingModeration();
private:
    void listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void getOneBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void updateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void addViewBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
};
