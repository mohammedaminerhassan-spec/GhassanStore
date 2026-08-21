#include "CallController.h"
#include "../services/FcmService.h"
#include "../services/AgoraService.h"
#include "../utils/JwtUtil.h"
#include <json/json.h>
#include <chrono>

extern std::shared_ptr<services::FcmService>    g_fcm;
extern std::shared_ptr<services::AgoraService>  g_agora;
extern std::shared_ptr<apputils::JwtUtil>       g_jwt;

void CallController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    long callee = j ? (*j)["callee_id"].asInt64() : 0;
    if (callee==0) callee = j ? (*j)["calleeId"].asInt64() : 0;
    std::string callType = j ? (*j)["call_type"].asString() : "voice";
    if (callType.empty()) callType = j ? (*j)["callType"].asString() : "voice";
    if (callType.empty()) callType = "voice";
    // extract caller from JWT
    std::string auth = req->getHeader("Authorization");
    std::string callerId = "0";
    if (auth.rfind("Bearer ",0)==0) {
        callerId = g_jwt->verifyAccessToken(auth.substr(7));
        if (callerId.empty()) callerId = "0";
    }
    try {
        auto db = drogon::app().getDbClient();
        std::string channel = "call_" + std::to_string(std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count()) + "_" + std::to_string(rand()%10000);
        auto res = db->execSqlSync("INSERT INTO calls (channel,caller_id,callee_id,call_type,status) VALUES ($1,$2,$3,$4,'ringing') RETURNING id", channel, callerId, std::to_string(callee), callType);
        long callId = res[0]["id"].as<long>();
        // fetch callee fcm token
        auto tokRes = db->execSqlSync("SELECT token FROM push_tokens WHERE id=$1", std::to_string(callee));
        if (!tokRes.empty() && g_fcm) {
            std::string token = tokRes[0]["token"].as<std::string>();
            std::string callerName = "Caller";
            auto uRes = db->execSqlSync("SELECT name,avatar_uri FROM merchants WHERE id=$1", callerId);
            std::string avatar = "";
            if (!uRes.empty()) { callerName = uRes[0]["name"].as<std::string>(); avatar = uRes[0]["avatar_uri"].as<std::string>(); }
            g_fcm->sendCallIncoming(token, callId, channel, callType, std::stol(callerId), callerName, avatar);
        }
        Json::Value out;
        out["call"]["id"] = Json::Value::Int64(callId);
        out["call"]["channel"] = channel;
        out["call"]["call_type"] = callType;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::respond(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    auto j = req->getJsonObject();
    std::string action = j ? (*j)["action"].asString() : "accept";
    if (action.empty()) action = j ? (*j)["status"].asString() : "accept";
    if (action.empty()) action = "accept";
    try {
        auto db = drogon::app().getDbClient();
        std::string status = (action=="accept" ? "accepted" : "declined");
        db->execSqlSync("UPDATE calls SET status=$1 WHERE id=$2", status, std::stol(id));
        Json::Value out; out["message"] = status;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::end(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        auto db = drogon::app().getDbClient();
        db->execSqlSync("UPDATE calls SET status='ended', ended_at=NOW() WHERE id=$1", std::stol(id));
        Json::Value out; out["message"] = "ended";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void CallController::history(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    try {
        auto db = drogon::app().getDbClient();
        auto res = db->execSqlSync("SELECT * FROM calls WHERE caller_id=$1 OR callee_id=$1 ORDER BY created_at DESC LIMIT 50", userId);
        Json::Value arr(Json::arrayValue);
        for (auto& r: res) {
            Json::Value j;
            j["id"] = r["id"].as<long>();
            j["channel"] = r["channel"].as<std::string>();
            j["call_type"] = r["call_type"].as<std::string>();
            j["status"] = r["status"].as<std::string>();
            arr.append(j);
        }
        cb(HttpResponse::newHttpJsonResponse(arr));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto resp = HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}
