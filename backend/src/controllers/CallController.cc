#include "CallController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "ChatWsController.h"
#include "../services/FcmService.h"
#include "../services/AgoraService.h"
#include "../utils/Globals.h"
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
using namespace drogon;

namespace {

class CallInitiateLimiter {
public:
    bool allow(const std::string& caller) {
        using Clock = std::chrono::steady_clock;
        const auto now = Clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        if (calls_.size() > 20000) {
            for (auto it = calls_.begin(); it != calls_.end();) {
                auto& v = it->second;
                v.erase(std::remove_if(v.begin(), v.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), v.end());
                if (v.empty()) it = calls_.erase(it);
                else ++it;
            }
        }
        auto& vec = calls_[caller];
        vec.erase(std::remove_if(vec.begin(), vec.end(), [&](const auto& t) { return now - t > std::chrono::seconds(60); }), vec.end());
        if (vec.size() >= 10) return false;
        vec.push_back(now);
        return true;
    }
private:
    std::mutex mtx_;
    std::unordered_map<std::string, std::vector<std::chrono::steady_clock::time_point>> calls_;
} callInitiateLimiter;

/**
 * P2-2.13: Expire ringing calls that have passed their ring window.
 * Marks them as 'missed' in PostgreSQL and notifies both parties via WebSocket.
 * Called at the start of every createBlocking() so stale rows are cleaned up
 * on each new call attempt without needing a separate cron job.
 */
static void expireStaleRingingCalls() noexcept {
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return;
        // Select calls that are still ringing but past their expiry time
        auto stale = db->execSqlSync(
            "UPDATE calls SET status='missed' "
            "WHERE status='ringing' AND ring_expires_at IS NOT NULL AND ring_expires_at < NOW() "
            "RETURNING id, caller_id, callee_id"
        );
        for (auto& row : stale) {
            long long callId = 0;
            std::string callerId, calleeId;
            try { callId  = row["id"].as<long long>(); } catch (...) {}
            try { callerId = row["caller_id"].as<std::string>(); } catch (...) {}
            try { calleeId = row["callee_id"].as<std::string>(); } catch (...) {}
            // Notify both parties so their UI updates to "missed"
            Json::Value ws;
            ws["type"]    = "call_missed";
            ws["call_id"] = Json::Int64(callId);
            if (!callerId.empty()) ChatWsController::sendToUser(callerId, ws);
            if (!calleeId.empty() && calleeId != callerId)
                ChatWsController::sendToUser(calleeId, ws);
            LOG_INFO << "call_missed: expired call id=" << callId;
        }
    } catch (...) {}
}
}

void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    ::utils::offloadCallback(::utils::WorkerPools::callPool(),
        [this, req](auto&& workerCb) {
            // P2-2.13: Expire stale ringing calls before creating a new one.
            // This keeps the calls table clean without a separate cron job.
            expireStaleRingingCalls();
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
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    std::string auth = req->getHeader("Authorization");
    std::string callerId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) {
        callerId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (callerId.empty()) {
        Json::Value err; err["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }

    if (!callInitiateLimiter.allow(callerId)) {
        Json::Value err; err["error"]="too_many_calls";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    if (calleeId.empty() || calleeId==callerId) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    if (calleeId.size() > 128) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value err; err["error"]="database_unavailable"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }

        auto chk = db->execSqlSync("SELECT id FROM merchants WHERE id=$1 AND is_banned=false", calleeId);
        if (chk.empty()) { Json::Value err; err["error"]="callee not found"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k404NotFound); cb(r); return; }
        auto callerChk = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", callerId);
        if (callerChk.empty()) { Json::Value err; err["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k403Forbidden); cb(r); return; }
        std::string channel = "call_" + drogon::utils::getUuid();
        // P2-2.13: Store ring_expires_at (60 s from now) so the expiry helper
        // can flip status to 'missed' without a dedicated cron/scheduler.
        auto res = db->execSqlSync(
            "INSERT INTO calls (channel,caller_id,callee_id,call_type,status,ring_expires_at) "
            "VALUES ($1,$2,$3,$4,'ringing', NOW() + INTERVAL '60 seconds') RETURNING id",
            channel, callerId, calleeId, callType);
        long long callId = res[0]["id"].as<long long>();

        std::vector<std::string> tokens;
        try {
            auto tr = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", calleeId);
            for (auto &row : tr) {
                std::string t = row["token"].as<std::string>();
                if (!t.empty()) tokens.push_back(t);
            }
        } catch (...) {}
        if (!tokens.empty() && g_fcm) {
            std::string callerName = "Caller";
            std::string avatar = "";
            try {
                auto uRes = db->execSqlSync("SELECT name,avatar_uri FROM merchants WHERE id=$1", callerId);
                if (!uRes.empty()) {
                    callerName = uRes[0]["name"].as<std::string>();
                    try { avatar = uRes[0]["avatar_uri"].as<std::string>(); } catch (...) {}
                }
            } catch (...) {}
            long long cid = callId;
            std::string ch = channel, ct = callType, cn = callerName, av = avatar, crid = callerId;
            // P2-2.14 FIX: Ensure call push notifications are not silently dropped
            // when notificationPool is saturated, and add retry logic with backoff.
            for (const auto& tok : tokens) {
                const auto sendTask = [tok, cid, ch, ct, cn, av, crid] {
                    bool sent = false;
                    for (int attempt = 0; attempt < 3 && !sent; ++attempt) {
                        try {
                            sent = g_fcm->sendCallIncoming(tok, cid, ch, ct, crid, cn, av);
                        } catch (...) {}
                        if (!sent && attempt < 2) {
                            std::this_thread::sleep_for(std::chrono::milliseconds(150 * (attempt + 1)));
                        }
                    }
                    if (!sent) {
                        LOG_WARN << "call_push: failed to deliver push notification after retries for callId=" << cid;
                    }
                };

                if (!::utils::WorkerPools::notificationPool().enqueue(sendTask)) {
                    LOG_WARN << "call_push: notificationPool full, offloading to criticalPool for callId=" << cid;
                    if (!::utils::WorkerPools::criticalPool().enqueue(sendTask)) {
                        // If criticalPool is also saturated, execute inline so call push is never lost
                        sendTask();
                    }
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
            try {
                auto uRes = db->execSqlSync("SELECT name,avatar_uri FROM merchants WHERE id=$1", callerId);
                if (!uRes.empty()) {
                    ws["actor_name"]=uRes[0]["name"].as<std::string>();
                    try{ws["actor_avatar"]=uRes[0]["avatar_uri"].as<std::string>();}catch(...){ws["actor_avatar"]="";}
                }
            } catch(...){}
            ChatWsController::sendToUser(calleeId, ws);
        }
        Json::Value out;
        out["call"]["id"]=Json::Int64(callId);
        out["call"]["channel"]=channel;
        out["call"]["call_type"]=callType;
        out["call"]["caller_id"]=callerId;
        out["call"]["callee_id"]=calleeId;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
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
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }

    long long callId = 0;
    try {
        callId = std::stoll(id);
    } catch (...) {
        Json::Value e; e["error"]="invalid_call_id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }

        auto chk = db->execSqlSync("SELECT caller_id, callee_id, channel FROM calls WHERE id=$1::bigint", std::to_string(callId));
        if (chk.empty()) {
            Json::Value e; e["error"]="call_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["callee_id"].as<std::string>() != userId) {
            Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }

        std::string status = (action=="accept" ? "accepted" : "declined");

        auto changed = action == "accept"
            ? db->execSqlSync("UPDATE calls SET status='accepted', accepted_at=COALESCE(accepted_at,NOW()) WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId)
            : db->execSqlSync("UPDATE calls SET status='declined' WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId);
        if (changed.empty()) { Json::Value e; e["error"]="call_not_ringing"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }

        std::string callerId = chk[0]["caller_id"].as<std::string>();
        std::string ch = chk[0]["channel"].as<std::string>();
        Json::Value ws;
        ws["type"] = (action=="accept") ? "call_accepted" : "call_declined";
        ws["call_id"] = Json::Int64(callId);
        ws["channel"] = ch;
        ChatWsController::sendToUser(callerId, ws);

        Json::Value out; out["message"]=status;

        out["status"]=status;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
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
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        long long cid = 0; try { cid = std::stoll(id); } catch(...) { Json::Value e; e["error"]="invalid id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, status FROM calls WHERE id=$1::bigint", std::to_string(cid));
        if (chk.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["caller_id"].as<std::string>() != userId && chk[0]["callee_id"].as<std::string>() != userId) { Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        auto changed = db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW(), duration_seconds=CASE WHEN accepted_at IS NOT NULL THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW()-accepted_at))::INTEGER) ELSE NULL END WHERE id=$1::bigint AND status IN ('ringing','accepted') RETURNING id", std::to_string(cid));
        if (changed.empty()) { Json::Value e; e["error"]="call_already_ended"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }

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
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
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
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="database_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }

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
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto resp=HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}
