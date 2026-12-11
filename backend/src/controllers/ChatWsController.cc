#include "ChatWsController.h"
#include <drogon/drogon.h>
#include <drogon/orm/DbClient.h>
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/AuthGuard.h"
#include "../utils/Cache.h"
#include "../utils/TextUtil.h"
#include "../utils/Config.h"
#include "../services/FcmService.h"
#include "../services/AiService.h"
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
#include "../utils/ModerationRunner.h"
#include "../utils/ClientIp.h"
#include "../utils/Governor.h"
#include <future>
#include "../utils/MediaCleanup.h"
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
// Commits via Drogon's async commit and blocks the (worker) thread until
// PostgreSQL confirms, so acks/broadcasts never precede durability
// (same pattern as OrderController/PaymentController). Bounded wait.
bool wsCommitAndWait(std::shared_ptr<drogon::orm::Transaction>& trx) {
    auto done = std::make_shared<std::promise<bool>>();
    trx->setCommitCallback([done](bool ok) {
        try { done->set_value(ok); } catch (...) {}
    });
    trx.reset();
    try {
        auto fut = done->get_future();
        if (fut.wait_for(std::chrono::seconds(10)) != std::future_status::ready) return false;
        return fut.get();
    } catch (...) {
        return false;
    }
}
// Per-IP handshake limiter: token verification (HMAC + payload parse) runs
// on the I/O loop, so unauthenticated handshake floods must be shed by
// source IP before any verification work. Behind nginx, clientAddress
// resolves the real client from the forwarded chain (peer-trusted only).
bool wsHandshakeAllowed(std::string ip) {
    if (ip.empty()) ip = "unknown";
    struct Bucket { std::chrono::steady_clock::time_point at; int count; };
    static std::mutex mtx;
    static std::unordered_map<std::string, Bucket> buckets;
    static std::size_t sweepTicks = 0;
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(mtx);
    if ((++sweepTicks % 64U) == 0U && buckets.size() > 20000) {
        for (auto it = buckets.begin(); it != buckets.end();) {
            if (std::chrono::duration_cast<std::chrono::seconds>(now - it->second.at).count() > 120)
                it = buckets.erase(it);
            else ++it;
        }
    }
    if (buckets.find(ip) == buckets.end() && buckets.size() >= 25000U) {
        for (auto it = buckets.begin(); it != buckets.end();) {
            if (std::chrono::duration_cast<std::chrono::seconds>(now - it->second.at).count() > 120)
                it = buckets.erase(it);
            else ++it;
        }
        if (buckets.size() >= 25000U) return false;
    }
    auto& b = buckets[ip];
    if (b.at.time_since_epoch().count() == 0 ||
        std::chrono::duration_cast<std::chrono::seconds>(now - b.at).count() >= 60) {
        b = {now, 1};
        return true;
    }
    if (b.count >= 60) return false;
    ++b.count;
    return true;
}
void startWsFanoutOnce();
struct ConversationMembers {
    bool valid{false};
    std::string user1;
    std::string user2;
};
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
    trantor::EventLoop* loop{nullptr};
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
        startOnce();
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
            auto pingShared = std::make_shared<std::string>(t.pingStr);
            for (auto& s : t.toPing) {
                if (s.loop) {
                    s.loop->queueInLoop([conn = s.conn, pingShared]() {
                        try { if (conn && conn->connected()) conn->send(*pingShared); } catch (...) {}
                    });
                } else {
                    try { if (s.conn && s.conn->connected()) s.conn->send(t.pingStr); } catch (...) {}
                }
            }
            for (auto& s : t.toClose) {
                if (s.loop) {
                    s.loop->queueInLoop([conn = s.conn]() {
                        try { if (conn && conn->connected()) conn->forceClose(); } catch (...) {}
                    });
                } else {
                    try { if (s.conn && s.conn->connected()) s.conn->forceClose(); } catch (...) {}
                }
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
    if (auto c = ::utils::LruCache::instance().getShared(key)) {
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
struct WsBanWaiter {
    std::function<void(bool)> fn;
    trantor::EventLoop* loop{nullptr};
};
struct WsBanInFlightState {
    std::mutex mutex;
    std::unordered_map<std::string, std::vector<WsBanWaiter>> waiters;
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
void dispatchWsBanWaiters(std::vector<WsBanWaiter> waiters, bool banned) {
    if (waiters.empty()) return;
    // Resume each waiter on ITS connection's loop (captured at enqueue
    // time): resumed frames call wsConn->send/shutdown, which must run on
    // the owning loop, not the main loop.
    for (auto& w : waiters) {
        bool released = false;
        if (w.loop) {
            try {
                w.loop->queueInLoop([fn = std::move(w.fn), banned]() mutable {
                    try { if (fn) fn(banned); } catch (...) {}
                    releaseWsBanWaiters(1);
                });
                released = true;
            } catch (...) {}
        }
        if (!released) {
            // No loop available: fail closed inline, never re-enter message
            // processing from a worker thread with a known-good result.
            try { if (w.fn) w.fn(true); } catch (...) {}
            releaseWsBanWaiters(1);
        }
    }
}
void verifyWsBanAsync(const std::string& userId, std::function<void(bool)> completion) {
    if (userId.empty()) {
        try { if (completion) completion(true); } catch (...) {}
        return;
    }
    bool waiterOverflow = false;
    bool startLookup = false;
    auto* myLoop = trantor::EventLoop::getEventLoopOfCurrentThread();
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
                it->second.push_back(WsBanWaiter{std::move(completion), myLoop});
                ++state.pendingCount;
            }
        } else {
            auto inserted = state.waiters.try_emplace(userId);
            inserted.first->second.push_back(WsBanWaiter{std::move(completion), myLoop});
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
    // Governor ticket intentionally NOT taken here: this is one coalesced
    // lookup shared by many waiters (bounded by kMaxWsBanWaiters* caps and
    // the chatPool queue cap); a per-lookup ticket would misattribute cost.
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
                    bool known = false;
                    const bool parsed = ::utils::parsePgBool(r[0]["is_banned"], known);
                    banned = known ? parsed : true;  // null/malformed fails closed
                    resultKnown = known;
                }
                refreshRedis = resultKnown;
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

        std::vector<WsBanWaiter> waiters;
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
        std::vector<WsBanWaiter> waiters;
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
            for (auto it = sh.users.begin(); it != sh.users.end();) {
                if (it->second.conns.empty())
                    it = sh.users.erase(it);
                else ++it;
            }
        }
    } catch (...) {}
}
bool ChatWsController::checkRateLimit(const std::string& userId){
    // Kept independently of the connection set: the previous per-connection
    // counter was erased on disconnect, so reconnecting reset the limit.
    struct Bucket { std::chrono::steady_clock::time_point at; int count; };
    static std::mutex rlMutex;
    static std::unordered_map<std::string, Bucket> buckets;
    static std::size_t sweepTicks = 0;
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(rlMutex);
    if ((++sweepTicks % 64U) == 0U && buckets.size() > 20000) {
        for (auto it = buckets.begin(); it != buckets.end();) {
            if (std::chrono::duration_cast<std::chrono::seconds>(now - it->second.at).count() > 120)
                it = buckets.erase(it);
            else ++it;
        }
    }
    auto& b = buckets[userId];
    if (b.at.time_since_epoch().count() == 0) { b = {now, 1}; return true; }
    const auto diff = std::chrono::duration_cast<std::chrono::seconds>(now - b.at).count();
    if (diff >= 1) { b = {now, 1}; return true; }
    if (b.count >= 20) return false;
    ++b.count;
    return true;
}
void ChatWsController::startHeartbeatOnce() {
    static std::once_flag flag;
    std::call_once(flag, [] {
        startWsFanoutOnce();
        drogon::app().getLoop()->runEvery(kPingIntervalSec, [] {
            const auto now = std::chrono::steady_clock::now();
            const long long nowSec = std::chrono::duration_cast<std::chrono::seconds>(
                std::chrono::system_clock::now().time_since_epoch()).count();
            const std::string pingStr = "{\"type\":\"ping\"}";
            std::vector<WsSnapshot> toPing;
            std::vector<WsSnapshot> toClose;
            for (auto& sh : shards_) {
                std::lock_guard<std::mutex> lk(sh.mtx);
                for (auto& [uid, ud] : sh.users) {
                    bool idle = (ud.lastSeen.time_since_epoch().count() != 0 &&
                                 std::chrono::duration_cast<std::chrono::seconds>(now - ud.lastSeen).count() > kIdleTimeoutSec);
                    for (auto& c : ud.conns) {
                        if (!c) continue;
                        trantor::EventLoop* connLoop = nullptr;
                        bool tokenExpired = false;
                        try {
                            if (auto ctx = c->getContext<WsCtx>()) {
                                connLoop = ctx->loop;
                                tokenExpired = ctx->tokenExpSec > 0 && nowSec >= ctx->tokenExpSec;
                            }
                        } catch (...) {}
                        if (idle || tokenExpired) toClose.push_back({c, uid, true, connLoop});
                        else toPing.push_back({c, uid, false, connLoop});
                    }
                }
            }
            if (!toPing.empty() || !toClose.empty()) {
                HeartbeatExecutor::instance().submit(std::move(toPing), std::move(toClose), pingStr);
            }
        });
    });
}
void ChatWsController::completeConnection(const WebSocketConnectionPtr& wsConn, const std::string& userId, bool isAnalytics, trantor::EventLoop* connLoop, long long tokenExpSec) {
    if (!wsConn || !wsConn->connected()) return;
    const std::size_t wsMaxConns = maxConnections();
    if (g_liveConns.load(std::memory_order_relaxed) >= wsMaxConns) {
        LOG_WARN << "WS over capacity (limit=" << wsMaxConns << "), rejecting user " << userId;
        try { wsConn->shutdown(); } catch (...) {}
        return;
    }
    auto wsCtx = std::make_shared<WsCtx>();
    wsCtx->userId = userId;
    wsCtx->analytics = isAnalytics;
    wsCtx->tokenExpSec = tokenExpSec;
    wsCtx->loop = connLoop;
    wsConn->setContext(std::move(wsCtx));
    bool overCapacity = false;
    bool userOverCap = false;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        s.users[userId].conns.insert(wsConn);
        const auto now = std::chrono::steady_clock::now();
        s.users[userId].lastSeen = now;
        // Per-user cap: without it one authenticated account could occupy
        // every global slot (wsMaxConns) and starve all other users.
        static constexpr std::size_t kMaxConnsPerUser = 5;
        userOverCap = s.users[userId].conns.size() > kMaxConnsPerUser;
    }
    g_liveConns.fetch_add(1, std::memory_order_relaxed);
    startHeartbeatOnce();
    if (userOverCap) overCapacity = true;
    if (g_liveConns.load(std::memory_order_relaxed) > wsMaxConns) overCapacity = true;
    // The connection may have closed while the ban lookup was in flight; the
    // close callback already ran, so nobody would ever remove this entry.
    if (!wsConn->connected()) overCapacity = true;
    if (overCapacity) {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.users.find(userId);
        if (it != s.users.end()) {
            it->second.conns.erase(wsConn);
            if (it->second.conns.empty()) {
                s.users.erase(it);
            }
        }
        g_liveConns.fetch_sub(1, std::memory_order_relaxed);
        try { wsConn->shutdown(); } catch (...) {}
        return;
    }
    ::utils::JsonBuilder outB;
    outB.beginObj().strField("type", "connected").strField("user_id", userId).endObj();
    wsConn->send(outB.take());
}
void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    // Per-IP handshake budget first: verification below costs HMAC+parse on
    // this I/O loop, so unauthenticated floods are shed by source IP before
    // any of that work runs.
    if (!wsHandshakeAllowed(::utils::clientAddress(req))) {
        try {
            if (wsConn && wsConn->connected()) {
                wsConn->send("{\"type\":\"error\",\"error\":\"rate_limited\"}");
                wsConn->shutdown();
            }
        } catch (...) {}
        return;
    }
    // Header only: a bearer token in the query string ends up in nginx and
    // proxy access logs. Clients that cannot set headers must use a
    // short-lived, single-use ticket instead.
    const std::string auth = req->getHeader("Authorization");
    std::string token;
    if (auth.rfind("Bearer ", 0) == 0) token = auth.substr(7);
    std::string userId;
    // Combined verify+exp (one HMAC+parse): previously verifyAccessToken()
    // here plus tokenExp() below decoded and parsed the same token twice
    // per connect. Semantics identical: ok/userId empty on any failure,
    // expSec bounds the connection lifetime in the heartbeat (0 = unknown).
    ::utils::JwtUtil::AccessVerification verification;
    if (!token.empty() && g_jwt) {
        verification = g_jwt->verifyAccessTokenWithExp(token);
        if (verification.ok) userId = verification.userId;
    }
    if (userId.empty()) {
        // Tell the client WHY (auth failure) before closing: Android maps
        // error=unauthorized to a token refresh + reconnect instead of
        // spinning on a dead token. No close code is available through
        // Drogon's public WebSocketConnection API.
        try {
            if (wsConn && wsConn->connected()) {
                wsConn->send("{\"type\":\"error\",\"error\":\"unauthorized\"}");
                wsConn->shutdown();
            }
        } catch (...) {}
        return;
    }
    // Exp captured by the combined verification above: the heartbeat bounds
    // this connection by the token lifetime instead of living forever on pings.
    const long long tokenExpSec = verification.expSec;
    const bool isAnalytics = req->getPath().find("analytics") != std::string::npos;
    // The connection belongs to this I/O loop. Every later access to the
    // connection object must be posted back to it, never to the main loop.
    trantor::EventLoop* connLoop = trantor::EventLoop::getEventLoopOfCurrentThread();
    bool banKnown = false;
    const bool isBanned = isWsBannedCached(userId, banKnown);
    if (banKnown) {
        if (isBanned) {
            LOG_WARN << "WS rejected banned user " << userId;
            try { wsConn->shutdown(); } catch (...) {}
            return;
        }
        completeConnection(wsConn, userId, isAnalytics, connLoop, tokenExpSec);
        return;
    }
    // GSA-004 FIX: Ban status is not yet in cache.
    // Fail-closed gate: verify ban in DB BEFORE registering connection or sending 'connected'.
    // No Governor ticket: one-shot handshake path already bounded by the
    // per-IP handshake limiter above and the chatPool queue cap.
    const bool accepted = ::utils::WorkerPools::chatPool().enqueue([userId, wsConn, isAnalytics, connLoop, tokenExpSec]() {
        // Shutdowns must run on the connection's own loop. When the owning
        // loop is unknown (no loop captured at handshake), post to the main
        // app loop instead of touching the connection from this worker
        // thread, which races its internal state.
        auto postClose = [wsConn, connLoop](bool force) {
            try {
                trantor::EventLoop* target = connLoop;
                if (!target) { try { target = drogon::app().getLoop(); } catch (...) {} }
                auto doClose = [wsConn, force]() {
                    try {
                        if (wsConn && wsConn->connected()) {
                            if (force) wsConn->forceClose(); else wsConn->shutdown();
                        }
                    } catch (...) {}
                };
                if (target) target->queueInLoop(doClose);
                else doClose();
            } catch (...) {}
        };
        bool banned = true;
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (db) {
                auto r = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", userId);
                if (!r.empty()) {
                    bool known = false;
                    const bool parsed = ::utils::parsePgBool(r[0]["is_banned"], known);
                    banned = known ? parsed : true;  // null/malformed fails closed
                } // A missing merchant row remains banned (fail closed).
            } else {
                throw std::runtime_error("database unavailable");
            }
        } catch (const std::exception& e) {
            LOG_ERROR << "WS ban check failed for " << userId << ": " << e.what();
            postClose(false);
            return;
        } catch (...) {
            postClose(false);
            return;
        }
        try { ::utils::LruCache::instance().put(::utils::banCacheKey(userId), banned ? "1" : "0", 60); } catch (...) {}
        if (banned) {
            LOG_WARN << "WS rejected banned user " << userId;
            postClose(true);
            return;
        }
        if (connLoop) {
            connLoop->queueInLoop([wsConn, userId, isAnalytics, connLoop, tokenExpSec]() {
                completeConnection(wsConn, userId, isAnalytics, connLoop, tokenExpSec);
            });
        } else {
            // No owning loop known: fail closed (posted to the app loop)
            // instead of registering and sending the "connected" frame
            // from this worker thread.
            postClose(false);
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
            if (wsConn && wsConn->connected()) wsConn->send("{\"type\":\"error\",\"error\":\"message_too_large\"}");
        } catch (...) {}
        return;
    }
    auto sendWsError = [&wsConn](const std::string& code) {
        try {
            ::utils::JsonBuilder eb;
            eb.beginObj().strField("type", "error").strField("error", code).endObj();
            if (wsConn && wsConn->connected()) wsConn->send(eb.take());
        } catch (...) {}
    };
    try {
    // The frame is parsed on the WebSocket's event-loop thread with simdjson:
    // no istringstream copy and no jsoncpp tree per frame. The parsed view owns
    // its buffer, so moving `message` into the async ban-check below is safe.
    const auto parsed = ::utils::JsonIn::parse(message);
    if (!parsed) { sendWsError("invalid_json"); return; }
    const ::utils::JsonIn j = *parsed;
    const auto ctx = wsConn->getContext<WsCtx>();
    const std::string senderId = ctx ? ctx->userId : std::string{};
    if (senderId.empty()) { try { if (wsConn && wsConn->connected()) wsConn->forceClose(); } catch (...) {} return; }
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
    // Post follow-up sends to THIS connection's loop (handleNewMessageImpl
    // runs on it), not the main loop: acks for this socket must execute on
    // its owning loop. Fan-out to other users goes through sendToUser,
    // which queues per-connection itself.
    auto* connLoop = trantor::EventLoop::getEventLoopOfCurrentThread();
    auto queueSafe = [connLoop](auto&& fn) {
        try {
            if (connLoop) { connLoop->queueInLoop(std::forward<decltype(fn)>(fn)); return; }
        } catch (...) {}
        fn();
    };
    // Typing member-lookup coalescing: frames arriving before the members
    // cache fills would otherwise each enqueue their own DB query.
    static std::mutex typingPendingMtx;
    static std::unordered_set<std::string> typingPending;
    {
        auto& s = shards_[shardIdx(senderId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        s.users[senderId].lastSeen = std::chrono::steady_clock::now();
    }
    const std::string msgType = j.get("type", "").asString();
    if (ctx && ctx->analytics && msgType != "pong" && msgType != "ping") {
        sendWsError("forbidden");
        return;
    }
    if (msgType == "pong" || msgType == "ping") {
        wsConn->send("{\"type\":\"pong\"}");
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
            ::utils::JsonBuilder tb;
            tb.beginObj().strField("type", "typing").strField("conversation_id", convId).strField("conversationId", convId)
              .strField("user_id", senderId).strField("userId", senderId)
              .boolField("is_typing", isTyping).boolField("isTyping", isTyping).endObj();
            ChatWsController::sendToUser(targetId, tb.take());
        };
        if (members.valid) {
            if (senderId != members.user1 && senderId != members.user2) return;
            sendTyping(senderId == members.user1 ? members.user2 : members.user1);
            return;
        }
        {
            std::lock_guard<std::mutex> lk(typingPendingMtx);
            if (typingPending.count(convId)) return;  // lookup already in flight; drop ephemeral typing frame
            typingPending.insert(convId);
        }
        // No Governor ticket: ephemeral typing fast path, coalesced to one
        // in-flight lookup per conversation (typingPending above) and
        // already charged by the per-frame rate limit at entry.
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [convId, senderId, isTyping, cacheKey, sendTyping, queueSafe]() {
                auto clearPending = [convId]() {
                    std::lock_guard<std::mutex> lk(typingPendingMtx);
                    typingPending.erase(convId);
                };
                try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (!db) { clearPending(); return; }
                    auto rows = db->execSqlSync(
                        "SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
                    ConversationMembers m;
                    if (!parseMembers(rows, m)) { clearPending(); return; }
                    ::utils::LruCache::instance().put(cacheKey, m.user1 + "|" + m.user2, 60);
                    clearPending();
                    if (senderId != m.user1 && senderId != m.user2) return;
                    const std::string targetId = senderId == m.user1 ? m.user2 : m.user1;
                    queueSafe([targetId, sendTyping]() {
                        sendTyping(targetId);
                    });
                } catch (const std::exception& e) {
                    clearPending();
                    LOG_WARN << "Typing member lookup failed: " << e.what();
                } catch (...) {
                    clearPending();
                }
            });
        if (!accepted) {
            std::lock_guard<std::mutex> lk(typingPendingMtx);
            typingPending.erase(convId);
            return;
        }
        return;
    }
    if (msgType == "subscribe" || msgType == "unsubscribe" || msgType == "mark_read") {
        const std::string requestedConv = j.get("conversationId", j.get("conversation_id", "")).asString();
        if (requestedConv.empty() || requestedConv.size() > 128) return;
        // No Governor ticket: subscribe/mark_read control frames are charged
        // by the per-frame rate limit at entry and bounded by the chatPool
        // queue cap; the ack path already fails closed on saturation.
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [requestedConv, senderId, msgType, wsConn, queueSafe]() {
                bool allowed = false;
                auto sendAck = [&]() {
                    queueSafe([wsConn, senderId, msgType, allowed]() {
                        ::utils::JsonBuilder outB;
                        outB.beginObj().strField("type", msgType + "_ack").boolField("ok", allowed);
                        if (!allowed) outB.strField("error", "forbidden");
                        outB.endObj();
                        ChatWsController::sendToUser(senderId, outB.take());
                    });
                };
                try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (!db) { sendAck(); return; }
                    auto rows = db->execSqlSync(
                        "SELECT user1_id,user2_id,last_seq FROM conversations WHERE id=$1", requestedConv);
                    if (rows.empty()) { sendAck(); return; }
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
                    sendAck();
                    return;
                }
                sendAck();
            });
        if (!accepted) {
            ::utils::JsonBuilder outB;
            outB.beginObj().strField("type", msgType + "_ack").boolField("ok", false).strField("error", "forbidden").endObj();
            ChatWsController::sendToUser(senderId, outB.take());
            return;
        }
        return;
    }
    if (msgType == "signal") {
        std::string targetId = j.get("targetUserId", "").asString();
        if (targetId.empty()) targetId = j.get("target_user_id", "").asString();
        const std::string signalType = j.get("signalType", "").asString();
        const std::string roomName = j.get("roomName", "").asString();
        long long callId = ::utils::asInt64Clamped(::utils::firstOf(j, "callId", "call_id"), 0, 0, 9223372036854775807LL);
        if (targetId.empty() || targetId == senderId || targetId.size() > 128 || signalType.empty() || signalType.size() > 64 ||
            roomName.size() > 128 || callId <= 0) return;
        std::string payloadJson = "{}";
        if (j.isMember("payload")) {
            if (!j["payload"].isObject()) return;
            payloadJson = j["payload"].toJsonString();
        }
        if (payloadJson.size() > 65536) return;
        // No Governor ticket: signaling fast path; per-frame rate limit at
        // entry applies and a saturated queue simply drops the signal.
        const bool accepted = ::utils::WorkerPools::chatPool().enqueue(
            [senderId, targetId, signalType, roomName, callId, payloadJson, callType = j.get("callType", "").asString()]() {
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
                    std::string fromName;
                    try {
                        auto nm = db->execSqlSync("SELECT COALESCE(name,'') AS name FROM merchants WHERE id=$1 LIMIT 1", senderId);
                        if (!nm.empty() && !nm[0]["name"].isNull()) fromName = nm[0]["name"].as<std::string>();
                    } catch (...) {}
                    ::utils::JsonBuilder outB;
                    outB.beginObj().strField("type", "signal").strField("fromUserId", senderId).strField("fromUserName", fromName)
                        .strField("signalType", signalType).rawField("payload", payloadJson)
                        .strField("callType", expectedType).strField("roomName", channel)
                        .intField("callId", callId).endObj();
                    ChatWsController::sendToUser(targetId, outB.take());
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
    const int durationSeconds = ::utils::asIntClamped(::utils::firstOf(j, "durationSeconds", "duration_seconds"), 0, 0, 86400);
    const std::string fileName = j.get("fileName", j.get("file_name", "")).asString();
    bool fileSizeOk = true;
    const int64_t fileSize = ::utils::asInt64Exact(::utils::firstOf(j, "fileSize", "file_size"), 0, 0, 16777216, fileSizeOk);
    if (!fileSizeOk) { sendWsError("file_too_large"); return; }
    const std::string mimeType = j.get("mimeType", j.get("mime_type", "")).asString();
    const std::string thumbnailUrl = j.get("thumbnailUrl", j.get("thumbnail_url", "")).asString();
    const std::string productJson = j.isMember("product") && j["product"].isObject() ? j["product"].toJsonString() : std::string{};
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
        const auto& src = j.isMember("location") && j["location"].isObject() ? j["location"] : j;
        double lat = 0, lng = 0;
        std::string address, name;
        // Coordinates must be present AND numeric: a missing/non-numeric
        // lat/lng used to fall through the try/catch as 0,0 (valid range)
        // and broadcast a location in the Gulf of Guinea.
        bool coordsOk = false;
        try {
            const auto latV = src.isMember("lat") ? src.get("lat") : src.get("latitude");
            const auto lngV = src.isMember("lng") ? src.get("lng") : src.get("longitude");
            coordsOk = latV.isNumeric() && lngV.isNumeric();
            if (coordsOk) {
                lat = latV.asDouble();
                lng = lngV.asDouble();
            }
            address = src.get("address", "").asStringSafe();
            name = src.get("name", "").asStringSafe();
        } catch (...) { coordsOk = false; }
        if (!coordsOk || !(lat >= -90.0 && lat <= 90.0) || !(lng >= -180.0 && lng <= 180.0) || (address.empty() && name.empty())) {
            sendWsError("invalid_location");
            return;
        }
        if (address.size() > 1600) address.resize(::utils::utf8SafeCut(address, 1600));
        if (name.size() > 480) name.resize(::utils::utf8SafeCut(name, 480));
        ::utils::JsonBuilder locB;
        locB.beginObj().numField("lat", lat).numField("lng", lng).strField("address", address).strField("name", name).endObj();
        locationJson = locB.take();
    }
    std::string idempotencyKey = j.get("idempotency_key", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = j.get("idempotencyKey", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = drogon::utils::getUuid();
    if (idempotencyKey.size() > 128) { sendWsError("invalid_idempotency_key"); return; }
    const std::string msgId = drogon::utils::getUuid();
    const int64_t nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    auto persistTask = [convId, senderId, text, mediaUrl, mType, idempotencyKey, msgId, nowMs, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson, locationJson, queueSafe]() {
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
            auto sendPersistFailed = [senderId]() {
                try {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "PERSIST_FAILED").strField("reason", "message could not be stored, please retry").endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                } catch (...) {}
            };
            // Durably commit BEFORE any ack/broadcast below: trx.reset()
            // commits asynchronously, so the old code could ack and fan out
            // a message whose commit PostgreSQL then rejected.
            auto confirmCommit = [&trx]() { return wsCommitAndWait(trx); };
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;
                // Private attachments must be uploads owned by the sender;
                // public URLs must pass the public-media allowlist (an
                // arbitrary external URL must never be stored/broadcast).
                const bool mediaUrlOk = mediaUrl.empty() || ::utils::MediaCleanup::isPrivateMediaUrl(mediaUrl) ||
                                        ::utils::MediaCleanup::isAllowedPublicMediaReference(mediaUrl, false);
                const bool thumbOk = thumbnailUrl.empty() || ::utils::MediaCleanup::isPrivateMediaUrl(thumbnailUrl) ||
                                     ::utils::MediaCleanup::isAllowedPublicMediaReference(thumbnailUrl, false);
                if (!mediaUrlOk || !thumbOk ||
                    !::utils::MediaCleanup::ownsPrivateMedia(db, senderId, mediaUrl) ||
                    !::utils::MediaCleanup::ownsPrivateMedia(db, senderId, thumbnailUrl)) {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "INVALID_MEDIA").endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                    return;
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
                            ::utils::JsonBuilder colErrB;
                            colErrB.beginObj().strField("type", "error").strField("code", "IDEMPOTENCY_COLLISION").strField("idempotency_key", idempotencyKey).endObj();
                            ChatWsController::sendToUser(senderId, colErrB.take());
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
                    if (!confirmCommit()) { sendPersistFailed(); return; }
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
                        if (!confirmCommit()) { sendPersistFailed(); return; }
                    } else {
                        result.ok = true;
                        result.serverId = msgId;
                        result.targetId = (senderId == m.user1) ? m.user2 : m.user1;
                        result.sequence = seq;
                        result.timestamp = nowMs;
                        if (!confirmCommit()) { sendPersistFailed(); return; }
                    }
                }
            } catch (const std::exception& e) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                LOG_ERROR << "Chat persistence transaction failed: " << e.what();
                try {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "PERSIST_FAILED").strField("reason", "message could not be stored, please retry").endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                } catch (...) {}
                return;
            } catch (...) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                try {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "PERSIST_FAILED").strField("reason", "message could not be stored, please retry").endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                } catch (...) {}
                return;
            }
            std::string senderName = senderId;
            std::string senderAvatar;
            // Short-TTL sender cache: name/avatar change rarely, and this
            // lookup otherwise costs a DB round-trip per message. 60 s TTL
            // bounds staleness after a profile edit.
            {
                bool cacheHit = false;
                try {
                    if (auto cached = ::utils::LruCache::instance().getShared("ws:sender:" + senderId)) {
                        if (const auto doc = ::utils::JsonIn::parse(*cached); doc && doc->isObject()) {
                            senderName = doc->get("name", "").asStringSafe();
                            senderAvatar = doc->get("avatar", "").asStringSafe();
                            if (senderName.empty()) senderName = senderId;
                            cacheHit = true;
                        }
                    }
                } catch (...) {}
                if (!cacheHit) try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (db) {
                        auto sres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", senderId);
                        if (!sres.empty()) {
                            senderName = sres[0]["name"].as<std::string>();
                            senderAvatar = sres[0]["avatar_uri"].as<std::string>();
                            try {
                                ::utils::JsonBuilder cb2;
                                cb2.beginObj().strField("name", senderName).strField("avatar", senderAvatar).endObj();
                                ::utils::LruCache::instance().put("ws:sender:" + senderId, cb2.take(), 60);
                            } catch (...) {}
                        }
                    }
                } catch (...) {}
            }
            auto deliverFn = [result, convId, senderId, senderName, senderAvatar, text, mediaUrl, mType, idempotencyKey, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson, locationJson]() {
                if (!result.ok) return;
                ::utils::JsonBuilder ackB;
                ackB.beginObj().strField("type", "msg_ack").strField("idempotency_key", idempotencyKey).strField("server_id", result.serverId)
                    .intField("conversation_seq", result.sequence).intField("timestamp", result.timestamp).boolField("duplicate", result.duplicate).endObj();
                ChatWsController::sendToUser(senderId, ackB.take());
                // Duplicate (idempotent retry): the original broadcast/FCM
                // already happened for this message. Sending new_message
                // again would double-deliver to the peer and duplicate the
                // offline push.
                if (result.duplicate) return;
                ::utils::JsonBuilder out;
                out.beginObj().strField("type", "new_message").strField("conversation_id", convId).strField("conversationId", convId)
                   .key("message").beginObj().strField("id", result.serverId).strField("sender_id", senderId).strField("senderId", senderId)
                   .strField("sender_name", senderName).strField("senderName", senderName)
                   .strField("sender_avatar", senderAvatar).strField("senderAvatar", senderAvatar)
                   .strField("text", text).strField("message_type", mType).strField("messageType", mType)
                   .strField("media_url", mediaUrl).strField("mediaUrl", mediaUrl)
                   .intField("durationSeconds", durationSeconds).strField("fileName", fileName)
                   .intField("fileSize", fileSize).strField("mimeType", mimeType).strField("thumbnailUrl", thumbnailUrl);
                const std::string blob = locationJson.empty() ? productJson : locationJson;
    // The broadcast frame is built on the event-loop thread; the two embedded
    // blobs are validated with simdjson and embedded raw when objects.
    if (!blob.empty()) {
        const auto blobDoc = ::utils::JsonIn::parse(blob);
        if (blobDoc && blobDoc->isObject()) {
            // Location payloads go ONLY under "location" (also emitting
            // them under "product" made Android fabricate a product card).
            if (mType == "location") out.rawField("location", blob);
            else out.rawField("product", blob);
        }
    }
                out.intField("conversation_seq", result.sequence)
                   .intField("created_at", result.timestamp).intField("createdAt", result.timestamp)
                   .endObj().endObj();
                const std::string jsonStr = out.take();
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
                        // No Governor ticket: best-effort offline push on the
                        // dedicated notification pool (queue drop is a lost
                        // push, never a lost message — it is already stored).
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
                                    ::utils::JsonBuilder extraB;
                                    extraB.beginObj().strField("conversation_id", cid).strField("sender_id", sid);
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
                                    extraB.strField("sender_name", sname).strField("sender_avatar", savatar).endObj();
                                    const std::string ej = extraB.take();
                                    g_fcm->sendBatch(toks, sname, preview, "new_message", ej);
                                } catch (...) {}
                            });
                    }
                }
            };
            queueSafe(std::move(deliverFn));
        };
    // FIX #1: Non-blocking asynchronous moderation.
    // Moderation runs on moderationPool without blocking chatPool's 2 threads.
    // Once verified safe, ONLY the fast DB transaction is enqueued to chatPool.
    const std::string modText = !text.empty() ? text : fileName;
    if (!modText.empty() && !g_ai) {
        // No AiService constructed: fail closed like a provider failure
        // (mirrors Social comments / REST chat), unless permissive mode is on.
        if (!::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY")) {
            ::utils::JsonBuilder errB;
            errB.beginObj().strField("type", "error").strField("code", "MODERATION_UNAVAILABLE").strField("reason", "Message moderation temporarily unavailable; please retry shortly").endObj();
            ChatWsController::sendToUser(senderId, errB.take());
            return;
        }
        // Governor admission for the persist path (Heavy, mirroring the REST
        // chat send): the ticket is held by the queued wrapper until the
        // persistence task completes; refusal answers SERVER_BUSY like a
        // full queue instead of enqueueing unbounded work.
        auto admission = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
        const bool accepted = admission->admitted() &&
            ::utils::WorkerPools::chatPool().enqueue([task = std::move(persistTask), admission]() mutable { task(); });
        if (!accepted) {
            ::utils::JsonBuilder errB;
            errB.beginObj().strField("type", "error").strField("code", "SERVER_BUSY").strField("message", "Message queue is temporarily full; please retry.").endObj();
            wsConn->send(errB.take());
        }
        return;
    }
    if (g_ai && !modText.empty()) {
        // Shared per-user moderation budget with the REST path ("chat:mod:",
        // 30/min, ConversationController). IO-thread-safe local counter only:
        // a Redis round-trip must never run on the WS connection loop. Each
        // moderated frame spends provider quota, so gate BEFORE the call.
        {
            long long modHits = 0;
            if (!::utils::RedisCache::instance().incrLocalWithTtl("chat:mod:" + senderId, 60, modHits) || modHits > 30) {
                sendWsError("rate_limited");
                return;
            }
        }
        ::utils::moderateOnPoolAsync(
            "رسالة", "", modText, "ar", 4,
            [senderId, persistTask = std::move(persistTask)](services::ModerationResult mod) {
                if (mod.providerFailed) {
                    if (!::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY")) {
                        ::utils::JsonBuilder errB;
                        errB.beginObj().strField("type", "error").strField("code", "MODERATION_UNAVAILABLE").strField("reason", "Message moderation temporarily unavailable; please retry shortly").endObj();
                        ChatWsController::sendToUser(senderId, errB.take());
                        return;
                    }
                } else if (!mod.isSafe) {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "CONTENT_POLICY_VIOLATION").strField("reason", mod.reason.empty() ? "message violated community safety guidelines" : mod.reason).endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                    return;
                }
                auto admission = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
                const bool accepted = admission->admitted() &&
                    ::utils::WorkerPools::chatPool().enqueue([task = std::move(persistTask), admission]() mutable { task(); });
                if (!accepted) {
                    ::utils::JsonBuilder errB;
                    errB.beginObj().strField("type", "error").strField("code", "SERVER_BUSY").strField("message", "Message queue is temporarily full; please retry.").endObj();
                    ChatWsController::sendToUser(senderId, errB.take());
                }
            });
        // moderateOnPoolAsync guarantees exactly one callback invocation
        // (inline on saturation/null provider); no second handling here.
    } else {
        auto admission = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
        const bool accepted = admission->admitted() &&
            ::utils::WorkerPools::chatPool().enqueue([task = std::move(persistTask), admission]() mutable { task(); });
        if (!accepted) {
            ::utils::JsonBuilder errB;
            errB.beginObj().strField("type", "error").strField("code", "SERVER_BUSY").strField("message", "Message queue is temporarily full; please retry.").endObj();
            wsConn->send(errB.take());
        }
    }
    } catch (const ::utils::JsonInTypeError&) {
        sendWsError("invalid_json");
    } catch (const std::exception& e) {
        LOG_WARN << "WS handleNewMessageImpl error: " << e.what();
        sendWsError("invalid_message");
    } catch (...) {
        sendWsError("invalid_message");
    }
}
void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    const auto ctx = wsConn->getContext<WsCtx>();
    if (ctx) {
        const std::string uid = ctx->userId;
        bool removed = false;
        auto& s = shards_[shardIdx(uid)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.users.find(uid);
        if (it != s.users.end()) {
            removed = it->second.conns.erase(wsConn) > 0;
            if (it->second.conns.empty()) {
                s.users.erase(it);
            }
        }
        if (removed && g_liveConns.load(std::memory_order_relaxed) > 0)
            g_liveConns.fetch_sub(1, std::memory_order_relaxed);
    }
    try { wsConn->clearContext(); } catch (...) {}
}
bool ChatWsController::isUserConnected(const std::string& userId) {
    auto& s = shards_[shardIdx(userId)];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.users.find(userId);
    if (it == s.users.end()) return false;
    for (auto& c : it->second.conns) {
        try { if (c && c->connected()) return true; } catch (...) {}
    }
    return false;
}
bool ChatWsController::sendToUser(const std::string& userId, const std::string& rawJson) {
    return sendToUserImpl(userId, rawJson, true);
}
bool ChatWsController::sendToUserLocal(const std::string& userId, const std::string& rawJson) {
    return sendToUserImpl(userId, rawJson, false);
}
bool ChatWsController::sendToUserImpl(const std::string& userId, const std::string& rawJson, bool publishRemote) {
    std::vector<WebSocketConnectionPtr> targets;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.users.find(userId);
        if (it != s.users.end() && !it->second.conns.empty()) {
            targets.reserve(it->second.conns.size());
            for (auto& c : it->second.conns) {
                try { if (c && c->connected()) targets.push_back(c); } catch (...) {}
            }
        }
    }
    bool queued = false;
    if (!targets.empty()) {
        auto shared = std::make_shared<std::string>(rawJson);
        for (auto& c : targets) {
            // Post to the connection's OWN loop (stored in WsCtx at
            // registration), never to the main loop: sending from another
            // thread races the connection's internal state.
            trantor::EventLoop* loop = nullptr;
            // Own the context in the queued closure: a raw WsCtx* dangled
            // once the connection closed (clearContext) before the loop ran
            // the send, making the queuedBytes accounting a use-after-free.
            std::shared_ptr<WsCtx> wctx;
            try {
                if (auto ctx = c->getContext<WsCtx>()) { loop = ctx->loop; wctx = ctx; }
            } catch (...) {}
            if (loop) {
                // Per-connection backpressure: a slow/stuck consumer must not
                // accumulate unbounded queued closures on its loop.
                constexpr std::size_t kMaxQueuedBytesPerConn = 256 * 1024;
                if (wctx && wctx->queuedBytes.load(std::memory_order_relaxed) + shared->size() > kMaxQueuedBytesPerConn) {
                    LOG_WARN << "WS send dropped (connection backpressure) user=" << userId << " bytes=" << shared->size();
                    continue;
                }
                if (wctx) wctx->queuedBytes.fetch_add(shared->size(), std::memory_order_relaxed);
                loop->queueInLoop([c, shared, wctx]() {
                    try {
                        if (c && c->connected()) c->send(*shared);
                    } catch (...) {}
                    if (wctx) wctx->queuedBytes.fetch_sub(shared->size(), std::memory_order_relaxed);
                });
                queued = true;
            } else {
                try { c->send(*shared); queued = true; } catch (...) {}
            }
        }
    }
    if (publishRemote && wsFanoutEnabled() && !userId.empty() && !rawJson.empty() && rawJson.size() <= 128u * 1024u) {
        try {
            const std::string payload = processInstanceId() + "\t" + userId + "\n" + rawJson;
            // No Governor ticket: best-effort Redis fan-out publish; a
            // saturated queue drops the cross-replica copy (logged below),
            // local delivery already happened.
            if (!::utils::WorkerPools::chatPool().enqueue([payload]() {
                    try { ::utils::RedisCache::instance().publish("ws_fanout", payload); } catch (...) {}
                })) {
                LOG_WARN << "WS Redis fan-out dropped (chatPool saturated) user=" << userId;
            }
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
        // Local-only delivery: re-publishing would ping-pong the frame
        // between instances forever (A->B->A->...).
        ChatWsController::sendToUserLocal(uid, *json);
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
