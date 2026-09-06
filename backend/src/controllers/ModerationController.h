#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ModerationController : public drogon::HttpController<ModerationController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ModerationController::check, "/api/v1/moderation/check", drogon::Post);
        ADD_METHOD_TO(ModerationController::salesCoach, "/api/v1/ai/salescoach/chat", drogon::Post);
        ADD_METHOD_TO(ModerationController::groqChat, "/api/v1/ai/groq/chat", drogon::Post);
        ADD_METHOD_TO(ModerationController::moderateContentCompat, "/api/v1/ai/moderate-content", drogon::Post);
        ADD_METHOD_TO(ModerationController::analyzeImagesCompat, "/api/v1/ai/analyze-images", drogon::Post);
    METHOD_LIST_END
    void check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void groqChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void moderateContentCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void analyzeImagesCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void checkBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void salesCoachBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static void groqChatBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
