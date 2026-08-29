#pragma once
#include <drogon/WebSocketController.h>
#include <drogon/HttpAppFramework.h>
#include <unordered_map>
#include <mutex>
#include <chrono>
using namespace drogon;

// Realtime chat via Drogon WebSocket — optimized for 10k+ concurrent
class ChatWsController : public drogon::WebSocketController<ChatWsController> {
public:
    void handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) override;
    void handleConnectionClosed(const WebSocketConnectionPtr& wsConn) override;
    void handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) override;
    WS_PATH_LIST_BEGIN
        WS_PATH_ADD("/api/v1/ws/chat");
        WS_PATH_ADD("/v1/ws"); // legacy for CallSignaling
        WS_PATH_ADD("/ws/chat");
    WS_PATH_LIST_END
private:
    static std::unordered_map<std::string, WebSocketConnectionPtr> conns_;
    static std::mutex mtx_;
    static std::unordered_map<std::string, std::chrono::steady_clock::time_point> lastMsgTime_;
    static std::unordered_map<std::string, int> msgCount_;
    bool checkRateLimit(const std::string& userId);
};
