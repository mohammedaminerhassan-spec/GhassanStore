#include "CallController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "ChatWsController.h"
#include "../services/FcmService.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/WorkerPools.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include <algorithm>
#include <chrono>
#include <mutex>
#include <random>
#include <unordered_map>
#include <vector>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
class CallInitiateLimiter {
public:
    bool allow(const std::string& caller) {
        using Clock = std::chrono::steady_clock;
        const auto now = Clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        // Sweeping 20k entries on every call once the map grows is O(N)
        // work on the hot path. Sweep periodically; the hard map cap below
        // still bounds memory when the caller population is highly diverse.
        if (calls_.size() > 20000 && (++sweepTicks_ % 64U == 0U)) {
            for (auto it = calls_.begin(); it != calls_.end();) {
                auto& v = it->second;
                v.erase(std::remove_if(v.begin(), v.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), v.end());
                if (v.empty()) it = calls_.erase(it);
                else ++it;
            }
        }
        // Bound attacker-controlled cardinality as well as per-caller rate.
        // A large burst of distinct authenticated IDs can otherwise grow this
        // map indefinitely while every entry is still within the 60-second window.
        constexpr std::size_t kMaxTrackedCallers = 25000;
        if (calls_.find(caller) == calls_.end() && calls_.size() >= kMaxTrackedCallers)
            return false;
        // Keep this fallback limiter's key cardinality bounded even when
        // callers are high-cardinality. The periodic sweep above frees stale
        // keys; while the map is full, reject new callers rather than growing
        // memory without limit.
        constexpr std::size_t kMaxLocalCallers = 25000;
        if (calls_.find(caller) == calls_.end() && calls_.size() >= kMaxLocalCallers)
            return false;
        auto& vec = calls_[caller];
        vec.erase(std::remove_if(vec.begin(), vec.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), vec.end());
        if (vec.size() >= 10) return false;
        vec.push_back(now);
        return true;
    }
private:
    std::mutex mtx_;
    std::size_t sweepTicks_{0};
    std::unordered_map<std::string, std::vector<std::chrono::steady_clock::time_point>> calls_;
} callInitiateLimiter;
static std::atomic<int> s_activeRingingCalls{0};
static std::atomic<bool> s_ringingCountInitialized{false};
}
void CallController::expireStaleRingingCalls() noexcept {
    // The first sweep after restart must expire persisted ringing calls and rebuild
    // the counter. Later empty sweeps can skip a DB round-trip and let Neon sleep.
    if (s_ringingCountInitialized.load(std::memory_order_relaxed) &&
        s_activeRingingCalls.load(std::memory_order_relaxed) <= 0) return;
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return;
        auto stale = db->execSqlSync(
            "UPDATE calls SET status='missed' "
            "WHERE status='ringing' AND ring_expires_at IS NOT NULL AND ring_expires_at < NOW() "
            "RETURNING id, caller_id, callee_id"
        );
        for (auto& row : stale) {
            long long callId = 0;
            std::string callerId, calleeId;
            try { callId = row["id"].as<long long>(); } catch (...) {}
            try { callerId = row["caller_id"].as<std::string>(); } catch (...) {}
            try { calleeId = row["callee_id"].as<std::string>(); } catch (...) {}
            Json::Value ws;
            ws["type"] = "call_missed";
            ws["call_id"] = Json::Int64(callId);
            if (!callerId.empty()) ChatWsController::sendToUser(callerId, ws);
            if (!calleeId.empty() && calleeId != callerId)
                ChatWsController::sendToUser(calleeId, ws);
            LOG_INFO << "call_missed: expired call id=" << callId;
        }
        if (!stale.empty() && s_ringingCountInitialized.load(std::memory_order_relaxed)) {
            int current = s_activeRingingCalls.load(std::memory_order_relaxed);
            while (current > 0) {
                const int next = std::max(0, current - static_cast<int>(stale.size()));
                if (s_activeRingingCalls.compare_exchange_weak(current, next,
                        std::memory_order_relaxed, std::memory_order_relaxed)) break;
            }
        }
        if (!s_ringingCountInitialized.load(std::memory_order_relaxed)) {
            try {
                auto active = db->execSqlSync(
                    "SELECT COUNT(*) AS active_count FROM calls WHERE status='ringing' "
                    "AND ring_expires_at IS NOT NULL AND ring_expires_at > NOW()");
                if (!active.empty()) {
                    s_activeRingingCalls.store(active[0]["active_count"].as<int>(), std::memory_order_relaxed);
                    s_ringingCountInitialized.store(true, std::memory_order_relaxed);
                }
            } catch (...) {}
        }
    } catch (...) {}
}
void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void CallController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string calleeId = j?(*j).get("callee_id","").asString():"";
    if (calleeId.empty() && j) {
        if ((*j).isMember("calleeId")) calleeId = (*j)["calleeId"].asString();
        else if ((*j).isMember("callee_id") && (*j)["callee_id"].isInt64()) calleeId = std::to_string((*j)["callee_id"].asInt64());
    }
    if (calleeId.empty()) calleeId = req->getParameter("callee_id");
    std::string callType = j?(*j).get("call_type","").asString():"";
    if (callType.empty() && j && (*j).isMember("callType")) callType = (*j)["callType"].asString();
    if (callType.empty()) callType="voice";
    if (callType!="voice" && callType!="video") {
        Json::Value err; err["error"]="invalid call_type";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string auth = req->getHeader("Authorization");
    std::string callerId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) {
        callerId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (callerId.empty()) {
        Json::Value err; err["error"]="unauthorized";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(callerId)) { cb(::utils::accountSuspendedResponse()); return; }
    // NOTE: the stale-call sweep is NOT run here. It is an UPDATE ...
    // RETURNING over the whole `calls` table and it is already scheduled
    // every 30 seconds (see main.cc). Running it on every call-initiate
    // request doubled the write load on `calls` and added a full UPDATE
    // round-trip to the critical path of every single call.
    if (!callInitiateLimiter.allow(callerId)) {
        Json::Value err; err["error"]="too_many_calls";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    if (calleeId.empty() || calleeId==callerId) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (calleeId.size() > 128) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value err; err["error"]="database_unavailable"; auto r=::utils::jsonResponse(err); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT id FROM merchants WHERE id=$1 AND is_banned=false", calleeId);
        if (chk.empty()) { Json::Value err; err["error"]="callee not found"; auto r=::utils::jsonResponse(err); r->setStatusCode(k404NotFound); cb(r); return; }
        auto callerChk = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", callerId);
        if (callerChk.empty()) { Json::Value err; err["error"]="forbidden"; auto r=::utils::jsonResponse(err); r->setStatusCode(k403Forbidden); cb(r); return; }
        std::string channel = "call_" + drogon::utils::getUuid();
        auto res = db->execSqlSync(
            "INSERT INTO calls (channel,caller_id,callee_id,call_type,status,ring_expires_at) "
            "VALUES ($1,$2,$3,$4,'ringing', NOW() + INTERVAL '60 seconds') RETURNING id",
            channel, callerId, calleeId, callType);
        long long callId = res[0]["id"].as<long long>();
        s_activeRingingCalls.fetch_add(1, std::memory_order_relaxed);
        std::vector<std::string> tokens;
        try {
            auto tr = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", calleeId);
            for (auto &row : tr) {
                std::string t = row["token"].as<std::string>();
                if (!t.empty()) tokens.push_back(t);
            }
        } catch (...) {}
        std::string callerName = "Caller";
        std::string avatar = "";
        try {
            auto uRes = db->execSqlSync("SELECT name,avatar_uri FROM merchants WHERE id=$1", callerId);
            if (!uRes.empty()) {
                callerName = uRes[0]["name"].as<std::string>();
                try { avatar = uRes[0]["avatar_uri"].as<std::string>(); } catch (...) {}
            }
        } catch (...) {}
        if (!tokens.empty() && g_fcm) {
            long long cid = callId;
            std::string ch = channel, ct = callType, cn = callerName, av = avatar, crid = callerId;
            for (const auto& tok : tokens) {
                const auto sendTask = [tok, cid, ch, ct, cn, av, crid] {
                    bool sent = false;
                    // A single attempt: the push is a best-effort notification
                    // and the callee is also reached over the WebSocket. The
                    // previous 3-attempt loop slept up to 450 ms per token
                    // (4.5 s for ten tokens) inside a worker thread.
                    try {
                        sent = g_fcm->sendCallIncoming(tok, cid, ch, ct, crid, cn, av);
                    } catch (...) {}
                    if (!sent) {
                        LOG_WARN << "call_push: failed to deliver push notification for callId=" << cid;
                    }
                };
                if (!::utils::WorkerPools::notificationPool().enqueue(sendTask)) {
                    // Never fall back to the critical pool: that pool serves
                    // order creation, payments and product writes, and
                    // starving it because the notification pool is saturated
                    // turns a push backlog into a transaction outage.
                    LOG_WARN << "call_push: notificationPool full, dropping push notification for callId=" << cid;
                }
            }
        }
        {
            Json::Value ws;
            ws["type"]="call_incoming";
            ws["call_id"]=Json::Int64(callId);
            ws["channel"]=channel;
            ws["call_type"]=callType;
            ws["actor_id"]=callerId;
            ws["actor_name"]=callerName;
            ws["actor_avatar"]=avatar;
            ChatWsController::sendToUser(calleeId, ws);
        }
        Json::Value out;
        out["call"]["id"]=Json::Int64(callId);
        out["call"]["channel"]=channel;
        out["call"]["call_type"]=callType;
        out["call"]["caller_id"]=callerId;
        out["call"]["callee_id"]=calleeId;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req, id](auto&& workerCb) {
            this->respondBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void CallController::respondBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    auto j = req->getJsonObject();
    std::string action = j?(*j).get("action","accept").asString():"accept";
    if (action.empty() && j && (*j).isMember("status")) action = (*j)["status"].asString();
    if (action != "accept" && action != "decline") {
        Json::Value e; e["error"]="invalid action (must be 'accept' or 'decline')";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    long long callId = 0;
    try {
        callId = std::stoll(id);
    } catch (...) {
        Json::Value e; e["error"]="invalid_call_id"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, channel FROM calls WHERE id=$1::bigint", std::to_string(callId));
        if (chk.empty()) {
            Json::Value e; e["error"]="call_not_found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["callee_id"].as<std::string>() != userId) {
            Json::Value e; e["error"]="forbidden"; auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        std::string status = (action=="accept" ? "accepted" : "declined");
        auto changed = action == "accept"
            ? db->execSqlSync("UPDATE calls SET status='accepted', accepted_at=COALESCE(accepted_at,NOW()) WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId)
            : db->execSqlSync("UPDATE calls SET status='declined' WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId);
        if (changed.empty()) { Json::Value e; e["error"]="call_not_ringing"; auto r=::utils::jsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }
        if (s_activeRingingCalls.load(std::memory_order_relaxed) > 0) s_activeRingingCalls.fetch_sub(1, std::memory_order_relaxed);
        std::string callerId = chk[0]["caller_id"].as<std::string>();
        std::string ch = chk[0]["channel"].as<std::string>();
        Json::Value ws;
        ws["type"] = (action=="accept") ? "call_accepted" : "call_declined";
        ws["call_id"] = Json::Int64(callId);
        ws["channel"] = ch;
        ChatWsController::sendToUser(callerId, ws);
        Json::Value out; out["message"]=status;
        out["status"]=status;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req, id](auto&& workerCb) {
            this->endBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void CallController::endBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        long long cid = 0; try { cid = std::stoll(id); } catch(...) { Json::Value e; e["error"]="invalid id"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, status FROM calls WHERE id=$1::bigint", std::to_string(cid));
        if (chk.empty()) { Json::Value e; e["error"]="not found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["caller_id"].as<std::string>() != userId && chk[0]["callee_id"].as<std::string>() != userId) { Json::Value e; e["error"]="forbidden"; auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        auto changed = db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW(), duration_seconds=CASE WHEN accepted_at IS NOT NULL THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW()-accepted_at))::INTEGER) ELSE NULL END WHERE id=$1::bigint AND status IN ('ringing','accepted') RETURNING id", std::to_string(cid));
        if (changed.empty()) { Json::Value e; e["error"]="call_already_ended"; auto r=::utils::jsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }
        if (chk[0]["status"].as<std::string>() == "ringing" &&
            s_activeRingingCalls.load(std::memory_order_relaxed) > 0) {
            s_activeRingingCalls.fetch_sub(1, std::memory_order_relaxed);
        }
        {
            std::string callerId = chk[0]["caller_id"].as<std::string>();
            std::string calleeId = chk[0]["callee_id"].as<std::string>();
            Json::Value ws;
            ws["type"]="call_ended";
            ws["call_id"]=Json::Int64(cid);
            ChatWsController::sendToUser(callerId, ws);
            if (calleeId != callerId) ChatWsController::sendToUser(calleeId, ws);
        }
        Json::Value out; out["message"]="ended";
        out["status"]="ended";
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void CallController::history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req](auto&& workerCb) {
            this->historyBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void CallController::historyBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(userId)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync("SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM (SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE caller_id=$1 UNION ALL SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE callee_id=$1) q ORDER BY created_at DESC LIMIT 50", userId);
        Json::Value arr(Json::arrayValue);
        for (auto &r: res) {
            Json::Value j; j["id"]=Json::Int64(r["id"].as<long long>()); j["channel"]=r["channel"].as<std::string>();
            j["call_type"]=r["call_type"].as<std::string>(); j["status"]=r["status"].as<std::string>();
            try{j["caller_id"]=r["caller_id"].as<std::string>();}catch(...){}
            try{j["callee_id"]=r["callee_id"].as<std::string>();}catch(...){}
            try{j["created_at"]=r["created_at"].as<std::string>();}catch(...){}
            arr.append(j);
        }
        Json::Value out; out["calls"]=arr; out["count"]=(int)arr.size();
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto resp=::utils::jsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}
