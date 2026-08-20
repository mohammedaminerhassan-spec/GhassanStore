#include "ChatWsController.h"
#include <json/json.h>

std::unordered_map<std::string, WebSocketConnectionPtr> ChatWsController::conns_;
std::mutex ChatWsController::mtx_;

void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    std::string auth = req->getHeader("Authorization");
    std::string userId = "anon";
    if (auth.rfind("Bearer ",0)==0) {
        extern std::shared_ptr<utils::JwtUtil> g_jwt;
        userId = g_jwt->verifyAccessToken(auth.substr(7));
        if (userId.empty()) userId = "anon";
    }
    // Also try query token
    if (userId=="anon") {
        std::string token = req->getParameter("token");
        if (!token.empty()) {
            extern std::shared_ptr<utils::JwtUtil> g_jwt;
            std::string uid = g_jwt->verifyAccessToken(token);
            if (!uid.empty()) userId = uid;
        }
    }
    wsConn->setContext(std::make_shared<std::string>(userId));
    {
        std::lock_guard<std::mutex> lk(mtx_);
        conns_[userId] = wsConn;
    }
    Json::Value out; out["type"]="connected"; out["user_id"]=userId;
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    wsConn->send(Json::writeString(wb, out));
}

void ChatWsController::handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) {
    if (type != WebSocketMessageType::Text) return;
    Json::Value j; std::string errs;
    std::istringstream iss(message);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) return;
    std::string msgType = j.get("type","").asString();
    std::string convId = j.get("conversation_id","").asString();
    if (convId.empty()) convId = j.get("conversationId","").asString();
    auto ctx = wsConn->getContext<std::shared_ptr<std::string>>();
    std::string senderId = ctx ? *ctx : "anon";

    // Persist to DB (PostgreSQL)
    try {
        auto db = drogon::app().getDbClient();
        std::string text = j.get("text","").asString();
        if (text.empty()) text = j.get("message","").asString();
        std::string mediaUrl = j.get("media_url","").asString();
        std::string mType = j.get("message_type","text").asString();
        if (msgType=="voice") mType="voice";
        else if (msgType=="file") mType="file";
        else if (msgType=="product") mType="product";
        std::string msgId = std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count()) + "_" + std::to_string(rand()%1000);
        db->execSqlSync("INSERT INTO messages (id,conversation_id,sender_id,message_text,message_type,media_url) VALUES ($1,$2,$3,$4,$5,$6)",
                        msgId, convId, senderId, text, mType, mediaUrl);
        db->execSqlSync("UPDATE conversations SET last_message=$1, last_message_at=$2 WHERE id=$3", text.empty()?"📎 مرفق":text, (long)std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count()*1000, convId);
        // Broadcast to participants
        // Find other user in conversation
        auto res = db->execSqlSync("SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
        std::string targetId;
        if (!res.empty()) {
            std::string u1 = res[0]["user1_id"].as<std::string>();
            std::string u2 = res[0]["user2_id"].as<std::string>();
            targetId = (u1==senderId? u2 : u1);
        }
        Json::Value out;
        out["type"]="new_message";
        out["conversation_id"]=convId;
        out["message"]["id"]=msgId;
        out["message"]["sender_id"]=senderId;
        out["message"]["text"]=text;
        out["message"]["message_type"]=mType;
        out["message"]["media_url"]=mediaUrl;
        out["message"]["created_at"]=Json::Value::Int64(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count());
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        std::string jsonStr = Json::writeString(wb, out);
        // Send to sender and target if connected
        std::lock_guard<std::mutex> lk(mtx_);
        auto itSender = conns_.find(senderId);
        if (itSender!=conns_.end() && itSender->second->connected()) itSender->second->send(jsonStr);
        auto itTarget = conns_.find(targetId);
        if (itTarget!=conns_.end() && itTarget->second->connected()) itTarget->second->send(jsonStr);
        // Also send typing/read etc?
        if (msgType=="typing") {
            Json::Value t; t["type"]="typing"; t["conversation_id"]=convId; t["user_id"]=senderId; t["is_typing"]=j.get("is_typing", false).asBool();
            std::string ts = Json::writeString(wb, t);
            if (itTarget!=conns_.end() && itTarget->second->connected()) itTarget->second->send(ts);
        }
    } catch (const std::exception& e) {
        LOG_ERROR << "ChatWs error: " << e.what();
    }
}

void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    auto ctx = wsConn->getContext<std::shared_ptr<std::string>>();
    if (ctx) {
        std::lock_guard<std::mutex> lk(mtx_);
        conns_.erase(*ctx);
    }
}
