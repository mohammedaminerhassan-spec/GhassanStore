#include "ChatWsController.h"
#include "../utils/Globals.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"

std::unordered_map<std::string, WebSocketConnectionPtr> ChatWsController::conns_;
std::mutex ChatWsController::mtx_;
std::unordered_map<std::string, std::chrono::steady_clock::time_point> ChatWsController::lastMsgTime_;
std::unordered_map<std::string, int> ChatWsController::msgCount_;
extern std::shared_ptr<::utils::JwtUtil> g_jwt;

bool ChatWsController::checkRateLimit(const std::string& userId){
    auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(mtx_);
    auto it = lastMsgTime_.find(userId);
    if (it==lastMsgTime_.end()) { lastMsgTime_[userId]=now; msgCount_[userId]=1; return true; }
    auto diff = std::chrono::duration_cast<std::chrono::seconds>(now - it->second).count();
    if (diff >= 1) { it->second = now; msgCount_[userId]=1; return true; }
    if (msgCount_[userId] >= 20) return false; // 20 msg/sec max
    msgCount_[userId]++; return true;
}

void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ",0)==0) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    // Also try query token
    if (userId.empty()) {
        std::string token = req->getParameter("token");
        if (!token.empty()) {
            userId = g_jwt->verifyAccessToken(token);
        }
    }
    if (userId.empty()) {
        wsConn->shutdown();
        return;
    }
    wsConn->setContext(std::make_shared<std::string>(userId));
    {
        std::lock_guard<std::mutex> lk(mtx_);
        // kick old connection for same user
        auto it = conns_.find(userId);
        if (it!=conns_.end() && it->second && it->second->connected() && it->second != wsConn) {
            try { it->second->shutdown(); } catch(...){}
        }
        conns_[userId] = wsConn;
    }
    Json::Value out; out["type"]="connected"; out["user_id"]=userId;
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    wsConn->send(Json::writeString(wb, out));
}

void ChatWsController::handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) {
    if (type != WebSocketMessageType::Text) return;
    if (message.size() > 8192) return; // limit message size
    Json::Value j; std::string errs;
    std::istringstream iss(message);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) return;
    auto ctx = wsConn->getContext<std::shared_ptr<std::string>>();
    std::string senderId = (ctx && *ctx) ? **ctx : std::string("");
    if (senderId.empty()) { wsConn->shutdown(); return; }
    if (!checkRateLimit(senderId)) return;

    std::string msgType = j.get("type","").asString();
    // handle non-message types first (typing, pong, subscribe)
    if (msgType=="pong" || msgType=="ping") {
        Json::Value out; out["type"]="pong";
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        wsConn->send(Json::writeString(wb, out));
        return;
    }
    if (msgType=="typing") {
        std::string convId = j.get("conversationId","").asString();
        if (convId.empty()) convId = j.get("conversation_id","").asString();
        bool isTyping = j.get("is_typing", j.get("isTyping", false).asBool()).asBool();
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            auto res = db->execSqlSync("SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
            std::string targetId;
            if (!res.empty()) {
                std::string u1 = res[0]["user1_id"].as<std::string>();
                std::string u2 = res[0]["user2_id"].as<std::string>();
                if (u1==senderId) targetId=u2; else if (u2==senderId) targetId=u1; else return;
            } else return;
            Json::Value t; t["type"]="typing"; t["conversation_id"]=convId; t["conversationId"]=convId; t["user_id"]=senderId; t["userId"]=senderId; t["is_typing"]=isTyping; t["isTyping"]=isTyping;
            Json::StreamWriterBuilder wb; wb["indentation"]="";
            std::string ts = Json::writeString(wb, t);
            WebSocketConnectionPtr targetConn;
            { std::lock_guard<std::mutex> lk(mtx_); auto itTarget = conns_.find(targetId); if (itTarget!=conns_.end() && itTarget->second && itTarget->second->connected()) targetConn = itTarget->second; }
            if (targetConn) targetConn->send(ts);
        } catch (...) {}
        return;
    }
    if (msgType=="subscribe" || msgType=="unsubscribe" || msgType=="mark_read") {
        // ack
        Json::Value out; out["type"]=msgType+"_ack"; out["ok"]=true;
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        wsConn->send(Json::writeString(wb, out));
        return;
    }
    if (msgType=="signal") {
        std::string targetId = j.get("targetUserId","").asString();
        if (targetId.empty()) targetId = j.get("target_user_id","").asString();
        if (targetId.empty() || targetId==senderId) return;
        Json::Value out; out["type"]="signal"; out["fromUserId"]=senderId; out["signalType"]=j.get("signalType","").asString(); out["payload"]=j.get("payload", Json::Value(Json::objectValue)); out["callType"]=j.get("callType","").asString(); out["roomName"]=j.get("roomName","").asString();
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        std::string sigStr = Json::writeString(wb, out);
        WebSocketConnectionPtr targetConn;
        { std::lock_guard<std::mutex> lk(mtx_); auto it = conns_.find(targetId); if (it!=conns_.end() && it->second && it->second->connected()) targetConn = it->second; }
        if (targetConn) targetConn->send(sigStr);
        return;
    }

    std::string convId = j.get("conversation_id","").asString();
    if (convId.empty()) convId = j.get("conversationId","").asString();
    if (convId.empty()) return;

    // Persist to DB (PostgreSQL)
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // verify sender is member
        auto mem = db->execSqlSync("SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
        if (mem.empty()) return;
        std::string u1 = mem[0]["user1_id"].as<std::string>();
        std::string u2 = mem[0]["user2_id"].as<std::string>();
        if (senderId != u1 && senderId != u2) return;
        std::string targetId = (u1==senderId? u2 : u1);

        std::string text = j.get("text","").asString();
        if (text.empty()) text = j.get("message","").asString();
        if (text.size() > 2000) text = text.substr(0,2000);
        std::string mediaUrl = j.get("media_url","").asString();
        if (mediaUrl.empty()) mediaUrl = j.get("mediaUrl","").asString();
        std::string mType = j.get("message_type","text").asString();
        if (mType=="text" && j.isMember("messageType")) mType = j["messageType"].asString();
        if (msgType=="voice") mType="voice";
        else if (msgType=="file") mType="file";
        else if (msgType=="product") mType="product";
        std::string msgId = drogon::utils::getUuid();
        long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count();
        db->execSqlSync("INSERT INTO messages (id,conversation_id,sender_id,message_text,message_type,media_url,timestamp) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                        msgId, convId, senderId, text, mType, mediaUrl, nowMs);
        db->execSqlSync("UPDATE conversations SET last_message=$1, last_message_at=$2, updated_at=NOW() WHERE id=$3", text.empty()?"📎 مرفق":text, nowMs, convId);
        Json::Value out;
        out["type"]="new_message";
        out["conversation_id"]=convId;
        out["conversationId"]=convId;
        out["message"]["id"]=msgId;
        out["message"]["sender_id"]=senderId;
        out["message"]["senderId"]=senderId;
        out["message"]["text"]=text;
        out["message"]["message_type"]=mType;
        out["message"]["messageType"]=mType;
        out["message"]["media_url"]=mediaUrl;
        out["message"]["mediaUrl"]=mediaUrl;
        out["message"]["created_at"]=Json::Value::Int64(nowMs);
        out["message"]["createdAt"]=Json::Value::Int64(nowMs);
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        std::string jsonStr = Json::writeString(wb, out);
        // Send to sender and target if connected (copy ptrs under lock)
        WebSocketConnectionPtr senderConn, targetConn;
        {
            std::lock_guard<std::mutex> lk(mtx_);
            auto itSender = conns_.find(senderId);
            if (itSender!=conns_.end() && itSender->second && itSender->second->connected()) senderConn = itSender->second;
            auto itTarget = conns_.find(targetId);
            if (itTarget!=conns_.end() && itTarget->second && itTarget->second->connected()) targetConn = itTarget->second;
        }
        if (senderConn) senderConn->send(jsonStr);
        if (targetConn && targetId != senderId) targetConn->send(jsonStr);
    } catch (const std::exception& e) {
        LOG_ERROR << "ChatWs error: " << e.what();
    }
}

void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    auto ctx = wsConn->getContext<std::shared_ptr<std::string>>();
    if (ctx) {
        std::lock_guard<std::mutex> lk(mtx_);
        if (ctx && *ctx) conns_.erase(**ctx);
    }
}