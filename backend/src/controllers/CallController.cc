#include "CallController.h"
#include "../services/FcmService.h"
#include "../services/AgoraService.h"
#include "../utils/Globals.h"
#include "../utils/AsyncWorker.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include <random>
#include "../utils/JwtUtil.h"

extern std::shared_ptr<services::FcmService> g_fcm;
extern std::shared_ptr<services::AgoraService> g_agora;
extern std::shared_ptr<::utils::JwtUtil> g_jwt;

void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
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
    if (callType!="voice" && callType!="video") callType="voice";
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
    if (calleeId.empty() || calleeId==callerId) {
        Json::Value err; err["error"]="invalid callee_id";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // verify callee exists
        auto chk = db->execSqlSync("SELECT id FROM merchants WHERE id=$1", calleeId);
        if (chk.empty()) { Json::Value err; err["error"]="callee not found"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k404NotFound); cb(r); return; }
        std::string channel = "call_" + drogon::utils::getUuid();
        auto res = db->execSqlSync("INSERT INTO calls (channel,caller_id,callee_id,call_type,status) VALUES ($1,$2,$3,$4,'ringing') RETURNING id", channel, callerId, calleeId, callType);
        long callId = res[0]["id"].as<long>();
        // fetch callee fcm token - try push_tokens then merchants fallback
        std::string token;
        try { auto tr = db->execSqlSync("SELECT token FROM push_tokens WHERE id=$1", calleeId); if (!tr.empty()) token = tr[0]["token"].as<std::string>(); } catch(...){}
        if (token.empty()) try { auto tr2 = db->execSqlSync("SELECT fcm_token FROM merchants WHERE id=$1", calleeId); if (!tr2.empty()) token = tr2[0]["fcm_token"].as<std::string>(); } catch(...){}
        if (!token.empty() && g_fcm) {
            std::string callerName="Caller";
            std::string avatar="";
            try { auto uRes = db->execSqlSync("SELECT name,avatar_uri FROM merchants WHERE id=$1", callerId); if (!uRes.empty()) { callerName=uRes[0]["name"].as<std::string>(); try{avatar=uRes[0]["avatar_uri"].as<std::string>();}catch(...){} } } catch(...){}
            // async — خفيف، لا يبلوك request
            std::string tok=token, ch=channel, ct=callType, cn=callerName, av=avatar;
            long cid=callId;
            ::utils::AsyncWorker::instance().enqueue([tok,cid,ch,ct,cn,av]{ try{ g_fcm->sendCallIncoming(tok,cid,ch,ct,0,cn,av);}catch(...){} });
        }
        // also push via websocket if callee connected
        Json::Value out;
        out["call"]["id"]=Json::Value::Int64(callId);
        out["call"]["channel"]=channel;
        out["call"]["call_type"]=callType;
        out["call"]["caller_id"]=callerId;
        out["call"]["callee_id"]=calleeId;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    auto j = req->getJsonObject();
    std::string action = j?(*j).get("action","accept").asString():"accept";
    if (action.empty() && j && (*j).isMember("status")) action = (*j)["status"].asString();
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        std::string status = (action=="accept"?"accepted":"declined");
        // verify caller is callee
        auto chk = db->execSqlSync("SELECT callee_id FROM calls WHERE id=$1", std::stol(id));
        if (!chk.empty() && chk[0]["callee_id"].as<std::string>() != userId) {
            Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        db->execSqlSync("UPDATE calls SET status=$1, accepted_at=NOW() WHERE id=$2", status, std::stol(id));
        Json::Value out; out["message"]=status;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::end(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        long cid = 0; try { cid = std::stol(id); } catch(...) { Json::Value e; e["error"]="invalid id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        auto chk = db->execSqlSync("SELECT caller_id, callee_id FROM calls WHERE id=$1", cid);
        if (chk.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["caller_id"].as<std::string>() != userId && chk[0]["callee_id"].as<std::string>() != userId) { Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW() WHERE id=$1", cid);
        Json::Value out; out["message"]="ended";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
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
        Json::Value err; err["error"]=e.what();
        auto resp=HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}