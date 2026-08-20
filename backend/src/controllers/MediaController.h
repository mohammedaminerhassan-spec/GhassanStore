#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class MediaController : public drogon::HttpController<MediaController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(MediaController::upload, "/api/v1/media/upload", Post);
    METHOD_LIST_END
    void upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
