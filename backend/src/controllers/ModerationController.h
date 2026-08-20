#pragma once
#include <drogon/HttpController.h>
using namespace drogon;
class ModerationController : public drogon::HttpController<ModerationController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ModerationController::check, "/api/v1/moderation/check", Post);
        ADD_METHOD_TO(ModerationController::salesCoach, "/api/v1/ai/salescoach/chat", Post);
        ADD_METHOD_TO(ModerationController::groqChat, "/api/v1/ai/groq/chat", Post);
    METHOD_LIST_END
    void check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void groqChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
};
