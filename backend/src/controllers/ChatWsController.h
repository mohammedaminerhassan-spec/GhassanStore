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

    static void periodicCleanup();
    WS_PATH_LIST_BEGIN
        WS_PATH_ADD("/api/v1/ws/chat");
        WS_PATH_ADD("/v1/ws");
        WS_PATH_ADD("/ws/chat");
        WS_PATH_ADD("/api/v1/ws/analytics");
    WS_PATH_LIST_END
private:

    static constexpr std::size_t kShards = 16;
    struct Shard {
        std::mutex mtx;
        std::unordered_map<std::string, std::unordered_set<WebSocketConnectionPtr>> conns;
        std::unordered_map<std::string, std::chrono::steady_clock::time_point> lastMsgTime;
        std::unordered_map<std::string, int> msgCount;

        std::unordered_map<std::string, std::chrono::steady_clock::time_point> lastSeen;
    };
    static std::array<Shard, kShards> shards_;
    static inline std::size_t shardIdx(const std::string& userId) {
        return std::hash<std::string>{}(userId) % kShards;
    }
    // P0 Oracle Free Tier (2 OCPU/12GB ARM): 50k conns ≈ 1GB+ RAM alone → OOM.
    // Cap 8k + per-IP limit in nginx (addr_ws 10). Raise only with PgBouncer + 4 OCPU+.
    static constexpr std::size_t kMaxConnections = 8000;

    static constexpr int kPingIntervalSec = 30;
    static constexpr int kIdleTimeoutSec = 300;
    static void startHeartbeatOnce();
    bool checkRateLimit(const std::string& userId);
};
