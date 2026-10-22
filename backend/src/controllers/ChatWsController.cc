#include "ChatWsController.h"
#include <drogon/drogon.h>
#include <drogon/orm/DbClient.h>
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/AuthGuard.h"
#include "../utils/Cache.h"
#include "../utils/TextUtil.h"
#include "../services/FcmService.h"
#include "../services/GroqService.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
#include "../utils/ModerationRunner.h"
#include <sstream>
#include <algorithm>
#include <atomic>
#include <cstdlib>
#include <thread>
#include <mutex>
#include <condition_variable>
#include <vector>
#include <queue>
#include <memory>
#include <unordered_set>
#include <unordered_map>
using namespace drogon;
std::array<ChatWsController::Shard, ChatWsController::kShards> ChatWsController::shards_;
static std::atomic<std::size_t> g_liveConns{0};
namespace {
inline const std::string& processInstanceId() {
    static const std::string id = drogon::utils::getUuid();
    return id;
}
// Cross-replica WebSocket fan-out costs one blocking Redis PUBLISH per outbound
// frame (3 per chat message). In a single-replica deployment every published
// frame is discarded by the self-filter in deliverRemoteFanout, so it is pure
// latency on the chat pool. Opt in explicitly when running >1 replica.
inline bool wsFanoutEnabled() {
    static const bool on = [] {
        const char* v = std::getenv("WS_MULTI_INSTANCE");
        return v && *v && std::string(v) != "0" && std::string(v) != "false";
    }();
    return on;
}
void startWsFanoutOnce();
struct ConversationMembers {
    bool valid{false};
    std::string user1;
    std::string user2;
};
inline std::string jsonCompact(const Json::Value& value) {
    return ::utils::jsonString(value);
}
bool parseMembers(const drogon::orm::Result& rows, ConversationMembers& out) {
    if (rows.empty()) return false;
    out.user1 = rows[0]["user1_id"].as<std::string>();
    out.user2 = rows[0]["user2_id"].as<std::string>();
    out.valid = !out.user1.empty() && !out.user2.empty();
    return out.valid;
}
struct WsSnapshot {
    drogon::WebSocketConnectionPtr conn;
    std::string userId;
    bool idle{false};
};
class HeartbeatExecutor {
public:
    static HeartbeatExecutor& instance() {
        static HeartbeatExecutor ex;
        return ex;
    }
    void startOnce() {
        std::call_once(flag_, [this] {
            running_.store(true);
            worker_ = std::thread([this] { this->loop(); });
        });
    }
    void stop() {
        running_.store(false);
        cv_.notify_all();
        try { if (worker_.joinable()) worker_.join(); } catch (...) {}
    }
    ~HeartbeatExecutor() { stop(); }
    void submit(std::vector<WsSnapshot> toPing, std::vector<WsSnapshot> toClose, std::string pingStr) {
        {
            std::lock_guard<std::mutex> lk(mtx_);
            // "Latest snapshot wins". The previous implementation kept a
            // bounded queue and silently dropped the task when it was full.
            // A dropped heartbeat means no pings are sent and idle
            // connections are never reaped, which leaks connection objects,
            // lastSeen entries and file descriptors under load.
            pending_ = Task{std::move(toPing), std::move(toClose), std::move(pingStr)};
            hasPending_ = true;
        }
        cv_.notify_one();
    }
private:
    struct Task { std::vector<WsSnapshot> toPing; std::vector<WsSnapshot> toClose; std::string pingStr; };
    void loop() {
        for (;;) {
            Task t;
            {
                std::unique_lock<std::mutex> lk(mtx_);
                cv_.wait(lk, [this] { return hasPending_ || !running_.load(); });
                if (!running_.load() && !hasPending_) return;
                t = std::move(pending_);
                pending_ = Task{};
                hasPending_ = false;
            }
            for (auto& s : t.toPing) {
                try { if (s.conn && s.conn->connected()) s.conn->send(t.pingStr); } catch (...) {}
            }
            for (auto& s : t.toClose) {
                try { if (s.conn && s.conn->connected()) s.conn->shutdown(); } catch (...) {}
            }
        }
    }
    std::once_flag flag_;
    std::atomic<bool> running_{false};
    std::mutex mtx_;
    std::condition_variable cv_;
    bool hasPending_ = false;
    Task pending_;
    std::thread worker_;
};
bool isWsBannedCached(const std::string& userId, bool& known) {
    known = false;
    if (userId.empty()) { known = true; return false; }
    // Same cache key as the HTTP path (utils::AuthGuard.h) so that a ban is
    // only looked up once and invalidated by a single delete.
    const std::string key = ::utils::banCacheKey(userId);
    if (auto c = ::utils::LruCache::instance().get(key)) {
        // Authorization cache values must be canonical. A malformed entry is
        // unknown, not an implicit "not banned" result; the caller will use
        // the coalesced asynchronous Redis/DB verification path.
        if (*c == "1") { known = true; return true; }
        if (*c == "0") { known = true; return false; }
        try { ::utils::LruCache::instance().del(key); } catch (...) {}
    }
    return false;
}
// Each waiter retains its original frame until the ban lookup completes.
// A slow database must not turn incoming WebSocket traffic into an unbounded
// per-user heap queue. Excess frames fail closed by disconnecting that sender.
constexpr std::size_t kMaxWsBanWaitersPerUser = 4;
// The per-user cap alone is insufficient when many authenticated clients
// arrive while the database is slow. Count callbacks until the event-loop
// dispatcher releases their captured frames, with a hard global heap bound.
constexpr std::size_t kMaxWsBanWaitersGlobal = 256;
struct WsBanInFlightState {
    std::mutex mutex;
    std::unordered_map<std::string, std::vector<std::function<void(bool)>>> waiters;
    std::size_t pendingCount{0};
};
WsBanInFlightState& wsBanInFlightState() {
    static WsBanInFlightState state;
    return state;
}
void releaseWsBanWaiters(std::size_t count) {
    if (count == 0) return;
    auto& state = wsBanInFlightState();
    std::lock_guard<std::mutex> lk(state.mutex);
    state.pendingCount = count >= state.pendingCount ? 0 : state.pendingCount - count;
}
void dispatchWsBanWaiters(std::vector<std::function<void(bool)>> waiters, bool banned) {
    const std::size_t count = waiters.size();
    if (auto* loop = drogon::app().getLoop()) {
        loop->queueInLoop([waiters = std::move(waiters), banned, count]() mutable {
            for (auto& waiter : waiters) {
                try { if (waiter) waiter(banned); } catch (...) {}
            }
            releaseWsBanWaiters(count);
        });
    } else {
        // Without an event loop, fail closed and do not re-enter message
        // processing from a worker thread.
        for (auto& waiter : waiters) {
            try { if (waiter) waiter(true); } catch (...) {}
        }
        releaseWsBanWaiters(count);
    }
}
void verifyWsBanAsync(const std::string& userId, std::function<void(bool)> completion) {
    if (userId.empty()) {
        try { if (completion) completion(true); } catch (...) {}
        return;
    }
    bool waiterOverflow = false;
    bool startLookup = false;
    {
        auto& state = wsBanInFlightState();
        std::lock_guard<std::mutex> lk(state.mutex);
        auto it = state.waiters.find(userId);
        if (state.pendingCount >= kMaxWsBanWaitersGlobal) {
            waiterOverflow = true;
        } else if (it != state.waiters.end()) {
            if (it->second.size() >= kMaxWsBanWaitersPerUser) {
                waiterOverflow = true;
            } else {
                it->second.push_back(std::move(completion));
                ++state.pendingCount;
            }
        } else {
            auto inserted = state.waiters.try_emplace(userId);
            inserted.first->second.push_back(std::move(completion));
            ++state.pendingCount;
            startLookup = inserted.second;
        }
    }
    if (waiterOverflow) {
        // This function is entered from the WebSocket event-loop callback.
        // Close synchronously instead of queueing another lambda that retains
        // the rejected frame; otherwise an attacker could turn overflow into
        // a second, unbounded event-loop queue.
        static std::atomic<unsigned long long> overflowEvents{0};
        const auto eventNo = overflowEvents.fetch_add(1, std::memory_order_relaxed) + 1;
        if ((eventNo & 0xffULL) == 1ULL) {
            LOG_WARN << "WS ban lookup waiter capacity reached; rejecting excess frames (events="
                     << eventNo << ")";
        }
        try { if (completion) completion(true); } catch (...) {}
        return;
    }
    if (!startLookup) return;
    const bool accepted = ::utils::WorkerPools::chatPool().enqueue([userId]() {
        bool banned = true;
        bool resultKnown = false;
        bool refreshRedis = false;
        const std::string cacheKey = ::utils::banCacheKey(userId);
        try {
            std::string cached;
            bool redisHit = false;
            try {
                redisHit = ::utils::RedisCache::instance().get(cacheKey, cached) &&
                    (cached == "0" || cached == "1");
            } catch (...) {}
            if (redisHit) {
                // Redis is only a second-level cache for entries evicted early
                // from L1. Do not refresh its TTL on hits: a short L1 reinsert
                // avoids extending a stale ban decision indefinitely.
                banned = (cached == "1");
                resultKnown = true;
            } else {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) throw std::runtime_error("database unavailable");
                auto r = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", userId);
                // Missing rows fail closed, just like a ban. A successful query with
                // no row is not evidence that this user may send messages.
                if (!r.empty()) {
                    try { banned = !r[0]["is_banned"].isNull() && r[0]["is_banned"].as<bool>(); }
                    catch (...) {
                        try {
                            const std::string value = r[0]["is_banned"].as<std::string>();
                            banned = value == "t" || value == "true" || value == "1";
                        } catch (...) { banned = true; }
                    }
                }
                resultKnown = true;
                refreshRedis = true;
            }
        } catch (const std::exception& e) {
            LOG_ERROR << "WS ban check failed for " << userId << ": " << e.what();
            banned = true;
        } catch (...) {
            banned = true;
        }

        if (resultKnown) {
            try {
                ::utils::LruCache::instance().put(cacheKey, banned ? "1" : "0", refreshRedis ? 60 : 10);
            } catch (...) {}
            if (refreshRedis) {
                try { ::utils::RedisCache::instance().set(cacheKey, banned ? "1" : "0", 60); } catch (...) {}
            }
        }

        std::vector<std::function<void(bool)>> waiters;
        {
            auto& state = wsBanInFlightState();
            std::lock_guard<std::mutex> lk(state.mutex);
            auto it = state.waiters.find(userId);
            if (it != state.waiters.end()) {
                waiters = std::move(it->second);
                state.waiters.erase(it);
            }
        }
        if (banned) LOG_WARN << "WS async-rejected banned/missing user " << userId;
        dispatchWsBanWaiters(std::move(waiters), banned);
    });
    if (!accepted) {
        std::vector<std::function<void(bool)>> waiters;
        {
            auto& state = wsBanInFlightState();
            std::lock_guard<std::mutex> lk(state.mutex);
            auto it = state.waiters.find(userId);
            if (it != state.waiters.end()) {
                waiters = std::move(it->second);
                state.waiters.erase(it);
            }
        }
        LOG_WARN << "WS async ban check rejected: queue full, failing closed for user " << userId;
        dispatchWsBanWaiters(std::move(waiters), true);
    }
}
}
void ChatWsController::periodicCleanup() {
    try {
        for (auto& sh : shards_) {
            std::lock_guard<std::mutex> lk(sh.mtx);
            for (auto it = sh.msgCount.begin(); it != sh.msgCount.end();) {
                if (sh.conns.find(it->first) == sh.conns.end())
                    it = sh.msgCount.erase(it);
                else ++it;
            }
            for (auto it = sh.lastMsgTime.begin(); it != sh.lastMsgTime.end();) {
                if (sh.conns.find(it->first) == sh.conns.end())
                    it = sh.lastMsgTime.erase(it);
                else ++it;
            }
            for (auto it = sh.lastSeen.begin(); it != sh.lastSeen.end();) {
                if (sh.conns.find(it->first) == sh.conns.end())
                    it = sh.lastSeen.erase(it);
                else ++it;
            }
        }
    } catch (...) {}
}
bool ChatWsController::checkRateLimit(const std::string& userId){
    const auto now = std::chrono::steady_clock::now();
    auto& s = shards_[shardIdx(userId)];
    std::lock_guard<std::mutex> lk(s.mtx);
    if (s.lastMsgTime.size() > 5000) {
        for (auto it = s.lastMsgTime.begin(); it != s.lastMsgTime.end();) {
            const auto age = std::chrono::duration_cast<std::chrono::seconds>(now - it->second).count();
            if (age > 120) {
                s.msgCount.erase(it->first);
                it = s.lastMsgTime.erase(it);
            } else {
                ++it;
            }
        }
    }
    auto it = s.lastMsgTime.find(userId);
    if (it == s.lastMsgTime.end()) {
        s.lastMsgTime[userId] = now;
        s.msgCount[userId] = 1;
        return true;
    }
    const auto diff = std::chrono::duration_cast<std::chrono::seconds>(now - it->second).count();
    if (diff >= 1) {
        it->second = now;
        s.msgCount[userId] = 1;
        return true;
    }
    if (s.msgCount[userId] >= 20) return false;
    ++s.msgCount[userId];
    return true;
}
void ChatWsController::startHeartbeatOnce() {
    static std::once_flag flag;
    std::call_once(flag, [] {
        startWsFanoutOnce();
        drogon::app().getLoop()->runEvery(kPingIntervalSec, [] {
            const auto now = std::chrono::steady_clock::now();
            Json::Value ping;
            ping["type"] = "ping";
            const std::string pingStr = jsonCompact(ping);
            std::vector<WsSnapshot> toPing;
            std::vector<WsSnapshot> toClose;
            for (auto& sh : shards_) {
                std::lock_guard<std::mutex> lk(sh.mtx);
                for (auto& [uid, set] : sh.conns) {
                    auto seenIt = sh.lastSeen.find(uid);
                    bool idle = (seenIt != sh.lastSeen.end() &&
                                 std::chrono::duration_cast<std::chrono::seconds>(now - seenIt->second).count() > kIdleTimeoutSec);
                    for (auto& c : set) {
                        if (!c) continue;
                        if (idle) toClose.push_back({c, uid, true});
                        else toPing.push_back({c, uid, false});
                    }
                }
            }
            if (!toPing.empty() || !toClose.empty()) {
                HeartbeatExecutor::instance().submit(std::move(toPing), std::move(toClose), pingStr);
            }
        });
    });
}
void ChatWsController::completeConnection(const WebSocketConnectionPtr& wsConn, const std::string& userId, bool isAnalytics) {
    if (!wsConn || !wsConn->connected()) return;
    const std::size_t wsMaxConns = maxConnections();
    if (g_liveConns.load(std::memory_order_relaxed) >= wsMaxConns) {
        LOG_WARN << "WS over capacity (limit=" << wsMaxConns << "), rejecting user " << userId;
        try { wsConn->shutdown(); } catch (...) {}
        return;
    }
    wsConn->setContext(std::make_shared<WsCtx>(WsCtx{userId, isAnalytics}));
    bool overCapacity = false;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        s.conns[userId].insert(wsConn);
        const auto now = std::chrono::steady_clock::now();
        s.lastSeen[userId] = now;
    }
    g_liveConns.fetch_add(1, std::memory_order_relaxed);
    startHeartbeatOnce();
    if (g_liveConns.load(std::memory_order_relaxed) > wsMaxConns) overCapacity = true;
    if (overCapacity) {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.conns.find(userId);
        if (it != s.conns.end()) {
            it->second.erase(wsConn);
            if (it->second.empty()) {
                s.conns.erase(it);
                s.lastSeen.erase(userId);
            }
        }
        g_liveConns.fetch_sub(1, std::memory_order_relaxed);
        try { wsConn->shutdown(); } catch (...) {}
        return;
    }
    Json::Value out;
    out["type"] = "connected";
    out["user_id"] = userId;
    wsConn->send(jsonCompact(out));
}
void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (userId.empty()) {
        wsConn->shutdown();
        return;
    }
    const bool isAnalytics = req->getPath().find("analytics") != std::string::npos;
    bool banKnown = false;
    const bool isBanned = isWsBannedCached(userId, banKnown);
    if (banKnown) {
        if (isBanned) {
            LOG_WARN << "WS rejected banned user " << userId;
            try { wsConn->shutdown(); } catch (...) {}
            return;
        }
        completeConnection(wsConn, userId, isAnalytics);
        return;
    }
    // GSA-004 FIX: Ban status is not yet in cache.
    // Fail-closed gate: verify ban in DB BEFORE registering connection or sending 'connected'.
    const bool accepted = ::utils::WorkerPools::chatPool().enqueue([userId, wsConn, isAnalytics]() {
        bool banned = true;
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (db) {
                auto r = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", userId);
                if (!r.empty()) {
                    try { banned = !r[0]["is_banned"].isNull() && r[0]["is_banned"].as<bool>(); }
                    catch (...) {
                        try { const std::string s = r[0]["is_banned"].as<std::string>(); banned = (s == "t" || s == "true" || s == "1"); }
                        catch (...) { banned = true; }
                    }
                } // A missing merchant row remains banned (fail closed).
            } else {
                throw std::runtime_error("database unavailable");
            }
        } catch (const std::exception& e) {
            LOG_ERROR << "WS ban check failed for " << userId << ": " << e.what();
            try { if (wsConn && wsConn->connected()) wsConn->shutdown(); } catch (...) {}
            return;
        } catch (...) {
            try { if (wsConn && wsConn->connected()) wsConn->shutdown(); } catch (...) {}
            return;
        }
        try { ::utils::LruCache::instance().put(::utils::banCacheKey(userId), banned ? "1" : "0", 60); } catch (...) {}
        if (banned) {
            LOG_WARN << "WS rejected banned user " << userId;
            try {
                if (wsConn && wsConn->connected()) {
                    if (auto* loop = drogon::app().getLoop()) {
                        loop->queueInLoop([wsConn]() {
                            try { if (wsConn && wsConn->connected()) wsConn->shutdown(); } catch (...) {}
                        });
                    } else {
                        wsConn->shutdown();
                    }
                }
            } catch (...) {}
            return;
        }
        if (auto* loop = drogon::app().getLoop()) {
            loop->queueInLoop([wsConn, userId, isAnalytics]() {
                completeConnection(wsConn, userId, isAnalytics);
            });
        } else {
            completeConnection(wsConn, userId, isAnalytics);
        }
    });
    if (!accepted) {
        LOG_WARN << "WS ban check queue full, rejecting connection for " << userId;
        try { wsConn->shutdown(); } catch (...) {}
    }
}
void ChatWsController::handleNewMessage(const WebSocketConnectionPtr& wsConn,
                                         std::string&& message,
                                         const WebSocketMessageType& type) {
    handleNewMessageImpl(wsConn, std::move(message), type, false, false);
}
void ChatWsController::handleNewMessageImpl(const WebSocketConnectionPtr& wsConn,
                                             std::string&& message,
                                             const WebSocketMessageType& type,
                                             bool rateLimitAlreadyChecked,
                                             bool banAlreadyChecked) {
    if (type != WebSocketMessageType::Text) return;
    if (message.empty()) return;
    if (message.size() > 71680) {
        try {
            Json::Value e; e["type"] = "error"; e["error"] = "message_too_large";
            if (wsConn && wsConn->connected()) wsConn->send(jsonCompact(e));
        } catch (...) {}
        return;
    }
    Json::Value j;
    std::string errs;
    // The frame is parsed on the WebSocket's event-loop thread. Copying it
    // into an istringstream and rebuilding a CharReaderBuilder for every
    // message cost hundreds of microseconds of pure CPU on the I/O thread per
    // frame; a shared reader and a direct parse over the buffer do not.
    static thread_local const Json::CharReaderBuilder kWsReader = [] {
        Json::CharReaderBuilder b;
        b["collectComments"] = false;
        b["allowComments"] = false;
        b["failIfExtra"] = false;
        return b;
    }();
    std::unique_ptr<Json::CharReader> wsReader(kWsReader.newCharReader());
    auto sendWsError = [&wsConn](const std::string& code) {
        try {
            Json::Value e; e["type"] = "error"; e["error"] = code;
            if (wsConn && wsConn->connected()) wsConn->send(jsonCompact(e));
        } catch (...) {}
    };
    if (!wsReader->parse(message.data(), message.data() + message.size(), &j, &errs)) { sendWsError("invalid_json"); return; }
    const auto ctx = wsConn->getContext<WsCtx>();
    const std::string senderId = ctx ? ctx->userId : std::string{};
    if (senderId.empty()) { wsConn->shutdown(); return; }
    if (!rateLimitAlreadyChecked && !checkRateLimit(senderId)) return;
    if (!banAlreadyChecked) {
        bool banKnown = false;
        const bool banned = isWsBannedCached(senderId, banKnown);
        if (banKnown && banned) {
            LOG_WARN << "WS frame rejected for banned user " << senderId;
            try { wsConn->shutdown(); } catch (...) {}
            return;
        }
        if (!banKnown) {
            // The ban cache can expire while a WebSocket remains connected.
            // Do not process this frame until the async DB lookup completes.
            // Matching frames share one lookup; allowed frames resume on the
            // WebSocket event loop without consuming the per-user rate limit twice.
            verifyWsBanAsync(senderId, [this, wsConn, message = std::move(message), type](bool resolvedBanned) mutable {
                if (!wsConn || !wsConn->connected()) return;
                if (resolvedBanned) {
                    try { wsConn->shutdown(); } catch (...) {}
                    return;
                }
                handleNewMessageImpl(wsConn, std::move(message), type, true, true);
            });
            return;
        }
    }
    auto queueSafe = [](auto&& fn) {
        try {
            if (drogon::app().isRunning()) {
                try {
                    auto* loop = drogon::app().getLoop();
                    if (loop) { loop->queueInLoop(std::forward<decltype(fn)>(fn)); return; }
                } catch (...) {}
            }
        } catch (...) {}
        fn();
    };
    {
        auto& s = shards_[shardIdx(senderId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        s.lastSeen[senderId] = std::chrono::steady_clock::now();
    }
    const std::string msgType = j.get("type", "").asString();
    if (ctx && ctx->analytics && msgType != "pong" && msgType != "ping") {
        sendWsError("forbidden");
        return;
    }
    if (msgType == "pong" || msgType == "ping") {
        Json::Value out; out["type"] = "pong";
        wsConn->send(jsonCompact(out));
        return;
    }
    if (msgType == "typing") {
        std::string convId = j.get("conversationId", "").asString();
        if (convId.empty()) convId = j.get("conversation_id", "").asString();
        if (convId.empty() || convId.size() > 128) return;
        const bool isTyping = j.get("is_typing", j.get("isTyping", false).asBool()).asBool();
        const std::string cacheKey = "conv_members:" + convId;
        ConversationMembers members;
        if (auto cached = ::utils::LruCache::instance().get(cacheKey)) {
            const auto p = cached->find('|');
            if (p != std::string::npos) {
                members.user1 = cached->substr(0, p);
                members.user2 = cached->substr(p + 1);
                members.valid = !members.user1.empty() && !members.user2.empty();
            }
        }
        auto sendTyping = [convId, senderId, isTyping](const std::string& targetId) {
            if (targetId.empty()) return;
            Json::Value t;
            t["type"] = "typing";
            t["conversation_id"] = convId;
            t["conversationId"] = convId;
            t["user_id"] = senderId;
            t["userId"] = senderId;
            t["is_typing"] = isTyping;
            t["isTyping"] = isTyping;
            ChatWsController::sendToUser(targetId, t);
        };
        if (members.valid) {
            if (senderId != members.user1 && senderId != members.user2) return;
            sendTyping(senderId == members.user1 ? members.user2 : members.user1);
            return;
        }
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [convId, senderId, isTyping, cacheKey, sendTyping, queueSafe]() {
                try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (!db) return;
                    auto rows = db->execSqlSync(
                        "SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
                    ConversationMembers m;
                    if (!parseMembers(rows, m)) return;
                    ::utils::LruCache::instance().put(cacheKey, m.user1 + "|" + m.user2, 60);
                    if (senderId != m.user1 && senderId != m.user2) return;
                    const std::string targetId = senderId == m.user1 ? m.user2 : m.user1;
                    queueSafe([targetId, sendTyping]() {
                        sendTyping(targetId);
                    });
                } catch (const std::exception& e) {
                    LOG_WARN << "Typing member lookup failed: " << e.what();
                } catch (...) {}
            });
        if (!accepted) return;
        return;
    }
    if (msgType == "subscribe" || msgType == "unsubscribe" || msgType == "mark_read") {
        const std::string requestedConv = j.get("conversationId", j.get("conversation_id", "")).asString();
        if (requestedConv.empty() || requestedConv.size() > 128) return;
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [requestedConv, senderId, msgType, wsConn, queueSafe]() {
                bool allowed = false;
                try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (!db) return;
                    auto rows = db->execSqlSync(
                        "SELECT user1_id,user2_id,last_seq FROM conversations WHERE id=$1", requestedConv);
                    if (rows.empty()) return;
                    const auto u1 = rows[0]["user1_id"].as<std::string>();
                    const auto u2 = rows[0]["user2_id"].as<std::string>();
                    allowed = senderId == u1 || senderId == u2;
                    if (allowed && msgType == "mark_read") {
                        const auto seq = rows[0]["last_seq"].as<long long>();
                        db->execSqlSync(
                            "INSERT INTO conversation_reads(conversation_id,user_id,last_read_seq,updated_at) VALUES($1,$2,$3::bigint,NOW()) "
                            "ON CONFLICT(conversation_id,user_id) DO UPDATE SET last_read_seq=GREATEST(conversation_reads.last_read_seq,EXCLUDED.last_read_seq),updated_at=NOW()",
                            requestedConv, senderId, std::to_string(seq));
                    }
                } catch (const std::exception& e) {
                    LOG_WARN << "WebSocket conversation control failed: " << e.what();
                    return;
                }
                auto ackFn = [wsConn, msgType, allowed]() {
                    Json::Value out; out["type"] = msgType + "_ack"; out["ok"] = allowed;
                    if (!allowed) out["error"] = "forbidden";
                    try { if (wsConn && wsConn->connected()) wsConn->send(jsonCompact(out)); } catch (...) {}
                };
                queueSafe(std::move(ackFn));
            });
        if (!accepted) return;
        return;
    }
    if (msgType == "signal") {
        std::string targetId = j.get("targetUserId", "").asString();
        if (targetId.empty()) targetId = j.get("target_user_id", "").asString();
        const std::string signalType = j.get("signalType", "").asString();
        const std::string roomName = j.get("roomName", "").asString();
        long long callId = ::utils::asInt64Clamped(j.get("callId", j.get("call_id", Json::Value())), 0, 0, 9223372036854775807LL);
        if (targetId.empty() || targetId == senderId || targetId.size() > 128 || signalType.empty() || signalType.size() > 64 ||
            roomName.size() > 128 || callId <= 0) return;
        const Json::Value payload = j.get("payload", Json::Value(Json::objectValue));
        if (!payload.isObject() || jsonCompact(payload).size() > 65536) return;
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [senderId, targetId, signalType, roomName, callId, payload, callType = j.get("callType", "").asString()]() {
                try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (!db) return;
                    auto rows = db->execSqlSync(
                        "SELECT caller_id,callee_id,channel,call_type,status FROM calls WHERE id=$1::bigint AND status='accepted' LIMIT 1", std::to_string(callId));
                    if (rows.empty()) return;
                    const std::string caller = rows[0]["caller_id"].as<std::string>();
                    const std::string callee = rows[0]["callee_id"].as<std::string>();
                    const std::string channel = rows[0]["channel"].as<std::string>();
                    const std::string expectedType = rows[0]["call_type"].as<std::string>();
                    if (!((senderId == caller && targetId == callee) || (senderId == callee && targetId == caller))) return;
                    if (roomName != channel || (!callType.empty() && callType != expectedType)) return;
                    Json::Value out;
                    out["type"] = "signal";
                    out["fromUserId"] = senderId;
                    out["signalType"] = signalType;
                    out["payload"] = payload;
                    out["callType"] = expectedType;
                    out["roomName"] = channel;
                    out["callId"] = Json::Int64(callId);
                    ChatWsController::sendToUser(targetId, out);
                } catch (...) {}
            });
        (void)accepted;
        return;
    }
    std::string convId = j.get("conversation_id", "").asString();
    if (convId.empty()) convId = j.get("conversationId", "").asString();
    if (convId.empty() || convId.size() > 128) return;
    std::string text = j.get("text", "").asString();
    if (text.empty()) text = j.get("message", "").asString();
    if (text.size() > 2000) { sendWsError("message_too_long"); return; }
    std::string mediaUrl = j.get("media_url", "").asString();
    if (mediaUrl.empty()) mediaUrl = j.get("mediaUrl", "").asString();
    if (mediaUrl.size() > 4096) { sendWsError("media_url_too_long"); return; }
    const int durationSeconds = ::utils::asIntClamped(j.get("durationSeconds", j.get("duration_seconds", Json::Value())), 0, 0, 86400);
    const std::string fileName = j.get("fileName", j.get("file_name", "")).asString();
    bool fileSizeOk = true;
    const int64_t fileSize = ::utils::asInt64Exact(j.get("fileSize", j.get("file_size", Json::Value())), 0, 0, 16777216, fileSizeOk);
    if (!fileSizeOk) { sendWsError("file_too_large"); return; }
    const std::string mimeType = j.get("mimeType", j.get("mime_type", "")).asString();
    const std::string thumbnailUrl = j.get("thumbnailUrl", j.get("thumbnail_url", "")).asString();
    const std::string productJson = j.isMember("product") && j["product"].isObject() ? jsonCompact(j["product"]) : std::string{};
    // A shared product is a small object (id, title, price, currency, image).
    // The old 64 KB ceiling allowed a single frame to carry a 64 KB blob,
    // which was then stored, broadcast and parsed on every reader.
    if (fileName.size() > 255 || mimeType.size() > 128 || thumbnailUrl.size() > 4096 || productJson.size() > 8192) { sendWsError("attachment_too_large"); return; }
    std::string mType = j.get("message_type", "text").asString();
    if (mType == "text" && j.isMember("messageType")) mType = j["messageType"].asString();
    if (msgType == "voice") mType = "voice";
    else if (msgType == "file") mType = "file";
    else if (msgType == "product") mType = "product";
    else if (msgType == "location") mType = "location";
    if (mType != "text" && mType != "voice" && mType != "file" && mType != "product" && mType != "image" && mType != "location") {
        sendWsError("invalid_message_type");
        return;
    }
    std::string locationJson;
    if (mType == "location") {
        const Json::Value& src = j.isMember("location") && j["location"].isObject() ? j["location"] : j;
        Json::Value loc;
        double lat = 0, lng = 0;
        std::string address, name;
        try {
            lat = src.get("lat", src.get("latitude", 0)).asDouble();
            lng = src.get("lng", src.get("longitude", 0)).asDouble();
            address = src.get("address", "").asString();
            name = src.get("name", "").asString();
        } catch (...) {}
        if (!(lat >= -90.0 && lat <= 90.0) || !(lng >= -180.0 && lng <= 180.0) || (address.empty() && name.empty())) {
            sendWsError("invalid_location");
            return;
        }
        if (address.size() > 1600) address.resize(::utils::utf8SafeCut(address, 1600));
        if (name.size() > 480) name.resize(::utils::utf8SafeCut(name, 480));
        loc["lat"] = lat;
        loc["lng"] = lng;
        loc["address"] = address;
        loc["name"] = name;
        locationJson = jsonCompact(loc);
    }
    std::string idempotencyKey = j.get("idempotency_key", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = j.get("idempotencyKey", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = drogon::utils::getUuid();
    if (idempotencyKey.size() > 128) { sendWsError("invalid_idempotency_key"); return; }
    const std::string msgId = drogon::utils::getUuid();
    const int64_t nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
        [convId, senderId, text, mediaUrl, mType, idempotencyKey, msgId, nowMs, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson, locationJson, queueSafe]() {
            struct PersistResult {
                bool ok{false};
                bool duplicate{false};
                std::string targetId;
                std::string serverId;
                int64_t sequence{0};
                int64_t timestamp{0};
            } result;
            // Kept outside the try block so that the catch clauses can roll the
            // transaction back explicitly. Drogon COMMITS a transaction whose
            // destructor runs without an explicit commit or rollback, so a
            // non-SQL exception used to commit the conversation sequence bump
            // while the message row was never inserted.
            std::shared_ptr<drogon::orm::Transaction> trx;
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;
                if (g_groq && !text.empty()) {
                    try {
                        services::ModerationResult mod = ::utils::moderateOnPool("رسالة", "", text, "ar", 4, 5);
                        // providerFailed MUST be checked first: isSafe defaults to
                        // false, so testing !isSafe first reports a provider outage
                        // as a content policy violation and makes the
                        // MODERATION_PERMISSIVE_WITHOUT_KEY escape hatch dead code.
                        if (mod.providerFailed) {
                            const char* permissive = std::getenv("MODERATION_PERMISSIVE_WITHOUT_KEY");
                            if (!permissive || std::string(permissive) != "1") {
                                Json::Value err;
                                err["type"] = "error";
                                err["code"] = "MODERATION_UNAVAILABLE";
                                err["reason"] = "Message moderation temporarily unavailable; please retry shortly";
                                ChatWsController::sendToUser(senderId, err);
                                return;
                            }
                        } else if (!mod.isSafe) {
                            Json::Value err;
                            err["type"] = "error";
                            err["code"] = "CONTENT_POLICY_VIOLATION";
                            err["reason"] = mod.reason.empty() ? "message violated community safety guidelines" : mod.reason;
                            ChatWsController::sendToUser(senderId, err);
                            return;
                        }
                    } catch (const std::exception& e) {
                        LOG_ERROR << "Moderation exception on chat message: " << e.what();
                        const char* permissive = std::getenv("MODERATION_PERMISSIVE_WITHOUT_KEY");
                        if (!permissive || std::string(permissive) != "1") {
                            Json::Value err;
                            err["type"] = "error";
                            err["code"] = "MODERATION_FAILED";
                            err["reason"] = "Safety check failed";
                            ChatWsController::sendToUser(senderId, err);
                            return;
                        }
                    } catch (...) {
                        const char* permissive = std::getenv("MODERATION_PERMISSIVE_WITHOUT_KEY");
                        if (!permissive || std::string(permissive) != "1") {
                            Json::Value err;
                            err["type"] = "error";
                            err["code"] = "MODERATION_FAILED";
                            err["reason"] = "Safety check failed";
                            ChatWsController::sendToUser(senderId, err);
                            return;
                        }
                    }
                }
                trx = db->newTransaction();
                if (!trx) return;
                try { trx->execSqlSync("SET LOCAL statement_timeout='8s'"); } catch (...) {}
                auto existing = trx->execSqlSync(
                    "SELECT id,conversation_id,sender_id,conversation_seq,timestamp "
                    "FROM messages WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3 "
                    "LIMIT 1 FOR UPDATE", idempotencyKey, senderId, convId);
                if (!existing.empty()) {
                    const std::string existingConversation = existing[0]["conversation_id"].as<std::string>();
                    const std::string existingSender = existing[0]["sender_id"].as<std::string>();
                    if (existingConversation != convId || existingSender != senderId) {
                        LOG_WARN << "Idempotency key collision detected for chat message";
                        try { trx->rollback(); } catch (...) {}
                        try {
                            Json::Value colErr;
                            colErr["type"] = "error";
                            colErr["code"] = "IDEMPOTENCY_COLLISION";
                            colErr["idempotency_key"] = idempotencyKey;
                            ChatWsController::sendToUser(senderId, colErr);
                        } catch (...) {}
                        return;
                    }
                    auto members = trx->execSqlSync(
                        "SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
                    ConversationMembers m;
                    if (!parseMembers(members, m)) { try { trx->rollback(); } catch (...) {} return; }
                    result.ok = true;
                    result.duplicate = true;
                    result.serverId = existing[0]["id"].as<std::string>();
                    result.sequence = existing[0]["conversation_seq"].as<long long>();
                    result.timestamp = existing[0]["timestamp"].as<long long>();
                    result.targetId = (senderId == m.user1) ? m.user2 : m.user1;
                    trx.reset();
                } else {
                    auto members = trx->execSqlSync(
                        "SELECT user1_id,user2_id FROM conversations WHERE id=$1 FOR UPDATE", convId);
                    ConversationMembers m;
                    if (!parseMembers(members, m)) { try { trx->rollback(); } catch (...) {} return; }
                    if (senderId != m.user1 && senderId != m.user2) { try { trx->rollback(); } catch (...) {} return; }
                    const std::string lastMessageText = text.empty() ? std::string("attached") : text;
                    auto seqRow = trx->execSqlSync(
                        "UPDATE conversations SET last_seq=last_seq+1, "
                        "last_message=$1, last_message_at=$2::bigint, updated_at=NOW() "
                        "WHERE id=$3 RETURNING last_seq",
                        lastMessageText, std::to_string(nowMs), convId);
                    if (seqRow.empty()) { try { trx->rollback(); } catch (...) {} return; }
                    const int64_t seq = seqRow[0]["last_seq"].as<long long>();
                    auto insRow = trx->execSqlSync(
                        "INSERT INTO messages "
                        "(id,conversation_id,sender_id,message_text,message_type,media_url,timestamp,idempotency_key,status,conversation_seq,"
                        "duration_seconds,file_name,file_size,mime_type,thumbnail_url,product_json) "
                        "VALUES ($1,$2,$3,$4,$5,$6,$7::bigint,$8,'SENT',$9::bigint,$10,$11,$12::bigint,$13,$14,$15) "
                        "ON CONFLICT (conversation_id, sender_id, idempotency_key) WHERE idempotency_key <> '' DO NOTHING RETURNING id",
                        msgId, convId, senderId, text, mType, mediaUrl, std::to_string(nowMs), idempotencyKey, std::to_string(seq),
                        durationSeconds, fileName, std::to_string(fileSize), mimeType, thumbnailUrl, locationJson.empty() ? productJson : locationJson);
                    if (insRow.empty()) {
                        auto winner = trx->execSqlSync(
                            "SELECT id,conversation_seq,timestamp FROM messages "
                            "WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3 LIMIT 1",
                            idempotencyKey, senderId, convId);
                        if (winner.empty()) { try { trx->rollback(); } catch (...) {} return; }
                        result.ok = true;
                        result.duplicate = true;
                        result.serverId = winner[0]["id"].as<std::string>();
                        result.sequence = winner[0]["conversation_seq"].as<long long>();
                        result.timestamp = winner[0]["timestamp"].as<long long>();
                        result.targetId = (senderId == m.user1) ? m.user2 : m.user1;
                        trx.reset();
                    } else {
                        result.ok = true;
                        result.serverId = msgId;
                        result.targetId = (senderId == m.user1) ? m.user2 : m.user1;
                        result.sequence = seq;
                        result.timestamp = nowMs;
                        trx.reset();
                    }
                }
            } catch (const std::exception& e) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                LOG_ERROR << "Chat persistence transaction failed: " << e.what();
                try {
                    Json::Value err;
                    err["type"] = "error";
                    err["code"] = "PERSIST_FAILED";
                    err["reason"] = "message could not be stored, please retry";
                    ChatWsController::sendToUser(senderId, err);
                } catch (...) {}
                return;
            } catch (...) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                try {
                    Json::Value err;
                    err["type"] = "error";
                    err["code"] = "PERSIST_FAILED";
                    err["reason"] = "message could not be stored, please retry";
                    ChatWsController::sendToUser(senderId, err);
                } catch (...) {}
                return;
            }
            std::string senderName = senderId;
            std::string senderAvatar;
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (db) {
                    auto sres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", senderId);
                    if (!sres.empty()) {
                        senderName = sres[0]["name"].as<std::string>();
                        senderAvatar = sres[0]["avatar_uri"].as<std::string>();
                    }
                }
            } catch (...) {}
            auto deliverFn = [result, convId, senderId, senderName, senderAvatar, text, mediaUrl, mType, idempotencyKey, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson, locationJson]() {
                if (!result.ok) return;
                Json::Value ack;
                ack["type"] = "msg_ack";
                ack["idempotency_key"] = idempotencyKey;
                ack["server_id"] = result.serverId;
                ack["conversation_seq"] = Json::Int64(result.sequence);
                ack["timestamp"] = Json::Int64(result.timestamp);
                ack["duplicate"] = result.duplicate;
                ChatWsController::sendToUser(senderId, ack);
                Json::Value out;
                out["type"] = "new_message";
                out["conversation_id"] = convId;
                out["conversationId"] = convId;
                out["message"]["id"] = result.serverId;
                out["message"]["sender_id"] = senderId;
                out["message"]["senderId"] = senderId;
                out["message"]["sender_name"] = senderName;
                out["message"]["senderName"] = senderName;
                out["message"]["sender_avatar"] = senderAvatar;
                out["message"]["senderAvatar"] = senderAvatar;
                out["message"]["text"] = text;
                out["message"]["message_type"] = mType;
                out["message"]["messageType"] = mType;
                out["message"]["media_url"] = mediaUrl;
                out["message"]["mediaUrl"] = mediaUrl;
                out["message"]["durationSeconds"] = durationSeconds;
                out["message"]["fileName"] = fileName;
                out["message"]["fileSize"] = Json::Int64(fileSize);
                out["message"]["mimeType"] = mimeType;
                out["message"]["thumbnailUrl"] = thumbnailUrl;
                const std::string blob = locationJson.empty() ? productJson : locationJson;
    // The broadcast frame is built on the event-loop thread, so the two
    // embedded blobs are parsed with a shared reader and without copying them
    // through an istringstream first.
    if (!blob.empty()) {
        auto pv = Json::Value();
        std::string perr;
        static thread_local const Json::CharReaderBuilder kBlobReader = [] {
            Json::CharReaderBuilder b;
            b["collectComments"] = false;
            b["allowComments"] = false;
            return b;
        }();
        std::unique_ptr<Json::CharReader> blobReader(kBlobReader.newCharReader());
        if (blobReader->parse(blob.data(), blob.data() + blob.size(), &pv, &perr) && pv.isObject())
            out["message"]["product"] = pv;
    }
    if (mType == "location" && !locationJson.empty()) {
        auto lv = Json::Value();
        std::string lerr;
        static thread_local const Json::CharReaderBuilder kLocReader = [] {
            Json::CharReaderBuilder b;
            b["collectComments"] = false;
            b["allowComments"] = false;
            return b;
        }();
        std::unique_ptr<Json::CharReader> locReader(kLocReader.newCharReader());
        if (locReader->parse(locationJson.data(), locationJson.data() + locationJson.size(), &lv, &lerr) && lv.isObject())
            out["message"]["location"] = lv;
    }
                out["message"]["conversation_seq"] = Json::Int64(result.sequence);
                out["message"]["created_at"] = Json::Int64(result.timestamp);
                out["message"]["createdAt"] = Json::Int64(result.timestamp);
                const std::string jsonStr = jsonCompact(out);
                if (result.targetId == senderId) {
                    ChatWsController::sendToUser(senderId, jsonStr);
                } else {
                    ChatWsController::sendToUser(result.targetId, jsonStr);
                    ChatWsController::sendToUser(senderId, jsonStr);
                    if (!ChatWsController::isUserConnected(result.targetId)) {
                        const std::string tid = result.targetId;
                        const std::string sid = senderId;
                        const std::string resolvedName = senderName;
                        const std::string resolvedAvatar = senderAvatar;
                        const std::string preview = text.size() > 60
                            ? text.substr(0, ::utils::utf8SafeCut(text, 60)) + "\xe2\x80\xa6"
                            : text;
                        const std::string cid = convId;
                        ::utils::WorkerPools::notificationPool().enqueue(
                            [tid, sid, preview, cid, resolvedName, resolvedAvatar]() {
                                try {
                                    if (!g_fcm) return;
                                    auto db = g_db ? g_db : drogon::app().getDbClient();
                                    if (!db) return;
                                    auto tokRows = db->execSqlSync(
                                        "SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 5",
                                        tid);
                                    if (tokRows.empty()) return;
                                    Json::Value extra;
                                    extra["conversation_id"] = cid;
                                    extra["sender_id"] = sid;
                                    thread_local Json::StreamWriterBuilder ewb; ewb["indentation"] = "";
                                    std::vector<std::string> toks;
                                    toks.reserve(tokRows.size());
                                    for (const auto& row : tokRows) {
                                        const std::string tok = row["token"].as<std::string>();
                                        if (!tok.empty()) toks.push_back(tok);
                                    }
                                    if (toks.empty()) return;
                                    // The sender identity was already resolved
                                    // once for the broadcast frame; reusing it
                                    // removes a second merchants lookup per
                                    // offline message.
                                    std::string sname = resolvedName;
                                    std::string savatar = resolvedAvatar;
                                    if (sname.empty() || sname == sid) {
                                        try {
                                            auto sr = db->execSqlSync(
                                                "SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", sid);
                                            if (!sr.empty()) {
                                                sname = sr[0]["name"].as<std::string>();
                                                savatar = sr[0]["avatar_uri"].as<std::string>();
                                            }
                                        } catch (...) {}
                                    }
                                    if (sname.empty()) sname = "Ghassanstore";
                                    extra["sender_name"] = sname;
                                    extra["sender_avatar"] = savatar;
                                    const std::string ej = Json::writeString(ewb, extra);
                                    g_fcm->sendBatch(toks, sname, preview, "new_message", ej);
                                } catch (...) {}
                            });
                    }
                }
            };
            queueSafe(std::move(deliverFn));
        });
    if (!accepted) {
        Json::Value err;
        err["type"] = "error";
        err["code"] = "SERVER_BUSY";
        err["message"] = "Message queue is temporarily full; please retry.";
        wsConn->send(jsonCompact(err));
    }
}
void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    const auto ctx = wsConn->getContext<WsCtx>();
    if (ctx) {
        const std::string uid = ctx->userId;
        bool removed = false;
        auto& s = shards_[shardIdx(uid)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.conns.find(uid);
        if (it != s.conns.end()) {
            removed = it->second.erase(wsConn) > 0;
            if (it->second.empty()) {
                s.conns.erase(it);
                s.lastSeen.erase(uid);
            }
        }
        if (s.conns.find(uid) == s.conns.end()) {
            s.msgCount.erase(uid);
            s.lastMsgTime.erase(uid);
        }
        if (removed && g_liveConns.load(std::memory_order_relaxed) > 0)
            g_liveConns.fetch_sub(1, std::memory_order_relaxed);
    }
    try { wsConn->clearContext(); } catch (...) {}
}
bool ChatWsController::isUserConnected(const std::string& userId) {
    auto& s = shards_[shardIdx(userId)];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.conns.find(userId);
    if (it == s.conns.end()) return false;
    for (auto& c : it->second) {
        try { if (c && c->connected()) return true; } catch (...) {}
    }
    return false;
}
bool ChatWsController::sendToUser(const std::string& userId, const std::string& rawJson) {
    std::vector<WebSocketConnectionPtr> targets;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.conns.find(userId);
        if (it != s.conns.end() && !it->second.empty()) {
            targets.reserve(it->second.size());
            for (auto& c : it->second) {
                try { if (c && c->connected()) targets.push_back(c); } catch (...) {}
            }
        }
    }
    bool queued = false;
    if (!targets.empty()) {
        auto shared = std::make_shared<std::string>(rawJson);
        try {
            auto loop = drogon::app().getLoop();
            if (loop != nullptr) {
                for (auto& c : targets) {
                    try {
                        loop->queueInLoop([c, shared]() {
                            try {
                                if (c && c->connected()) c->send(*shared);
                            } catch (...) {}
                        });
                        queued = true;
                    } catch (...) {}
                }
            }
        } catch (...) {}
        if (!queued) {
            for (auto& c : targets) {
                try { c->send(*shared); queued = true; } catch (...) {}
            }
        }
    }
    if (wsFanoutEnabled() && !userId.empty() && !rawJson.empty() && rawJson.size() <= 128u * 1024u) {
        try {
            const std::string payload = processInstanceId() + "\t" + userId + "\n" + rawJson;
            ::utils::WorkerPools::chatPool().enqueue([payload]() {
                try { ::utils::RedisCache::instance().publish("ws_fanout", payload); } catch (...) {}
            });
        } catch (...) {}
    }
    return queued;
}
namespace {
void deliverRemoteFanout(const std::string& payload) {
    const auto tabSep = payload.find('\t');
    const auto nlSep = payload.find('\n');
    std::string uid, jsonStr;
    if (tabSep != std::string::npos && nlSep != std::string::npos && tabSep < nlSep) {
        const std::string originId = payload.substr(0, tabSep);
        if (originId == processInstanceId()) return;
        uid = payload.substr(tabSep + 1, nlSep - (tabSep + 1));
        jsonStr = payload.substr(nlSep + 1);
    } else if (nlSep != std::string::npos && nlSep > 0 && nlSep + 1 < payload.size()) {
        uid = payload.substr(0, nlSep);
        jsonStr = payload.substr(nlSep + 1);
    } else {
        return;
    }
    auto json = std::make_shared<std::string>(std::move(jsonStr));
    if (uid.empty() || uid.size() > 128 || json->empty()) return;
    try {
        auto* loop = drogon::app().getLoop();
        if (loop != nullptr) {
            loop->queueInLoop([uid = std::move(uid), json]() {
                try {
                    ChatWsController::sendToUserOnLoop(uid, *json);
                } catch (...) {}
            });
            return;
        }
    } catch (...) {}
}
void startWsFanoutOnce() {
    if (!wsFanoutEnabled()) return;
    static std::once_flag flag;
    std::call_once(flag, [] {
        try {
            std::thread([] {
                try {
                    ::utils::RedisCache::instance().subscribeLoop("ws_fanout",
                        [](const std::string& ch, const std::string& msg) {
                            (void)ch;
                            deliverRemoteFanout(msg);
                        });
                } catch (...) {}
            }).detach();
        } catch (...) {}
    });
}
}
bool ChatWsController::sendToUserOnLoop(const std::string& userId, const std::string& rawJson) {
    std::vector<WebSocketConnectionPtr> targets;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.conns.find(userId);
        if (it == s.conns.end() || it->second.empty()) return false;
        for (auto& c : it->second) {
            try { if (c && c->connected()) targets.push_back(c); } catch (...) {}
        }
        if (targets.empty()) return false;
    }
    bool anySent = false;
    for (auto& c : targets) {
        try { c->send(rawJson); anySent = true; } catch (...) {}
    }
    return anySent;
}
bool ChatWsController::sendToUser(const std::string& userId, const Json::Value& message) {
    return sendToUser(userId, jsonCompact(message));
}
