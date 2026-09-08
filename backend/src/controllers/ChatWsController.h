#pragma once
#include <drogon/WebSocketController.h>
#include <drogon/HttpAppFramework.h>
#include <unordered_map>
#include <unordered_set>
#include <mutex>
#include <chrono>
#include <array>
#include <functional>
using namespace drogon;

class ChatWsController : public drogon::WebSocketController<ChatWsController> {
public:
    // P1 FIX: ميّز اتصالات التحليلات عن الشات — المساران كانا يشتركان نفس
    // الـregistry فيبعث عميل تحليلات رسائل شات. الـflag يُضبط من path الطلب.
    struct WsCtx {
        std::string userId;
        bool analytics = false;
    };
    void handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) override;
    void handleConnectionClosed(const WebSocketConnectionPtr& wsConn) override;
    void handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) override;
    static bool sendToUser(const std::string& userId, const Json::Value& message);
    static bool sendToUser(const std::string& userId, const std::string& rawJson);
    static bool isUserConnected(const std::string& userId);
    WS_PATH_LIST_BEGIN
        WS_PATH_ADD("/api/v1/ws/chat");
        WS_PATH_ADD("/v1/ws");
        WS_PATH_ADD("/ws/chat");
        WS_PATH_ADD("/api/v1/ws/analytics");
    WS_PATH_LIST_END
private:
    // 16-shard concurrent map — each shard has its own mutex.
    // P0 FIX: multi-device fan-out — one user may hold N connections
    // (phone + tablet + web). conns maps userId -> set of live sockets.
    static constexpr std::size_t kShards = 16;
    struct Shard {
        std::mutex mtx;
        std::unordered_map<std::string, std::unordered_set<WebSocketConnectionPtr>> conns;
        std::unordered_map<std::string, std::chrono::steady_clock::time_point> lastMsgTime;
        std::unordered_map<std::string, int> msgCount;
        // App-level keepalive: last activity (connect/message/pong) per user.
        // Heartbeat reaper closes users idle > kIdleTimeout without holding locks during send.
        std::unordered_map<std::string, std::chrono::steady_clock::time_point> lastSeen;
    };
    static std::array<Shard, kShards> shards_;
    static inline std::size_t shardIdx(const std::string& userId) {
        return std::hash<std::string>{}(userId) % kShards;
    }
    static constexpr std::size_t kMaxConnections = 50000;
    // App-level ping every 30s (nginx proxy_read_timeout is 86400s); idle
    // users (>5min without any frame/pong) are reaped to free dead sockets.
    static constexpr int kPingIntervalSec = 30;
    static constexpr int kIdleTimeoutSec = 300;
    static void startHeartbeatOnce();
    bool checkRateLimit(const std::string& userId);
};
