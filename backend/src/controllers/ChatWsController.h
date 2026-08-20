#pragma once
#include <drogon/WebSocketController.h>
#include <drogon/HttpAppFramework.h>
using namespace drogon;

// Realtime chat via Drogon WebSocket — smart pointers, no leaks
class ChatWsController : public drogon::WebSocketController<ChatWsController> {
public:
    void handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) override;
    void handleConnectionClosed(const WebSocketConnectionPtr& wsConn) override;
    void handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) override;
    WS_PATH_LIST_BEGIN
        WS_PATH_ADD("/api/v1/ws/chat");
    WS_PATH_LIST_END
private:
    static std::unordered_map<std::string, WebSocketConnectionPtr> conns_;
    static std::mutex mtx_;
};
