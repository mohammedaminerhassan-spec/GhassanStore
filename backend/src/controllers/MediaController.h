#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class MediaController : public drogon::HttpController<MediaController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(MediaController::upload, "/api/v1/media/upload", drogon::Post);
        // Direct to object storage: the backend signs a URL, the device
        // uploads the bytes to the store and the backend never sees them.
        ADD_METHOD_TO(MediaController::presign, "/api/v1/media/presign", drogon::Post);
        ADD_METHOD_TO(MediaController::completeUpload, "/api/v1/media/complete", drogon::Post);
        ADD_METHOD_TO(MediaController::downloadPrivate, "/api/v1/media/private/{1}", drogon::Get);
    METHOD_LIST_END
    void upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void presign(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void completeUpload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void downloadPrivate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string filename);
    static void uploadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void presignBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void completeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void periodicCleanup();
};
