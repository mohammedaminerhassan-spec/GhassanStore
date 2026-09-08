#include "ConversationController.h"
#include "ChatWsController.h"
#include "../services/FcmService.h"
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include <drogon/utils/Utilities.h>
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <string>
#include <sstream>

// P1 FIX: g_jwt/g_db declared in utils/Globals.h — no per-file re-extern.

namespace {
using namespace drogon;

std::string uidFrom(const HttpRequestPtr& req) {
    const auto auth = req->getHeader("Authorization");
    if (!g_jwt || auth.rfind("Bearer ", 0) != 0) return {};
    return g_jwt->verifyAccessToken(auth.substr(7));
}

HttpResponsePtr errorResp(HttpStatusCode code, const std::string& value) {
    Json::Value e; e["error"] = value;
    auto r = HttpResponse::newHttpJsonResponse(e);
    r->setStatusCode(code);
    return r;
}

bool validId(const std::string& s) { return !s.empty() && s.size() <= 128; }

long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}

std::string compactJson(const Json::Value& value) {
    Json::StreamWriterBuilder wb; wb["indentation"] = "";
    return Json::writeString(wb, value);
}

Json::Value parseProductJson(const std::string& raw) {
    Json::Value value;
    if (raw.empty()) return value;
    std::istringstream iss(raw); std::string errs;
    if (Json::parseFromStream(Json::CharReaderBuilder(), iss, &value, &errs) && value.isObject()) return value;
    return Json::Value();
}

} // namespace

void ConversationController::list(const drogon::HttpRequestPtr& req,
                                   std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [uid](auto&& done) {
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                // P1: unread counts via one derived-table LEFT JOIN + GROUP BY —
                // the old correlated subquery executed once per conversation (x100).
                const auto rows = db->execSqlSync(
                    "SELECT c.id, c.user1_id, c.user2_id, "
                    "COALESCE(o.name,'' ) AS other_name, COALESCE(o.avatar_uri,'') AS other_avatar, "
                    "COALESCE(c.last_message,'') AS last_message, COALESCE(c.last_message_at,0) AS last_message_at, COALESCE(c.is_online,false) AS is_online, "
                    "COALESCE(u.uc,0) AS unread_count "
                    "FROM conversations c "
                    "JOIN merchants o ON o.id = CASE WHEN c.user1_id=$1 THEN c.user2_id ELSE c.user1_id END "
                    "LEFT JOIN (SELECT m.conversation_id AS cid, COUNT(*) AS uc FROM messages m "
                    " LEFT JOIN conversation_reads cr ON cr.conversation_id=m.conversation_id AND cr.user_id=$1 "
                    " WHERE m.sender_id<>$1 "
                    " AND m.conversation_seq>COALESCE(cr.last_read_seq,0) GROUP BY m.conversation_id) u ON u.cid=c.id "
                    "WHERE c.user1_id=$1 OR c.user2_id=$1 "
                    "ORDER BY c.last_message_at DESC LIMIT 100", uid);
                Json::Value out(Json::arrayValue);
                for (const auto& r : rows) {
                    Json::Value v;
                    v["id"] = r["id"].as<std::string>();
                    v["name"] = r["other_name"].as<std::string>();
                    v["otherUserId"] = uid == r["user1_id"].as<std::string>() ? r["user2_id"].as<std::string>() : r["user1_id"].as<std::string>();
                    v["otherUserAvatar"] = r["other_avatar"].as<std::string>();
                    v["otherUserOnline"] = r["is_online"].as<bool>();
                    v["lastMessage"] = r["last_message"].as<std::string>();
                    v["time"] = std::to_string(r["last_message_at"].as<long long>());
                    v["unreadCount"] = Json::Int64(r["unread_count"].as<long long>());
                    out.append(std::move(v));
                }
                done(HttpResponse::newHttpJsonResponse(out));
            } catch (...) { done(errorResp(k503ServiceUnavailable, "conversation_list_failed")); }
        }, std::move(cb));
}

void ConversationController::messages(const drogon::HttpRequestPtr& req,
                                      std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    // P1: stoi (throws, caught) instead of atoi (silent 0 on garbage) + clamps.
    int limit = 50, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 100);
    offset = std::clamp(offset, 0, 100000);
    // P3: keyset cursor (additive — offset path unchanged for old clients).
    // cursor = base64url("<seq>:<id>"), forward-only, immune to insert-shift.
    const std::string cursorParam = req->getParameter("cursor");
    bool hasCursor = false;
    long long cursorSeq = 0;
    std::string cursorMsgId;
    if (!cursorParam.empty()) {
        if (cursorParam.size() > 512) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(cursorParam);
        const auto sep = decoded.find(':');
        if (sep == std::string::npos) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
        try {
            cursorSeq = std::stoll(decoded.substr(0, sep));
            cursorMsgId = decoded.substr(sep + 1);
            if (cursorMsgId.empty() || cursorMsgId.size() > 128 || cursorSeq < 0) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
            hasCursor = true;
        } catch (...) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
    }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [uid,id,limit,offset,hasCursor,cursorSeq,cursorMsgId](auto&& done) {
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                auto access = db->execSqlSync("SELECT 1 FROM conversations WHERE id=$1 AND (user1_id=$2 OR user2_id=$2)", id, uid);
                if (access.empty()) { done(errorResp(k403Forbidden, "forbidden")); return; }
                drogon::orm::Result rows{nullptr};
                if (hasCursor) {
                    rows = db->execSqlSync(
                        "SELECT m.id,m.sender_id,COALESCE(u.name,'') AS sender_name,COALESCE(u.avatar_uri,'') AS sender_avatar,"
                        "COALESCE(m.message_text,'') AS message_text,COALESCE(m.message_type,'text') AS message_type,COALESCE(m.media_url,'') AS media_url,m.is_read,m.timestamp,m.conversation_seq,"
                        "m.duration_seconds,COALESCE(m.file_name,'') AS file_name,m.file_size,COALESCE(m.mime_type,'') AS mime_type,COALESCE(m.thumbnail_url,'') AS thumbnail_url,COALESCE(m.product_json,'') AS product_json "
                        "FROM messages m JOIN merchants u ON u.id=m.sender_id "
                        "WHERE m.conversation_id=$1 AND (m.conversation_seq > $2::bigint OR (m.conversation_seq=$2::bigint AND m.id > $3)) "
                        "ORDER BY m.conversation_seq ASC, m.id ASC LIMIT " + std::to_string(limit + 1), id, std::to_string(cursorSeq), cursorMsgId);
                } else {
                    rows = db->execSqlSync(
                        "SELECT m.id,m.sender_id,COALESCE(u.name,'') AS sender_name,COALESCE(u.avatar_uri,'') AS sender_avatar,"
                        "COALESCE(m.message_text,'') AS message_text,COALESCE(m.message_type,'text') AS message_type,COALESCE(m.media_url,'') AS media_url,m.is_read,m.timestamp,m.conversation_seq,"
                        "m.duration_seconds,COALESCE(m.file_name,'') AS file_name,m.file_size,COALESCE(m.mime_type,'') AS mime_type,COALESCE(m.thumbnail_url,'') AS thumbnail_url,COALESCE(m.product_json,'') AS product_json "
                        "FROM messages m JOIN merchants u ON u.id=m.sender_id "
                        "WHERE m.conversation_id=$1 ORDER BY m.conversation_seq ASC LIMIT " + std::to_string(limit + 1) + " OFFSET " + std::to_string(offset), id);
                }
                const bool hasMore = rows.size() > static_cast<size_t>(limit);
                Json::Value out; out["hasMore"] = hasMore; out["messages"] = Json::Value(Json::arrayValue);
                // P3: next_cursor (additive) lets clients migrate off OFFSET.
                long long lastSeq = 0;
                std::string lastId;
                for (size_t i=0; i<std::min<size_t>(rows.size(), static_cast<size_t>(limit)); ++i) {
                    const auto& r = rows[i]; Json::Value m;
                    m["id"] = r["id"].as<std::string>();
                    m["senderId"] = r["sender_id"].as<std::string>();
                    m["senderName"] = r["sender_name"].as<std::string>();
                    m["senderAvatar"] = r["sender_avatar"].as<std::string>();
                    m["text"] = r["message_text"].as<std::string>();
                    m["messageType"] = r["message_type"].as<std::string>();
                    m["mediaUrl"] = r["media_url"].as<std::string>();
                    m["durationSeconds"] = r["duration_seconds"].as<int>();
                    m["fileName"] = r["file_name"].as<std::string>();
                    m["fileSize"] = Json::Int64(r["file_size"].as<long long>());
                    m["mimeType"] = r["mime_type"].as<std::string>();
                    m["thumbnailUrl"] = r["thumbnail_url"].as<std::string>();
                    const auto product = parseProductJson(r["product_json"].as<std::string>());
                    if (!product.isNull() && product.isObject()) m["product"] = product;
                    m["conversation_seq"] = Json::Int64(r["conversation_seq"].as<long long>());
                    m["conversationSeq"] = Json::Int64(r["conversation_seq"].as<long long>());
                    m["isRead"] = r["is_read"].as<bool>();
                    m["createdAt"] = Json::Int64(r["timestamp"].as<long long>());
                    try { lastSeq = r["conversation_seq"].as<long long>(); lastId = r["id"].as<std::string>(); } catch (...) {}
                    out["messages"].append(std::move(m));
                }
                if (hasMore && !lastId.empty()) {
                    out["next_cursor"] = ::utils::JwtUtil::base64UrlEncode(std::to_string(lastSeq) + ":" + lastId);
                }
                done(HttpResponse::newHttpJsonResponse(out));
            } catch (...) { done(errorResp(k503ServiceUnavailable, "messages_failed")); }
        }, std::move(cb));
}

void ConversationController::sendMessage(const drogon::HttpRequestPtr& req,
                                         std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    auto body = req->getJsonObject();
    if (!body) { cb(errorResp(k400BadRequest, "invalid_json")); return; }
    auto json = *body;
    const std::string idem = json.get("idempotency_key", json.get("idempotencyKey", "")).asString();
    const std::string text = json.get("text", "").asString();
    const std::string type = json.get("messageType", json.get("message_type", "text")).asString();
    const std::string media = json.get("mediaUrl", json.get("media_url", "")).asString();
    const int durationSeconds = std::clamp(json.get("durationSeconds", json.get("duration_seconds", 0)).asInt(), 0, 86400);
    const std::string fileName = json.get("fileName", json.get("file_name", "")).asString();
    // Root-cause fix: oversized file metadata was silently clamped (a 1GB
    // upload recorded as 16MB). Reject loudly so the client can explain it.
    const long long fileSizeRaw = json.get("fileSize", json.get("file_size", 0)).asInt64();
    if (fileSizeRaw < 0 || fileSizeRaw > 16777216) { cb(errorResp(k400BadRequest, "file_too_large")); return; }
    const long long fileSize = fileSizeRaw;
    const std::string mimeType = json.get("mimeType", json.get("mime_type", "")).asString();
    const std::string thumbnailUrl = json.get("thumbnailUrl", json.get("thumbnail_url", "")).asString();
    const std::string productJson = json.isMember("product") && json["product"].isObject() ? compactJson(json["product"]) : std::string{};
    if (!validId(id) || text.size() > 2000 || media.size() > 4096 || idem.size() > 128 ||
        !(type == "text" || type == "voice" || type == "file" || type == "product" || type == "image")) {
        cb(errorResp(k400BadRequest, "invalid_message")); return;
    }
    const std::string idempotency = idem.empty() ? drogon::utils::getUuid() : idem;
    // P0 FIX (crash): capture the reactor loop on the reactor thread BEFORE
    // enqueue. getLoop() from a worker returns the calling thread's loop
    // (nullptr off-loop) — the old code dereferenced it unconditionally.
    auto* replyLoop = ::utils::reactorLoop();
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [uid,id,idempotency,text,type,media,durationSeconds,fileName,fileSize,mimeType,thumbnailUrl,productJson,replyLoop](auto&& done) {
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                auto trx = db->newTransaction();
                auto memberRows = trx->execSqlSync("SELECT user1_id,user2_id FROM conversations WHERE id=$1 FOR SHARE", id);
                if (memberRows.empty()) { done(errorResp(k404NotFound, "conversation_not_found")); return; }
                const auto u1 = memberRows[0]["user1_id"].as<std::string>();
                const auto u2 = memberRows[0]["user2_id"].as<std::string>();
                if (uid != u1 && uid != u2) { done(errorResp(k403Forbidden, "forbidden")); return; }
                auto old = trx->execSqlSync("SELECT id FROM messages WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3 LIMIT 1", idempotency, uid, id);
                std::string msgId;
                long long ts = nowMs(); long long seq = 0; bool duplicate=false;
                if (!old.empty()) {
                    msgId = old[0]["id"].as<std::string>(); duplicate=true;
                    auto sr = trx->execSqlSync("SELECT conversation_seq,timestamp FROM messages WHERE id=$1", msgId);
                    if (!sr.empty()) { seq=sr[0]["conversation_seq"].as<long long>(); ts=sr[0]["timestamp"].as<long long>(); }
                } else {
                    msgId=drogon::utils::getUuid();
                    auto sr=trx->execSqlSync("UPDATE conversations SET last_seq=last_seq+1,last_message=$1,last_message_at=$2::bigint,updated_at=NOW() WHERE id=$3 RETURNING last_seq", std::string(text.empty()?"attached":text), std::to_string(ts), id);
                    if (sr.empty()) { done(errorResp(k409Conflict, "conversation_update_failed")); return; }
                    seq=sr[0]["last_seq"].as<long long>();
                    trx->execSqlSync("INSERT INTO messages(id,conversation_id,sender_id,message_text,message_type,media_url,timestamp,idempotency_key,status,conversation_seq,duration_seconds,file_name,file_size,mime_type,thumbnail_url,product_json) VALUES($1,$2,$3,$4,$5,$6,$7::bigint,$8,'SENT',$9::bigint,$10,$11,$12::bigint,$13,$14,$15)", msgId,id,uid,text,type,media,std::to_string(ts),idempotency,std::to_string(seq),durationSeconds,fileName,std::to_string(fileSize),mimeType,thumbnailUrl,productJson);
                }
                trx.reset();
                const std::string target = uid == u1 ? u2 : u1;
                Json::Value out; out["type"]="new_message"; out["conversation_id"]=id; out["conversationId"]=id;
                out["message"]["id"]=msgId; out["message"]["sender_id"]=uid; out["message"]["senderId"]=uid;
                out["message"]["text"]=text; out["message"]["message_type"]=type; out["message"]["messageType"]=type;
                out["message"]["media_url"]=media; out["message"]["mediaUrl"]=media;
                out["message"]["durationSeconds"]=durationSeconds;
                out["message"]["fileName"]=fileName;
                out["message"]["fileSize"]=Json::Int64(fileSize);
                out["message"]["mimeType"]=mimeType;
                out["message"]["thumbnailUrl"]=thumbnailUrl;
                const auto product = parseProductJson(productJson);
                if (!product.isNull() && product.isObject()) out["message"]["product"] = product;
                out["message"]["conversation_seq"]=Json::Int64(seq); out["message"]["createdAt"]=Json::Int64(ts);
                const std::string encoded = Json::writeString(Json::StreamWriterBuilder(), out);
                // P0 FIX: never dereference getLoop() from a worker. Use the
                // reactor loop captured before enqueue; fall back to direct
                // send (Drogon send is thread-safe) when it is null.
                auto fanout = [uid,target,encoded]{ ChatWsController::sendToUser(uid, encoded); if (target!=uid) ChatWsController::sendToUser(target, encoded); };
                if (replyLoop) replyLoop->queueInLoop(std::move(fanout));
                else fanout();
                // FCM fallback (text/voice/video/file): WS may not reach killed app.
                // Best-effort background, never blocks ack. Deep-link extras for chat screen.
                {
                    std::string fUid = uid, fTarget = target, fText = text.empty() ? "📎 مرفق" : text;
                    std::string fConv = id; std::string fType = type;
                    ::utils::WorkerPools::notificationPool().enqueue([fUid,fTarget,fText,fConv,fType]{
                        try {
                            auto db = g_db; if (!db || !g_fcm) return;
                            std::string senderName = fUid;
                            std::string senderAvatar;
                            try {
                                auto sr = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", fUid);
                                if (!sr.empty()) { senderName = sr[0]["name"].as<std::string>(); senderAvatar = sr[0]["avatar_uri"].as<std::string>(); }
                            } catch (...) {}
                            auto toks = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1", fTarget);
                            Json::Value ex; ex["conversation_id"]=fConv; ex["sender_id"]=fUid;
                            ex["actor_id"]=fUid; ex["actor_name"]=senderName; ex["actor_avatar"]=senderAvatar;
                            Json::StreamWriterBuilder wb; wb["indentation"]="";
                            const std::string extra = Json::writeString(wb, ex);
                            std::string preview = fText.size() > 120 ? fText.substr(0, 120) : fText;
                            for (auto &row : toks) {
                                try { g_fcm->sendToToken(row["token"].as<std::string>(), senderName, preview, "message", extra); } catch (...) {}
                            }
                            try {
                                Json::Value meta; meta["type"]="message";
                                db->execSqlSync("INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
                                    drogon::utils::getUuid(), fTarget, senderName, preview, "message", Json::writeString(wb, meta));
                            } catch (...) {}
                        } catch (...) {}
                    });
                }
                Json::Value ack; ack["id"]=msgId; ack["createdAt"]=Json::Int64(ts); ack["duplicate"]=duplicate;
                done(HttpResponse::newHttpJsonResponse(ack));
            } catch (...) { done(errorResp(k503ServiceUnavailable, "message_send_failed")); }
        }, std::move(cb));
}

void ConversationController::markRead(const drogon::HttpRequestPtr& req,
                                       std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [uid,id](auto&& done) {
            try {
                auto db=g_db?g_db:drogon::app().getDbClient(); if(!db){done(errorResp(k503ServiceUnavailable,"database_unavailable"));return;}
                auto access=db->execSqlSync("SELECT last_seq FROM conversations WHERE id=$1 AND (user1_id=$2 OR user2_id=$2)",id,uid);
                if(access.empty()){done(errorResp(k403Forbidden,"forbidden"));return;}
                const long long seq=access[0]["last_seq"].as<long long>();
                db->execSqlSync("INSERT INTO conversation_reads(conversation_id,user_id,last_read_seq,updated_at) VALUES($1,$2,$3::bigint,NOW()) ON CONFLICT(conversation_id,user_id) DO UPDATE SET last_read_seq=GREATEST(conversation_reads.last_read_seq,EXCLUDED.last_read_seq),updated_at=NOW()",id,uid,std::to_string(seq));
                Json::Value out; out["unreadCount"]=0; done(HttpResponse::newHttpJsonResponse(out));
            }catch(...){done(errorResp(k503ServiceUnavailable,"mark_read_failed"));}
        },std::move(cb));
}

void ConversationController::getOrCreate(const drogon::HttpRequestPtr& req,
                                          std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string userId) {
    const auto uid=uidFrom(req); if(uid.empty()){cb(errorResp(k401Unauthorized,"unauthorized"));return;}
    if(!validId(userId)||userId==uid){cb(errorResp(k400BadRequest,"invalid_user"));return;}
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
      [uid,userId](auto&& done){
        try{
          auto db=g_db?g_db:drogon::app().getDbClient(); if(!db){done(errorResp(k503ServiceUnavailable,"database_unavailable"));return;}
          auto target=db->execSqlSync("SELECT id,name,avatar_uri FROM merchants WHERE id=$1",userId); if(target.empty()){done(errorResp(k404NotFound,"user_not_found"));return;}
          const std::string a=std::min(uid,userId), b=std::max(uid,userId);
          auto trx=db->newTransaction();
          // Serialize creation for this canonical pair, even when both users tap
          // "message" at exactly the same time. This avoids duplicate conversations
          // without risking a destructive unique-index migration on existing data.
          trx->execSqlSync("SELECT pg_advisory_xact_lock(hashtext($1 || ':' || $2))",a,b);
          auto existing=trx->execSqlSync("SELECT id FROM conversations WHERE user1_id=$1 AND user2_id=$2 LIMIT 1",a,b);
          std::string conv;
          if(!existing.empty()) conv=existing[0]["id"].as<std::string>();
          else { conv=drogon::utils::getUuid(); trx->execSqlSync("INSERT INTO conversations(id,user1_id,user2_id,other_user_name,other_user_avatar) VALUES($1,$2,$3,$4,$5)",conv,a,b,target[0]["name"].as<std::string>(),target[0]["avatar_uri"].as<std::string>()); }
          trx.reset();
          Json::Value out; out["conversationId"]=conv; out["otherUserId"]=userId; out["otherUserName"]=target[0]["name"].as<std::string>(); out["otherUserAvatar"]=target[0]["avatar_uri"].as<std::string>(); out["otherUserOnline"]=false; done(HttpResponse::newHttpJsonResponse(out));
        }catch(...){done(errorResp(k503ServiceUnavailable,"conversation_create_failed"));}
      },std::move(cb));
}

void ConversationController::legacyMessages(const drogon::HttpRequestPtr& req,
                                             std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    list(req, std::move(cb));
}
