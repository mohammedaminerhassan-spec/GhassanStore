#pragma once
#include <drogon/HttpController.h>
#include <functional>
#include <string>

class ConversationController : public drogon::HttpController<ConversationController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(ConversationController::list, "/api/v1/conversations", drogon::Get);
        ADD_METHOD_TO(ConversationController::messages, "/api/v1/conversations/{id}/messages", drogon::Get);
        ADD_METHOD_TO(ConversationController::sendMessage, "/api/v1/conversations/{id}/messages", drogon::Post);
        ADD_METHOD_TO(ConversationController::markRead, "/api/v1/conversations/{id}/read", drogon::Post);
        ADD_METHOD_TO(ConversationController::getOrCreate, "/api/v1/conversations/{userId}", drogon::Post);
        ADD_METHOD_TO(ConversationController::legacyMessages, "/api/v1/messages", drogon::Get);
    METHOD_LIST_END

    void list(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void messages(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
    void sendMessage(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
    void markRead(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
    void getOrCreate(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string userId);
    void legacyMessages(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
