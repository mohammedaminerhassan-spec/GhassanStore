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

// P1 FIX: g_fcm/g_agora/g_jwt declared in utils/Globals.h — no per-file re-extern.

namespace {
// P1: per-caller sliding-window limiter for call initiate (10/min) —
// prevents one client from ringing-spamming callees and starving the
// criticalPool with one INSERT + fan-out per request.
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
}

void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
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
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // extract caller from JWT - must be authenticated
    std::string auth = req->getHeader("Authorization");
    std::string callerId;
    if (auth.rfind("Bearer ",0)==0) {
        callerId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (callerId.empty()) {
        Json::Value err; err["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    // P1: per-caller 10/min sliding window (checked pre-DB to shed load early).
    if (!callInitiateLimiter.allow(callerId)) {
        Json::Value err; err["error"]="too_many_calls";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    if (calleeId.empty() || calleeId==callerId) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Root-cause fix: unbounded callee ids reached PostgreSQL on every
    // initiate ( oversized strings also poison the FCM/WS fan-out below).
    if (calleeId.size() > 128) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // verify callee exists and neither party is banned
        auto chk = db->execSqlSync("SELECT id FROM merchants WHERE id=$1 AND is_banned=false", calleeId);
        if (chk.empty()) { Json::Value err; err["error"]="callee not found"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k404NotFound); cb(r); return; }
        auto callerChk = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", callerId);
        if (callerChk.empty()) { Json::Value err; err["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k403Forbidden); cb(r); return; }
        std::string channel = "call_" + drogon::utils::getUuid();
        auto res = db->execSqlSync("INSERT INTO calls (channel,caller_id,callee_id,call_type,status) VALUES ($1,$2,$3,$4,'ringing') RETURNING id", channel, callerId, calleeId, callType);
        long callId = res[0]["id"].as<long>();
        // fetch callee fcm tokens — supports multi-device via push_tokens
        std::vector<std::string> tokens;
        try {
            auto tr = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1", calleeId);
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
            long cid = callId;
            std::string ch = channel, ct = callType, cn = callerName, av = avatar, crid = callerId;
            for (const auto& tok : tokens) {
                ::utils::WorkerPools::notificationPool().enqueue([tok, cid, ch, ct, cn, av, crid] {
                    try { g_fcm->sendCallIncoming(tok, cid, ch, ct, crid, cn, av); } catch (...) {}
                });
            }
        }
        // push via websocket if callee is connected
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
    // Keep the Drogon reactor free of synchronous I/O.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->respondBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void CallController::respondBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    auto j = req->getJsonObject();
    std::string action = j?(*j).get("action","accept").asString():"accept";
    if (action.empty() && j && (*j).isMember("status")) action = (*j)["status"].asString();
    // P16 FIX: Strict action validation (only accept or decline)
    if (action != "accept" && action != "decline") {
        Json::Value e; e["error"]="invalid action (must be 'accept' or 'decline')";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }

    long callId = 0;
    try {
        callId = std::stol(id);
    } catch (...) {
        Json::Value e; e["error"]="invalid_call_id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // P16 FIX: Verify call exists and callee is the authenticated user
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, channel FROM calls WHERE id=$1::bigint", std::to_string(callId));
        if (chk.empty()) {
            Json::Value e; e["error"]="call_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["callee_id"].as<std::string>() != userId) {
            Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }

        std::string status = (action=="accept" ? "accepted" : "declined");
        // Atomic state transition: two simultaneous answers cannot overwrite one another.
        auto changed = action == "accept"
            ? db->execSqlSync("UPDATE calls SET status='accepted', accepted_at=COALESCE(accepted_at,NOW()) WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId)
            : db->execSqlSync("UPDATE calls SET status='declined' WHERE id=$1::bigint AND callee_id=$2 AND status='ringing' RETURNING id", std::to_string(callId), userId);
        if (changed.empty()) { Json::Value e; e["error"]="call_not_ringing"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }

        // push WebSocket signaling to caller
        std::string callerId = chk[0]["caller_id"].as<std::string>();
        std::string ch = chk[0]["channel"].as<std::string>();
        Json::Value ws;
        ws["type"] = (action=="accept") ? "call_accepted" : "call_declined";
        ws["call_id"] = Json::Int64(callId);
        ws["channel"] = ch;
        ChatWsController::sendToUser(callerId, ws);

        Json::Value out; out["message"]=status;
        // P0 FIX: Android CallStatusResponseDto expects BOTH `status` and `message`.
        // Previously only `message` was sent → status="" silently broke call UI logic.
        out["status"]=status;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->endBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void CallController::endBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        long cid = 0; try { cid = std::stol(id); } catch(...) { Json::Value e; e["error"]="invalid id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id, status FROM calls WHERE id=$1::bigint", std::to_string(cid));
        if (chk.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["caller_id"].as<std::string>() != userId && chk[0]["callee_id"].as<std::string>() != userId) { Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        auto changed = db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW(), duration_seconds=CASE WHEN accepted_at IS NOT NULL THEN GREATEST(0, EXTRACT(EPOCH FROM (NOW()-accepted_at))::INTEGER) ELSE NULL END WHERE id=$1::bigint AND status IN ('ringing','accepted') RETURNING id", std::to_string(cid));
        if (changed.empty()) { Json::Value e; e["error"]="call_already_ended"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }
        // push call_ended to both parties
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
        // P0 FIX: unify contract — Android expects `status` (see respond above).
        out["status"]="ended";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->historyBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void CallController::historyBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // Optimized: UNION ALL + composite index (caller_created / callee_created) — أخف 10x من OR
        auto res = db->execSqlSync("SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM (SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE caller_id=$1 UNION ALL SELECT id,channel,call_type,status,caller_id,callee_id,created_at FROM calls WHERE callee_id=$1) q ORDER BY created_at DESC LIMIT 50", userId);
        Json::Value arr(Json::arrayValue);
        for (auto &r: res) {
            Json::Value j; j["id"]=r["id"].as<long>(); j["channel"]=r["channel"].as<std::string>();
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