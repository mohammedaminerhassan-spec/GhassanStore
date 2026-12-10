#pragma once
#include <drogon/WebSocketController.h>
#include <drogon/HttpAppFramework.h>
#include <cstdlib>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <atomic>
#include <mutex>
#include <chrono>
#include <array>
#include <functional>
#ifdef __has_include
# if __has_include(<xxhash.h>)
# include <xxhash.h>
# define GS_WS_HAVE_XXHASH 1
# endif
#endif
using namespace drogon;
class ChatWsController : public drogon::WebSocketController<ChatWsController> {
public:
    struct WsCtx {
        std::string userId;
        bool analytics = false;
        // Access-token exp (epoch seconds) captured at handshake; heartbeat
        // closes the connection once past it (0 = unknown, no expiry check).
        long long tokenExpSec{0};
        // The connection's own I/O loop: every send/close must be posted
        // here, never executed on arbitrary worker/main threads.
        trantor::EventLoop* loop{nullptr};
        // Bytes queued to this connection's loop but not yet sent
        // (backpressure accounting in sendToUser).
        std::atomic<std::size_t> queuedBytes{0};
    };
    void handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) override;
    void handleConnectionClosed(const WebSocketConnectionPtr& wsConn) override;
    void handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) override;
    static bool sendToUser(const std::string& userId, const std::string& rawJson);
    // Local-only delivery (no Redis fan-out re-publish): used when delivering
    // a message that arrived FROM another instance via Redis.
    static bool sendToUserLocal(const std::string& userId, const std::string& rawJson);
    static bool sendToUserImpl(const std::string& userId, const std::string& rawJson, bool publishRemote);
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
        struct UserData {
            std::unordered_set<WebSocketConnectionPtr> conns;
            std::chrono::steady_clock::time_point lastSeen{};
        };
        std::unordered_map<std::string, UserData> users;
    };
    static std::array<Shard, kShards> shards_;
    static inline std::size_t shardIdx(const std::string& userId) {
#ifdef GS_WS_HAVE_XXHASH
        return static_cast<std::size_t>(XXH3_64bits(userId.data(), userId.size())) % kShards;
#else
        return std::hash<std::string>{}(userId) % kShards;
#endif
    }
    static std::size_t maxConnections() {
        static const std::size_t value = [] {
            const char* e = std::getenv("WS_MAX_CONNECTIONS");
            if (e) {
                try {
                    const long long v = std::stoll(e);
                    if (v >= 100 && v <= 200000) return static_cast<std::size_t>(v);
                    LOG_WARN << "WS_MAX_CONNECTIONS=" << v << " out of range [100,200000], using default";
                } catch (...) {}
            }
            return kMaxConnectionsDefault;
        }();
        return value;
    }
    static constexpr std::size_t kMaxConnectionsDefault = 8000;
    static constexpr int kPingIntervalSec = 30;
    static constexpr int kIdleTimeoutSec = 300;
    static void startHeartbeatOnce();
    static void completeConnection(const WebSocketConnectionPtr& wsConn, const std::string& userId, bool isAnalytics, trantor::EventLoop* connLoop, long long tokenExpSec);
    bool checkRateLimit(const std::string& userId);
    void handleNewMessageImpl(const WebSocketConnectionPtr& wsConn,
                              std::string&& message,
                              const WebSocketMessageType& type,
                              bool rateLimitAlreadyChecked,
                              bool banAlreadyChecked);
};
