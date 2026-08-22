#include "ChatWsController.h"
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../services/FcmService.h"
#include <json/json.h>
#include <sstream>
#include <chrono>
#include <drogon/utils/Utilities.h>

// Global JWT instance declared in main.cc
extern std::shared_ptr<apputils::JwtUtil> g_jwt;
extern std::shared_ptr<services::FcmService> g_fcm;

std::unordered_map<std::string, WebSocketConnectionPtr> ChatWsController::conns_;
std::mutex ChatWsController::mtx_;

void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (userId.empty()) {
        std::string token = req->getParameter("token");
        if (!token.empty()) userId = g_jwt->verifyAccessToken(token);
    }
    // P0 fix: reject anonymous connections — auth required
    if (userId.empty()) {
        Json::Value err; err["type"]="error"; err["error"]="Unauthorized — Bearer token required";
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        wsConn->send(Json::writeString(wb, err));
        wsConn->shutdown();
        return;
    }
    wsConn->setContext(std::make_shared<std::string>(userId));
    {
        std::lock_guard<std::mutex> lk(mtx_);
        conns_[userId] = wsConn;
    }
    Json::Value out;
    out["type"] = "connected";
    out["user_id"] = userId;
    Json::StreamWriterBuilder wb; wb["indentation"] = "";
    wsConn->send(Json::writeString(wb, out));
}

void ChatWsController::handleNewMessage(const WebSocketConnectionPtr& wsConn, std::string&& message, const WebSocketMessageType& type) {
    if (type != WebSocketMessageType::Text) return;
    auto ctx = wsConn->getContext<std::string>();
    std::string senderId = (ctx && !ctx->empty()) ? *ctx : "";
    if (senderId.empty()) { wsConn->shutdown(); return; }
    Json::Value j; std::string errs;
    std::istringstream iss(message);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) return;
    std::string msgType = j.get("type", "").asString();
    std::string convId  = j.get("conversation_id", "").asString();
    if (convId.empty()) convId = j.get("conversationId", "").asString();
    if (convId.empty()) return;
    // P0 fix: verify sender is participant of conversation
    try {
        auto chk = g_db->execSqlSync("SELECT 1 FROM conversations WHERE id=$1 AND (user1_id=$2 OR user2_id=$2)", convId, senderId);
        if (chk.empty()) return; // not participant -> drop message
    } catch (...) { return; }

    try {
        auto db = g_db;
        std::string text     = j.get("text", "").asString();
        if (text.empty()) text = j.get("message", "").asString();
        std::string mediaUrl = j.get("media_url", "").asString();
        std::string mType    = j.get("message_type", "text").asString();
        if (msgType == "voice")   mType = "voice";
        else if (msgType == "file")    mType = "file";
        else if (msgType == "product") mType = "product";

        long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::system_clock::now().time_since_epoch()).count();
        // Use UUID for message id — no collisions, no rand()
        std::string msgId = drogon::utils::getUuid();

        db->execSqlSync(
            "INSERT INTO messages (id,conversation_id,sender_id,message_text,message_type,media_url) VALUES ($1,$2,$3,$4,$5,$6)",
            msgId, convId, senderId, text, mType, mediaUrl);
        db->execSqlSync(
            "UPDATE conversations SET last_message=$1, last_message_at=$2 WHERE id=$3",
            text.empty() ? "📎 مرفق" : text,
            (long)(nowMs / 1000),
            convId);

        auto res = db->execSqlSync("SELECT user1_id,user2_id FROM conversations WHERE id=$1", convId);
        std::string targetId;
        if (!res.empty()) {
            std::string u1 = res[0]["user1_id"].as<std::string>();
            std::string u2 = res[0]["user2_id"].as<std::string>();
            targetId = (u1 == senderId) ? u2 : u1;
        }

        Json::Value out;
        out["type"] = "new_message";
        out["conversation_id"] = convId;
        out["message"]["id"] = msgId;
        out["message"]["sender_id"] = senderId;
        out["message"]["text"] = text;
        out["message"]["message_type"] = mType;
        out["message"]["media_url"] = mediaUrl;
        out["message"]["created_at"] = Json::Value::Int64(nowMs);
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        std::string jsonStr = Json::writeString(wb, out);

        std::lock_guard<std::mutex> lk(mtx_);
        auto itSender = conns_.find(senderId);
        if (itSender != conns_.end() && itSender->second->connected()) itSender->second->send(jsonStr);
        bool targetOnline = false;
        auto itTarget = conns_.find(targetId);
        if (itTarget != conns_.end() && itTarget->second->connected()) {
            itTarget->second->send(jsonStr);
            targetOnline = true;
        }

        // Offline → FCM push notification (WhatsApp-style) — P1 fix: push_tokens first
        if (!targetOnline && !targetId.empty() && g_fcm) {
            std::string body = text.empty() ? "📎 مرفق" : text.substr(0, 100);
            try {
                std::string senderName = senderId;
                std::string tok;
                try {
                    auto pr = db->execSqlSync("SELECT token FROM push_tokens WHERE id=$1", targetId);
                    if (!pr.empty()) tok = pr[0]["token"].as<std::string>();
                } catch (...) {}
                if (tok.empty()) {
                    auto mres = db->execSqlSync("SELECT COALESCE(fcm_token,'') AS fcm_token FROM merchants WHERE id=$1", targetId);
                    if (!mres.empty()) tok = mres[0]["fcm_token"].as<std::string>();
                }
                auto sres = db->execSqlSync("SELECT name FROM merchants WHERE id=$1", senderId);
                if (!sres.empty()) senderName = sres[0]["name"].as<std::string>();
                if (!tok.empty()) {
                    g_fcm->sendToToken(tok, "رسالة من " + senderName, body, "MESSAGE");
                }
                // Persist notification row
                db->execSqlSync(
                    "INSERT INTO notifications (id,user_id,title,body,type,is_read) VALUES ($1,$2,$3,$4,'MESSAGE',FALSE)",
                    drogon::utils::getUuid(), targetId, "رسالة جديدة", body);
            } catch (...) {}
        }

        if (msgType == "typing") {
            Json::Value t;
            t["type"] = "typing";
            t["conversation_id"] = convId;
            t["user_id"] = senderId;
            t["is_typing"] = j.get("is_typing", false).asBool();
            std::string ts = Json::writeString(wb, t);
            if (itTarget != conns_.end() && itTarget->second->connected()) itTarget->second->send(ts);
        }
    } catch (const std::exception& e) {
        LOG_ERROR << "ChatWs error: " << e.what();
    }
}

void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    auto ctx = wsConn->getContext<std::string>();
    if (ctx && !ctx->empty()) {
        std::lock_guard<std::mutex> lk(mtx_);
        conns_.erase(*ctx);
    }
}
