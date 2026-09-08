#include "ChatWsController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
#include <sstream>
#include <algorithm>
using namespace drogon;

std::array<ChatWsController::Shard, ChatWsController::kShards> ChatWsController::shards_;
// P1 FIX: g_jwt declared in utils/Globals.h — no per-file re-extern.

namespace {

struct ConversationMembers {
    bool valid{false};
    std::string user1;
    std::string user2;
};

std::string jsonCompact(const Json::Value& value) {
    Json::StreamWriterBuilder wb;
    wb["indentation"] = "";
    return Json::writeString(wb, value);
}

bool parseMembers(const drogon::orm::Result& rows, ConversationMembers& out) {
    if (rows.empty()) return false;
    out.user1 = rows[0]["user1_id"].as<std::string>();
    out.user2 = rows[0]["user2_id"].as<std::string>();
    out.valid = !out.user1.empty() && !out.user2.empty();
    return out.valid;
}

} // namespace

bool ChatWsController::checkRateLimit(const std::string& userId){
    const auto now = std::chrono::steady_clock::now();
    auto& s = shards_[shardIdx(userId)];
    std::lock_guard<std::mutex> lk(s.mtx);

    if (s.lastMsgTime.size() > 20000) {
        for (auto it = s.lastMsgTime.begin(); it != s.lastMsgTime.end();) {
            const auto age = std::chrono::duration_cast<std::chrono::seconds>(now - it->second).count();
            if (age > 300) {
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
        // NOTE: Drogon/Trantor already handles native WS ping/pong frames at the
        // transport layer. This is an APP-level keepalive ("ping" JSON) + idle
        // reaper so dead sockets behind nginx (proxy_read_timeout 86400s) are
        // reclaimed even if the TCP half-close never arrives. Pong = any client
        // frame with {"type":"pong"} (or "ping"), which refreshes lastSeen.
        drogon::app().getLoop()->runEvery(kPingIntervalSec, [] {
            const auto now = std::chrono::steady_clock::now();
            Json::Value ping;
            ping["type"] = "ping";
            const std::string pingStr = jsonCompact(ping);
            struct Snapshot {
                WebSocketConnectionPtr conn;
                std::string userId;
                bool idle{false};
            };
            std::vector<Snapshot> toPing;
            std::vector<Snapshot> toClose;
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
            for (auto& s : toPing) {
                try { if (s.conn && s.conn->connected()) s.conn->send(pingStr); } catch (...) {}
            }
            for (auto& s : toClose) {
                try { if (s.conn && s.conn->connected()) s.conn->shutdown(); } catch (...) {}
            }
        });
    });
}

void ChatWsController::handleNewConnection(const HttpRequestPtr& req, const WebSocketConnectionPtr& wsConn) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;

    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }

    // Query-token support is retained only for legacy call/signaling clients.
    // New clients should prefer Authorization: Bearer <token>, which keeps the
    // credential out of URLs and reverse-proxy access logs.
    if (userId.empty() && g_jwt) {
        const std::string token = req->getParameter("token");
        if (!token.empty()) userId = g_jwt->verifyAccessToken(token);
    }

    if (userId.empty()) {
        wsConn->shutdown();
        return;
    }

    wsConn->setContext(std::make_shared<WsCtx>(WsCtx{userId, req->getPath().find("analytics") != std::string::npos}));
    bool overCapacity = false;
    {
        auto& s = shards_[shardIdx(userId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        // Multi-device: keep ALL of the user's sockets, don't kick the previous one.
        s.conns[userId].insert(wsConn);
        const auto now = std::chrono::steady_clock::now();
        s.lastSeen[userId] = now;
    }
    startHeartbeatOnce();
    // Global capacity check (approximate — sum of live sockets across shards)
    {
        std::size_t total = 0;
        for (auto& sh : shards_) {
            std::lock_guard<std::mutex> lk(sh.mtx);
            for (auto& [uid, set] : sh.conns) total += set.size();
        }
        if (total > kMaxConnections) overCapacity = true;
    }
    if (overCapacity) {
        // Roll back the insert above so a rejected socket doesn't linger.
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
        try { wsConn->shutdown(); } catch (...) {}
        return;
    }

    Json::Value out;
    out["type"] = "connected";
    out["user_id"] = userId;
    wsConn->send(jsonCompact(out));
}

void ChatWsController::handleNewMessage(const WebSocketConnectionPtr& wsConn,
                                         std::string&& message,
                                         const WebSocketMessageType& type) {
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
    std::istringstream iss(message);
    auto sendWsError = [&wsConn](const std::string& code) {
        // We run on the loop thread here: direct send is safe.
        try {
            Json::Value e; e["type"] = "error"; e["error"] = code;
            if (wsConn && wsConn->connected()) wsConn->send(jsonCompact(e));
        } catch (...) {}
    };
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) { sendWsError("invalid_json"); return; }

    const auto ctx = wsConn->getContext<std::shared_ptr<WsCtx>>();
    const std::string senderId = (ctx && *ctx) ? (*ctx)->userId : std::string{};
    if (senderId.empty()) { wsConn->shutdown(); return; }
    if (!checkRateLimit(senderId)) return;
    // Any authenticated frame proves liveness — refresh idle timer.
    {
        auto& s = shards_[shardIdx(senderId)];
        std::lock_guard<std::mutex> lk(s.mtx);
        s.lastSeen[senderId] = std::chrono::steady_clock::now();
    }

    const std::string msgType = j.get("type", "").asString();

    // P1 FIX: اتصال التحليلات receive-only (عميل Android لا يبعث شيئاً) —
    // ارفض frames الكتابة (رسائل/typing/signal/subscribe) عليه بصراحة.
    if (ctx && *ctx && (*ctx)->analytics && msgType != "pong" && msgType != "ping") {
        sendWsError("forbidden");
        return;
    }

    if (msgType == "pong" || msgType == "ping") {
        Json::Value out; out["type"] = "pong";
        wsConn->send(jsonCompact(out));
        return;
    }

    // Typing events are ephemeral. They never require a blocking database call
    // on the reactor thread. On a cache miss we perform the member lookup on a
    // bounded worker and then hop back to the event loop only to send the frame.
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

        // Cache miss: never wait for PostgreSQL on the reactor thread.
        const bool accepted = ::utils::WorkerPools::criticalPool().enqueue(
            [convId, senderId, isTyping, cacheKey, sendTyping]() {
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
                    // P0 FIX: getLoop() may be null off-loop — fall back to direct send.
                    auto* loop = drogon::app().getLoop();
                    if (loop) loop->queueInLoop([targetId, sendTyping]() {
                        sendTyping(targetId);
                    });
                    else sendTyping(targetId);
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
        const bool accepted = ::utils::WorkerPools::criticalPool().enqueue(
            [requestedConv, senderId, msgType, wsConn]() {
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
                // P0 FIX: getLoop() may be null off-loop — fall back to direct send.
                auto ackFn = [wsConn, msgType, allowed]() {
                    Json::Value out; out["type"] = msgType + "_ack"; out["ok"] = allowed;
                    if (!allowed) out["error"] = "forbidden";
                    try { if (wsConn && wsConn->connected()) wsConn->send(jsonCompact(out)); } catch (...) {}
                };
                auto* loop = drogon::app().getLoop();
                if (loop) loop->queueInLoop(std::move(ackFn));
                else ackFn();
            });
        if (!accepted) return;
        return;
    }

    // WebRTC signaling remains lightweight. Authorization for token/channel
    // creation belongs to CallController; this path only routes already-authenticated
    // signaling frames to an active peer and never touches PostgreSQL synchronously.
    if (msgType == "signal") {
        std::string targetId = j.get("targetUserId", "").asString();
        if (targetId.empty()) targetId = j.get("target_user_id", "").asString();
        const std::string signalType = j.get("signalType", "").asString();
        const std::string roomName = j.get("roomName", "").asString();
        long long callId = j.get("callId", j.get("call_id", 0)).asInt64();
        if (targetId.empty() || targetId == senderId || targetId.size() > 128 || signalType.empty() || signalType.size() > 64 ||
            roomName.size() > 128 || callId <= 0) return;
        const Json::Value payload = j.get("payload", Json::Value(Json::objectValue));
        if (!payload.isObject() || jsonCompact(payload).size() > 65536) return;

        // Never allow an authenticated WebSocket to relay arbitrary signaling.
        // The sender and target must both belong to the same live call and the
        // declared room must match the server-side channel.
        const bool accepted = ::utils::WorkerPools::criticalPool().enqueue(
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
    // Root-cause fix: overlong text was silently truncated (data loss with a
    // success ack). Reject loudly so the client can split or explain.
    if (text.size() > 2000) { sendWsError("message_too_long"); return; }

    std::string mediaUrl = j.get("media_url", "").asString();
    if (mediaUrl.empty()) mediaUrl = j.get("mediaUrl", "").asString();
    if (mediaUrl.size() > 4096) { sendWsError("media_url_too_long"); return; }
    const int durationSeconds = std::clamp(j.get("durationSeconds", j.get("duration_seconds", 0)).asInt(), 0, 86400);
    const std::string fileName = j.get("fileName", j.get("file_name", "")).asString();
    const int64_t fileSizeRaw = j.get("fileSize", j.get("file_size", 0)).asInt64();
    if (fileSizeRaw < 0 || fileSizeRaw > 16777216LL) { sendWsError("file_too_large"); return; }
    const int64_t fileSize = fileSizeRaw;
    const std::string mimeType = j.get("mimeType", j.get("mime_type", "")).asString();
    const std::string thumbnailUrl = j.get("thumbnailUrl", j.get("thumbnail_url", "")).asString();
    const std::string productJson = j.isMember("product") && j["product"].isObject() ? jsonCompact(j["product"]) : std::string{};
    if (fileName.size() > 255 || mimeType.size() > 128 || thumbnailUrl.size() > 4096 || productJson.size() > 65536) { sendWsError("attachment_too_large"); return; }

    std::string mType = j.get("message_type", "text").asString();
    if (mType == "text" && j.isMember("messageType")) mType = j["messageType"].asString();
    if (msgType == "voice") mType = "voice";
    else if (msgType == "file") mType = "file";
    else if (msgType == "product") mType = "product";

    if (mType != "text" && mType != "voice" && mType != "file" && mType != "product" && mType != "image") {
        sendWsError("invalid_message_type");
        return;
    }

    // The client should provide an idempotency key. If an old client does not,
    // we generate one from a fresh UUID. This preserves safe retries for modern
    // clients while keeping legacy clients functional.
    std::string idempotencyKey = j.get("idempotency_key", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = j.get("idempotencyKey", "").asString();
    if (idempotencyKey.empty()) idempotencyKey = drogon::utils::getUuid();
    if (idempotencyKey.size() > 128) { sendWsError("invalid_idempotency_key"); return; }

    const std::string msgId = drogon::utils::getUuid();
    const int64_t nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();

    // IMPORTANT: The reactor thread performs no synchronous DB work from here.
    // The worker below owns the transaction and therefore may use synchronous
    // SQL safely. It first checks idempotency, then locks exactly one conversation
    // row, increments last_seq, inserts the message, and commits as one unit.
    // This guarantees a deterministic sequence for concurrent messages in the
    // same conversation while allowing different conversations to proceed in parallel.
    const bool accepted = ::utils::WorkerPools::criticalPool().enqueue(
        [convId, senderId, text, mediaUrl, mType, idempotencyKey, msgId, nowMs, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson]() {
            struct PersistResult {
                bool ok{false};
                bool duplicate{false};
                std::string targetId;
                std::string serverId;
                int64_t sequence{0};
                int64_t timestamp{0};
            } result;

            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;

                auto trx = db->newTransaction();

                // Idempotency is checked inside the same transaction used for the
                // sequence allocation. A retry therefore never consumes another sequence number.
                auto existing = trx->execSqlSync(
                    "SELECT id,conversation_id,sender_id,conversation_seq,timestamp "
                    "FROM messages WHERE idempotency_key=$1 LIMIT 1", idempotencyKey);

                if (!existing.empty()) {
                    const std::string existingConversation = existing[0]["conversation_id"].as<std::string>();
                    const std::string existingSender = existing[0]["sender_id"].as<std::string>();
                    if (existingConversation != convId || existingSender != senderId) {
                        LOG_WARN << "Idempotency key collision detected for chat message";
                        // P1 FIX: الاصطدام القديم كان يعود بصمت في worker فيعلق
                        // المرسل ويعيد للأبد. أخبر المرسل صراحة (Drogon send
                        // thread-safe فيُستدعى مباشرة من worker بأمان).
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
                    if (!parseMembers(members, m)) return;
                    result.ok = true;
                    result.duplicate = true;
                    result.serverId = existing[0]["id"].as<std::string>();
                    result.sequence = existing[0]["conversation_seq"].as<long long>();
                    result.timestamp = existing[0]["timestamp"].as<long long>();
                    result.targetId = senderId == m.user1 ? m.user2 : m.user1;
                } else {
                    // Authoritative authorization check occurs on the same DB
                    // snapshot as the message write, so a stale client cache can
                    // never grant access to another user's conversation.
                    auto members = trx->execSqlSync(
                        "SELECT user1_id,user2_id FROM conversations WHERE id=$1 FOR SHARE", convId);
                    ConversationMembers m;
                    if (!parseMembers(members, m)) return;
                    if (senderId != m.user1 && senderId != m.user2) return;

                    // UPDATE obtains a row-level lock for THIS conversation only.
                    // Concurrent messages in other conversations do not wait on it.
                    // Senior fix: avoid ternary rvalue temporary confusing Drogon SqlBinder in latest Drogon
                    std::string lastMessageText = text.empty() ? std::string("attached") : text;
                    auto seqRow = trx->execSqlSync(
                        "UPDATE conversations SET last_seq=last_seq+1, "
                        "last_message=$1, last_message_at=$2::bigint, updated_at=NOW() "
                        "WHERE id=$3 RETURNING last_seq",
                        lastMessageText, std::to_string(nowMs), convId);
                    if (seqRow.empty()) return;
                    const int64_t seq = seqRow[0]["last_seq"].as<long long>();

                    trx->execSqlSync(
                        "INSERT INTO messages "
                        "(id,conversation_id,sender_id,message_text,message_type,media_url,timestamp,idempotency_key,status,conversation_seq,"
                        "duration_seconds,file_name,file_size,mime_type,thumbnail_url,product_json) "
                        "VALUES ($1,$2,$3,$4,$5,$6,$7::bigint,$8,'SENT',$9::bigint,$10,$11,$12::bigint,$13,$14,$15)",
                        msgId, convId, senderId, text, mType, mediaUrl, std::to_string(nowMs), idempotencyKey, std::to_string(seq),
                        durationSeconds, fileName, std::to_string(fileSize), mimeType, thumbnailUrl, productJson);

                    result.ok = true;
                    result.serverId = msgId;
                    result.targetId = senderId == m.user1 ? m.user2 : m.user1;
                    result.sequence = seq;
                    result.timestamp = nowMs;
                }

                // DbTransaction commits when the successful transaction object is
                // destroyed. Any thrown DB exception unwinds the scope and rolls back.
                trx.reset();
            } catch (const std::exception& e) {
                LOG_ERROR << "Chat persistence transaction failed: " << e.what();
                return;
            }

            // P0 FIX: getLoop() may be null off-loop — fall back to direct send.
            auto deliverFn = [result, convId, senderId, text, mediaUrl, mType, idempotencyKey, durationSeconds, fileName, fileSize, mimeType, thumbnailUrl, productJson]() {
                if (!result.ok) return;

                Json::Value ack;
                ack["type"] = "msg_ack";
                ack["idempotency_key"] = idempotencyKey;
                ack["server_id"] = result.serverId;
                ack["conversation_seq"] = Json::Int64(result.sequence);
                ack["timestamp"] = Json::Int64(result.timestamp);
                ChatWsController::sendToUser(senderId, ack);

                Json::Value out;
                out["type"] = "new_message";
                out["conversation_id"] = convId;
                out["conversationId"] = convId;
                out["message"]["id"] = result.serverId;
                out["message"]["sender_id"] = senderId;
                out["message"]["senderId"] = senderId;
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
                if (!productJson.empty()) { auto pv = Json::Value(); std::istringstream pis(productJson); std::string perr; if (Json::parseFromStream(Json::CharReaderBuilder(), pis, &pv, &perr) && pv.isObject()) out["message"]["product"] = pv; }
                out["message"]["conversation_seq"] = Json::Int64(result.sequence);
                out["message"]["created_at"] = Json::Int64(result.timestamp);
                out["message"]["createdAt"] = Json::Int64(result.timestamp);

                const std::string jsonStr = jsonCompact(out);
                // Sender receives its authoritative server frame as well. A retry
                // that resolves to an existing row therefore behaves deterministically.
                if (result.targetId == senderId) {
                    ChatWsController::sendToUser(senderId, jsonStr);
                } else {
                    ChatWsController::sendToUser(result.targetId, jsonStr);
                    ChatWsController::sendToUser(senderId, jsonStr);
                }
            };
            auto* loop = drogon::app().getLoop();
            if (loop) loop->queueInLoop(std::move(deliverFn));
            else deliverFn();
        });

    // Saturation is explicit. We do not block the reactor and we do not silently
    // drop a transaction that was already accepted by the protocol.
    if (!accepted) {
        Json::Value err;
        err["type"] = "error";
        err["code"] = "SERVER_BUSY";
        err["message"] = "Message queue is temporarily full; please retry.";
        wsConn->send(jsonCompact(err));
    }
}

void ChatWsController::handleConnectionClosed(const WebSocketConnectionPtr& wsConn) {
    const auto ctx = wsConn->getContext<std::shared_ptr<WsCtx>>();
    if (ctx && *ctx) {
        const std::string uid = (*ctx)->userId;
        auto& s = shards_[shardIdx(uid)];
        std::lock_guard<std::mutex> lk(s.mtx);
        auto it = s.conns.find(uid);
        if (it != s.conns.end()) {
            it->second.erase(wsConn);
            if (it->second.empty()) {
                s.conns.erase(it);
                s.lastSeen.erase(uid);
            }
        }
        // Rate-limit state is per-user: keep it while other devices are live,
        // clear it only when the last socket for this user closes.
        if (s.conns.find(uid) == s.conns.end()) {
            s.msgCount.erase(uid);
            s.lastMsgTime.erase(uid);
        }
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
        if (it == s.conns.end() || it->second.empty()) return false;
        targets.reserve(it->second.size());
        for (auto& c : it->second) {
            try { if (c && c->connected()) targets.push_back(c); } catch (...) {}
        }
        if (targets.empty()) return false;
    }
    // Fan-out outside the shard lock — a slow device must not block others.
    bool anySent = false;
    for (auto& c : targets) {
        try {
            c->send(rawJson);
            anySent = true;
        } catch (...) {}
    }
    return anySent;
}

bool ChatWsController::sendToUser(const std::string& userId, const Json::Value& message) {
    return sendToUser(userId, jsonCompact(message));
}