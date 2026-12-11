#include "ConversationController.h"
#include "ChatWsController.h"
#include "../services/FcmService.h"
#include "../services/AiService.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/ModerationRunner.h"
#include "../utils/MediaCleanup.h"
#include "../utils/Config.h"
#include <drogon/utils/Utilities.h>
#include <drogon/orm/DbClient.h>
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <memory>
#include <string>
#include <sstream>
#include <vector>
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
#include <future>
namespace {
using namespace drogon;
std::string uidFrom(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
drogon::orm::DbClientPtr dbClient() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
HttpResponsePtr errorResp(HttpStatusCode code, const std::string& value) {
    auto r = ::utils::jsonError(value);
    r->setStatusCode(code);
    return r;
}
bool validId(const std::string& s) { return !s.empty() && s.size() <= 128; }
bool validMessageType(const std::string& t) {
    return t == "text" || t == "voice" || t == "file" || t == "product" || t == "image" || t == "location";
}
long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}
// Governor admission at handler entry, BEFORE bearerUid/body parse on the
// I/O thread; the ticket is moved into the offload call so the slot is
// held across queueing + execution (same pattern as PaymentController).
bool tryAdmit(std::function<void(const HttpResponsePtr&)>& cb, ::utils::Governor::Ticket& ticket) {
    if (ticket.admitted()) return true;
    auto r = errorResp(k503ServiceUnavailable, "overloaded");
    r->addHeader("Retry-After", ::utils::retryAfterFor(ticket.cls()));
    cb(r);
    return false;
}
// Commits via Drogon's async commit and blocks the worker thread until
// PostgreSQL confirms, so fan-out/acks never precede durability.
bool commitAndWaitConv(std::shared_ptr<drogon::orm::Transaction>& trx) {
    auto done = std::make_shared<std::promise<bool>>();
    trx->setCommitCallback([done](bool ok) {
        try { done->set_value(ok); } catch (...) {}
    });
    trx.reset();
    try {
        auto fut = done->get_future();
        if (fut.wait_for(std::chrono::seconds(10)) != std::future_status::ready) return false;
        return fut.get();
    } catch (...) {
        return false;
    }
}
// Stored product/location blobs were validated as objects at ingress, so
// history/broadcast embed the raw stored string verbatim after a cheap
// simdjson re-validation -- no value-tree round-trip per row.
bool isStoredObjectJson(const std::string& raw) {
    if (raw.empty() || raw.size() > 65536) return false;
    const auto doc = ::utils::JsonIn::parse(raw);
    return doc && doc->isObject();
}
    std::string truncateUtf8(const std::string& s, size_t maxChars);
bool extractLocation(const ::utils::JsonIn& src, std::string& out) {
    if (!src.isObject()) return false;
    double lat = 0.0, lng = 0.0;
    std::string address, name;
    try {
        // Coordinates must be present and numeric (a missing pair used to
        // default to a valid 0,0 and broadcast a bogus location).
        const auto latV = src.isMember("lat") ? src.get("lat") : src.get("latitude");
        const auto lngV = src.isMember("lng") ? src.get("lng") : src.get("longitude");
        if (!latV.isNumeric() || !lngV.isNumeric()) return false;
        lat = latV.asDouble();
        lng = lngV.asDouble();
        address = truncateUtf8(src.get("address", "").asStringSafe(), 400);
        name = truncateUtf8(src.get("name", "").asStringSafe(), 120);
        } catch (...) {
        return false;
        }
    if (!(lat >= -90.0 && lat <= 90.0) || !(lng >= -180.0 && lng <= 180.0)) return false;
    if (address.empty() && name.empty()) return false;
    // Sorted key order (address,lat,lng,name) matches the old jsoncpp
    // compactJson byte output for stored location blobs.
    ::utils::JsonBuilder b;
    b.beginObj().strField("address", address).numField("lat", lat).numField("lng", lng).strField("name", name).endObj();
    out = b.take();
    return true;
    }
std::string truncateUtf8(const std::string& s, size_t maxChars) {
    if (s.size() <= maxChars) return s;
    size_t count = 0, cut = s.size();
    for (size_t i = 0; i < s.size();) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        const size_t len = (c < 0x80) ? 1 : ((c >> 5) == 0x6) ? 2 : ((c >> 4) == 0xE) ? 3 : 4;
        if (count >= maxChars) { cut = i; break; }
        i += len;
        ++count;
    }
    return s.substr(0, cut);
}
void pushChatNotification(const std::string& senderId, const std::string& targetId,
                          const std::string& conversationId, const std::string& preview,
                          const std::string& cachedSenderName, const std::string& cachedSenderAvatar) {
    if (targetId.empty()) return;
    const bool accepted = ::utils::WorkerPools::notificationPool().enqueue(
        [senderId, targetId, conversationId, preview, cachedSenderName, cachedSenderAvatar]() {
            try {
                auto db = dbClient();
                if (!db) return;
                std::string senderName = cachedSenderName.empty() ? senderId : cachedSenderName;
                std::string senderAvatar = cachedSenderAvatar;
                if (cachedSenderName.empty()) {
                    try {
                        auto sr = db->execSqlSync(
                            "SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", senderId);
                        if (!sr.empty()) {
                            senderName = sr[0]["name"].as<std::string>();
                            senderAvatar = sr[0]["avatar_uri"].as<std::string>();
                        }
                    } catch (const std::exception& e) {
                        LOG_WARN << "pushChatNotification sender lookup failed: " << e.what();
                    } catch (...) {}
                }
                ::utils::JsonBuilder exB;
                exB.beginObj().strField("conversation_id", conversationId).strField("sender_id", senderId).strField("actor_id", senderId).strField("actor_name", senderName).strField("actor_avatar", senderAvatar).endObj();
                const std::string extra = exB.take();
                const std::string body = truncateUtf8(preview, 120);
                try {
                    ::utils::JsonBuilder metaB;
                    metaB.beginObj().strField("type", "message").strField("conversation_id", conversationId).strField("sender_id", senderId).endObj();
                    db->execSqlSync(
                        "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
                        drogon::utils::getUuid(), targetId, senderName, body, "message",
                        metaB.take());
                } catch (const std::exception& e) {
                    LOG_WARN << "pushChatNotification DB insert failed: " << e.what();
                } catch (...) {}
                if (!g_fcm) return;
                std::vector<std::string> tokens;
                auto toks = db->execSqlSync(
                    "SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", targetId);
                for (auto& row : toks) {
                    std::string tok = row["token"].as<std::string>();
                    if (!tok.empty()) tokens.push_back(tok);
                }
                if (!tokens.empty()) {
                    try { g_fcm->sendBatch(tokens, senderName, body, "message", extra); }
                    catch (const std::exception& e) {
                        LOG_WARN << "pushChatNotification FCM batch threw: " << e.what();
                    } catch (...) {}
                }
            } catch (const std::exception& e) {
                LOG_WARN << "pushChatNotification failed: " << e.what();
            } catch (...) {}
        });
    if (!accepted)
        LOG_WARN << "pushChatNotification dropped (queue full) conv=" << conversationId;
}
}
void ConversationController::list(const drogon::HttpRequestPtr& req,
                                   std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Light};
    if (!tryAdmit(cb, admission)) return;
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    int limit = 100;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) { limit = 100; }
    limit = std::clamp(limit, 1, 100);
    long long cursorAt = 0;
    std::string cursorId;
    const std::string cursorParam = req->getParameter("cursor");
    if (!cursorParam.empty()) {
        if (cursorParam.size() > 512) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
        const std::string raw = ::utils::JwtUtil::base64UrlDecode(cursorParam);
        const auto sep = raw.find(':');
        if (sep == std::string::npos || sep == 0 || sep + 1 >= raw.size()) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
        try { cursorAt = std::stoll(raw.substr(0, sep)); } catch (...) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
        cursorId = raw.substr(sep + 1);
        if (!validId(cursorId)) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
    }
    const bool hasCursor = !cursorId.empty();
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [uid, limit, hasCursor, cursorAt, cursorId](auto&& done) {
            if (!::utils::callerActive(uid)) { done(::utils::accountSuspendedResponse()); return; }
            try {
                auto db = dbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                const auto rows = hasCursor ? db->execSqlSync(
                    "SELECT c.id, c.user1_id, c.user2_id, "
                    "COALESCE(o.name,'' ) AS other_name, COALESCE(o.avatar_uri,'') AS other_avatar, "
                    "COALESCE(c.last_message,'') AS last_message, COALESCE(c.last_message_at,0) AS last_message_at, "
                    "GREATEST(0, COALESCE(u.total,0)) AS unread_count "
                    "FROM conversations c "
                    "JOIN merchants o ON o.id = CASE WHEN c.user1_id=$1 THEN c.user2_id ELSE c.user1_id END "
                    "LEFT JOIN conversation_reads cr ON cr.conversation_id=c.id AND cr.user_id=$1 "
                    "LEFT JOIN LATERAL ("
                    "  SELECT COUNT(*) AS total FROM messages m"
                    "  WHERE m.conversation_id=c.id AND m.sender_id<>$1"
                    "    AND m.conversation_seq > COALESCE(cr.last_read_seq,0)"
                    ") u ON TRUE "
                    "WHERE (c.user1_id=$1 OR c.user2_id=$1) AND COALESCE(o.is_banned,false)=false "
                    "AND (COALESCE(c.last_message_at,0),c.id) < ($2::bigint,$3) "
                    "ORDER BY COALESCE(c.last_message_at,0) DESC, c.id DESC LIMIT $4",
                    uid,
                    std::to_string(cursorAt),
                    cursorId,
                    std::to_string(limit + 1))
                    : db->execSqlSync(
                    "SELECT c.id, c.user1_id, c.user2_id, "
                    "COALESCE(o.name,'' ) AS other_name, COALESCE(o.avatar_uri,'') AS other_avatar, "
                    "COALESCE(c.last_message,'') AS last_message, COALESCE(c.last_message_at,0) AS last_message_at, "
                    "GREATEST(0, COALESCE(u.total,0)) AS unread_count "
                    "FROM conversations c "
                    "JOIN merchants o ON o.id = CASE WHEN c.user1_id=$1 THEN c.user2_id ELSE c.user1_id END "
                    "LEFT JOIN conversation_reads cr ON cr.conversation_id=c.id AND cr.user_id=$1 "
                    "LEFT JOIN LATERAL ("
                    "  SELECT COUNT(*) AS total FROM messages m"
                    "  WHERE m.conversation_id=c.id AND m.sender_id<>$1"
                    "    AND m.conversation_seq > COALESCE(cr.last_read_seq,0)"
                    ") u ON TRUE "
                    "WHERE (c.user1_id=$1 OR c.user2_id=$1) AND COALESCE(o.is_banned,false)=false "
                    "ORDER BY COALESCE(c.last_message_at,0) DESC, c.id DESC LIMIT $2",
                    uid,
                    std::to_string(limit + 1));
                ::utils::JsonBuilder out;
                out.beginArr();
                const bool hasMore = static_cast<int>(rows.size()) > limit;
                const std::size_t count = hasMore ? static_cast<std::size_t>(limit) : rows.size();
                for (std::size_t i = 0; i < count; ++i) {
                    const auto& r = rows[i];
                    long long unread = 0;
                    try { unread = r["unread_count"].as<long long>(); } catch (...) {}
                    const std::string otherUserId = (uid == r["user1_id"].as<std::string>())
                        ? r["user2_id"].as<std::string>() : r["user1_id"].as<std::string>();
                    out.beginObj().strField("id", r["id"].as<std::string>())
                       .strField("name", r["other_name"].as<std::string>())
                       .strField("otherUserId", otherUserId)
                       .strField("otherUserAvatar", r["other_avatar"].as<std::string>())
                       .boolField("otherUserOnline", ChatWsController::isUserConnected(otherUserId))
                       .strField("lastMessage", r["last_message"].as<std::string>())
                       .strField("time", std::to_string(r["last_message_at"].as<long long>()))
                       .intField("unreadCount", unread < 0 ? 0 : unread).endObj();
                }
                out.endArr();
                std::string nextCursor;
                if (hasMore && count > 0) {
                    const auto& last = rows[count - 1];
                    nextCursor = ::utils::JwtUtil::base64UrlEncode(
                        std::to_string(last["last_message_at"].as<long long>()) + ":" + last["id"].as<std::string>());
                }
                auto resp = ::utils::jsonResponse(std::move(out));
                resp->addHeader("X-Next-Cursor", nextCursor);
                resp->addHeader("X-Has-More", hasMore ? "1" : "0");
                done(resp);
            } catch (const std::exception& e) { LOG_ERROR << "conversation list failed: " << e.what(); done(errorResp(k503ServiceUnavailable, "conversation_list_failed")); }
              catch (...) { LOG_ERROR << "conversation list failed: unknown error"; done(errorResp(k503ServiceUnavailable, "conversation_list_failed")); }
        }, std::move(cb), std::move(admission));
}
void ConversationController::messages(const drogon::HttpRequestPtr& req,
                                       std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Light};
    if (!tryAdmit(cb, admission)) return;
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    int limit = 50;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) { limit = 50; }
    limit = std::clamp(limit, 1, 100);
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
            if (cursorMsgId.empty() || cursorMsgId.size() > 128 || cursorSeq < 0) {
                cb(errorResp(k400BadRequest, "invalid_cursor"));
                return;
            }
            hasCursor = true;
        } catch (...) { cb(errorResp(k400BadRequest, "invalid_cursor")); return; }
    }
    const bool legacyOffset = !hasCursor && !req->getParameter("offset").empty();
    int offset = 0;
    if (legacyOffset) {
        try { offset = std::stoi(req->getParameter("offset")); } catch (...) { offset = 0; }
        offset = std::clamp(offset, 0, 1000);
    }
    const std::string messageCols =
        "m.id,m.sender_id,COALESCE(u.name,'') AS sender_name,COALESCE(u.avatar_uri,'') AS sender_avatar,"
        "COALESCE(m.message_text,'') AS message_text,COALESCE(m.message_type,'text') AS message_type,"
        "COALESCE(m.media_url,'') AS media_url,m.is_read,m.timestamp,m.conversation_seq,"
        "COALESCE(m.duration_seconds,0) AS duration_seconds,COALESCE(m.file_name,'') AS file_name,"
        "COALESCE(m.file_size,0) AS file_size,COALESCE(m.mime_type,'') AS mime_type,"
        "COALESCE(m.thumbnail_url,'') AS thumbnail_url,"
        // left(..., 8192) bounds the payload of a page: a legacy row that
        // still carries a large blob cannot blow the response up to megabytes.
        "left(COALESCE(m.product_json,''),8192) AS product_json";
    const std::string base =
        "SELECT " + messageCols +
        " FROM messages m JOIN merchants u ON u.id=m.sender_id WHERE m.conversation_id=$1";
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [uid, id, limit, hasCursor, cursorSeq, cursorMsgId, legacyOffset, offset, base](auto&& done) {
            if (!::utils::callerActive(uid)) { done(::utils::accountSuspendedResponse()); return; }
            try {
                auto db = dbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                auto access = db->execSqlSync(
                    "SELECT 1 FROM conversations WHERE id=$1 AND (user1_id=$2 OR user2_id=$2)", id, uid);
                if (access.empty()) { done(errorResp(k403Forbidden, "forbidden")); return; }
                drogon::orm::Result rows{nullptr};
                if (hasCursor) {
                    rows = db->execSqlSync(
                        base +
                        " AND (m.conversation_seq, m.id) < ($2::bigint, $3) "
                        "ORDER BY m.conversation_seq DESC, m.id DESC LIMIT $4",
                        id, std::to_string(cursorSeq), cursorMsgId, static_cast<long long>(limit + 1));
                } else if (legacyOffset) {
                    rows = db->execSqlSync(
                        base +
                        " ORDER BY m.conversation_seq DESC, m.id DESC LIMIT $2 OFFSET $3",
                        id, static_cast<long long>(limit + 1), static_cast<long long>(offset));
                } else {
                    rows = db->execSqlSync(
                        base +
                        " ORDER BY m.conversation_seq DESC, m.id DESC LIMIT $2",
                        id, static_cast<long long>(limit + 1));
                }
                const bool hasMore = rows.size() > static_cast<size_t>(limit);
                ::utils::JsonBuilder out;
                out.beginObj().boolField("hasMore", hasMore).key("messages").beginArr();
                const size_t n = std::min<size_t>(rows.size(), static_cast<size_t>(limit));
                long long oldestSeq = 0;
                std::string oldestId;
                long long newestSeq = 0;
                std::string newestId;
                for (size_t k = 0; k < n; ++k) {
                    const auto& r = rows[n - 1 - k];
                    const long long seq = r["conversation_seq"].as<long long>();
                    out.beginObj().strField("id", r["id"].as<std::string>())
                       .strField("senderId", r["sender_id"].as<std::string>())
                       .strField("senderName", r["sender_name"].as<std::string>())
                       .strField("senderAvatar", r["sender_avatar"].as<std::string>())
                       .strField("text", r["message_text"].as<std::string>())
                       .strField("messageType", r["message_type"].as<std::string>())
                       .strField("mediaUrl", r["media_url"].as<std::string>())
                       .intField("durationSeconds", r["duration_seconds"].as<int>())
                       .strField("fileName", r["file_name"].as<std::string>())
                       .intField("fileSize", r["file_size"].as<long long>())
                       .strField("mimeType", r["mime_type"].as<std::string>())
                       .strField("thumbnailUrl", r["thumbnail_url"].as<std::string>());
                    if (r["message_type"].as<std::string>() == "product" ||
                        r["message_type"].as<std::string>() == "location") {
                        const std::string productRaw = r["product_json"].as<std::string>();
                        if (isStoredObjectJson(productRaw)) {
                            // Location payloads are emitted ONLY under
                            // "location": also putting them under "product"
                            // made Android fabricate an empty product card.
                            if (r["message_type"].as<std::string>() == "location") out.rawField("location", productRaw);
                            else out.rawField("product", productRaw);
                        }
                    }
                    bool isReadKnown = false;
                    const bool isReadVal = ::utils::parsePgBool(r["is_read"], isReadKnown) && isReadKnown;
                    out.intField("conversation_seq", seq).intField("conversationSeq", seq)
                       .boolField("isRead", isReadVal)
                       .intField("createdAt", r["timestamp"].as<long long>());
                    if (k == 0) {
                        oldestSeq = seq;
                        oldestId = r["id"].as<std::string>();
                    }
                    if (k + 1 == n) {
                        newestSeq = seq;
                        newestId = r["id"].as<std::string>();
                    }
                    out.endObj();
                }
                out.endArr();
                if (hasMore && !oldestId.empty()) {
                    out.strField("next_cursor",
                        ::utils::JwtUtil::base64UrlEncode(std::to_string(oldestSeq) + ":" + oldestId));
                }
                if (hasCursor && !newestId.empty()) {
                    out.strField("prev_cursor",
                        ::utils::JwtUtil::base64UrlEncode(std::to_string(newestSeq) + ":" + newestId));
                }
                out.endObj();
                auto resp = ::utils::jsonResponse(std::move(out));
                if (legacyOffset) resp->addHeader("Deprecation", "true");
                done(resp);
            } catch (const std::exception& ex) {
                LOG_ERROR << "messages list failed: " << ex.what();
                done(errorResp(k503ServiceUnavailable, "messages_failed"));
            } catch (...) {
                LOG_ERROR << "messages list failed: unknown exception";
                done(errorResp(k503ServiceUnavailable, "messages_failed"));
            }
        }, std::move(cb), std::move(admission));
}
void ConversationController::sendMessage(const drogon::HttpRequestPtr& req,
                                         std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!tryAdmit(cb, admission)) return;
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    auto body = ::utils::JsonIn::parseBody(req);
    if (!body) { cb(errorResp(k400BadRequest, "invalid_json")); return; }
    auto json = *body;
    const std::string idem = json.get("idempotency_key", json.get("idempotencyKey", "")).asStringSafe();
    const std::string text = json.get("text", "").asStringSafe();
    const std::string type = json.get("messageType", json.get("message_type", "text")).asStringSafe();
    const std::string media = json.get("mediaUrl", json.get("media_url", "")).asStringSafe();
    const int durationSeconds = ::utils::asIntClamped(::utils::firstOf(json, "durationSeconds", "duration_seconds"), 0, 0, 86400);
    const std::string fileName = json.get("fileName", json.get("file_name", "")).asStringSafe();
    const std::string mimeType = json.get("mimeType", json.get("mime_type", "")).asStringSafe();
    const std::string thumbnailUrl = json.get("thumbnailUrl", json.get("thumbnail_url", "")).asStringSafe();
    bool fileSizeOk = true;
    const long long fileSize = ::utils::asInt64Exact(::utils::firstOf(json, "fileSize", "file_size"), 0, 0, 16777216, fileSizeOk);
    if (!fileSizeOk) { cb(errorResp(k400BadRequest, "file_too_large")); return; }
    const std::string productJson =
        (json.isMember("product") && json["product"].isObject()) ? json["product"].toJsonString() : std::string{};
    std::string locationJson;
    const bool wantsLocation = (type == "location");
    if (wantsLocation && !extractLocation(json.isMember("location") ? json["location"] : json, locationJson)) {
        cb(errorResp(k400BadRequest, "invalid_location"));
        return;
    }
    if (text.size() > 2000 || media.size() > 4096 || idem.size() > 128 ||
        fileName.size() > 255 || mimeType.size() > 128 || thumbnailUrl.size() > 4096 ||
        productJson.size() > 8192 || !validMessageType(type)) {
        // A shared product is a small object (id, title, price, currency,
        // image). The old 64 KB ceiling meant a single message could carry a
        // 64 KB blob, and a page of 100 such messages produced a 6.4 MB
        // response that had to be parsed and re-serialised on both sides.
        cb(errorResp(k400BadRequest, "invalid_message"));
        return;
    }
    const std::string blobJson =
        wantsLocation ? locationJson : productJson;
    auto* replyLoop = drogon::app().getLoop();
    // Ticket is move-only; hold it in a shared_ptr so this lambda stays
    // copyable for the std::function moderation callback below.
    auto continuePersistence = [uid, id, idem, text, type, media, durationSeconds, fileName, fileSize, mimeType,
                                thumbnailUrl, blobJson, replyLoop,
                                admissionPtr = std::make_shared<::utils::Governor::Ticket>(std::move(admission))](std::function<void(const HttpResponsePtr&)>&& workerCb) mutable {
        ::utils::offloadCallback(::utils::WorkerPools::chatPool(),
            [uid, id, idem, text, type, media, durationSeconds, fileName, fileSize, mimeType,
             thumbnailUrl, blobJson, replyLoop](auto&& done) {
                if (!::utils::callerActive(uid)) { done(::utils::accountSuspendedResponse()); return; }
                // Per-user chat send budget, shared with the WS path under the
                // same "chat:mod:" key (single replica: the local pre-gate in
                // sendMessage and the WS local check share this bucket; Redis
                // counts REST sends across instances). Every text triggers a
                // provider moderation call, so an unbounded loop would burn
                // quota. 30/min is far above human use.
                {
                    long long hits = 0;
                    // Fail closed on a Redis outage via the local fallback
                    // counter (every REST send triggers a moderation call).
                    // Redis-outage fallback uses a SEPARATE local bucket: the
                    // I/O-thread pre-gate below already incremented the local
                    // "chat:mod:" bucket for this same request, so falling
                    // back to the same key double-counted every REST send
                    // during an outage (effective limit 15/min, drifting).
                    const bool counted = ::utils::RedisCache::instance().incrWithTtl("chat:mod:" + uid, 60, hits)
                                      || ::utils::RedisCache::instance().incrLocalWithTtl("chat:modfb:" + uid, 60, hits);
                    if (!counted || hits > 30) {
                        done(errorResp(k429TooManyRequests, "rate_limited"));
                        return;
                    }
                }
                // The transaction handle is declared outside the try block so that
                // the catch clauses can roll it back explicitly. Drogon COMMITS a
                // transaction whose destructor runs without an explicit commit or
                // rollback, which used to commit the conversation sequence bump
                // even though the message row had never been inserted.
                std::shared_ptr<drogon::orm::Transaction> trx;
                try {
                    auto db = dbClient();
                    if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                    // A private attachment must be an upload owned by the
                    // sender; otherwise a message could reference somebody
                    // else's private file and grant the sender download access.
                    // Public URLs must pass the public-media allowlist.
                    const bool mediaUrlOk = media.empty() || ::utils::MediaCleanup::isPrivateMediaUrl(media) ||
                                            ::utils::MediaCleanup::isAllowedPublicMediaReference(media, false);
                    const bool thumbOk = thumbnailUrl.empty() || ::utils::MediaCleanup::isPrivateMediaUrl(thumbnailUrl) ||
                                         ::utils::MediaCleanup::isAllowedPublicMediaReference(thumbnailUrl, false);
                    if (!mediaUrlOk || !thumbOk ||
                        !::utils::MediaCleanup::ownsPrivateMedia(db, uid, media) ||
                        !::utils::MediaCleanup::ownsPrivateMedia(db, uid, thumbnailUrl)) {
                        done(errorResp(k400BadRequest, "invalid_media"));
                        return;
                    }
                    trx = db->newTransaction();
                    if (!trx) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                    try { trx->execSqlSync("SET LOCAL statement_timeout='8s'"); } catch (...) {}
                auto memberRows = trx->execSqlSync(
                    "SELECT user1_id,user2_id FROM conversations WHERE id=$1 FOR UPDATE", id);
                if (memberRows.empty()) {
                    try { trx->rollback(); } catch (...) {}
                    done(errorResp(k404NotFound, "conversation_not_found"));
                    return;
                }
                const auto u1 = memberRows[0]["user1_id"].as<std::string>();
                const auto u2 = memberRows[0]["user2_id"].as<std::string>();
                if (uid != u1 && uid != u2) {
                    try { trx->rollback(); } catch (...) {}
                    done(errorResp(k403Forbidden, "forbidden"));
                    return;
                }
                std::string msgId;
                long long ts = nowMs();
                long long seq = 0;
                bool duplicate = false;
                if (!idem.empty()) {
                    auto old = trx->execSqlSync(
                        "SELECT id,conversation_seq,timestamp FROM messages "
                        "WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3 LIMIT 1",
                        idem, uid, id);
                    if (!old.empty()) {
                        duplicate = true;
                        msgId = old[0]["id"].as<std::string>();
                        try { seq = old[0]["conversation_seq"].as<long long>(); } catch (...) {}
                        try { ts = old[0]["timestamp"].as<long long>(); } catch (...) {}
                    }
                }
                if (!duplicate) {
                    msgId = drogon::utils::getUuid();
                    auto sr = trx->execSqlSync(
                        "UPDATE conversations SET last_seq=last_seq+1,last_message=$1,"
                        "last_message_at=$2::bigint,updated_at=NOW() WHERE id=$3 RETURNING last_seq",
                        std::string(text.empty() ? "attached" : text), std::to_string(ts), id);
                    if (sr.empty()) {
                        try { trx->rollback(); } catch (...) {}
                        done(errorResp(k409Conflict, "conversation_update_failed"));
                        return;
                    }
                    seq = sr[0]["last_seq"].as<long long>();
                    auto insRow = trx->execSqlSync(
                        "INSERT INTO messages(id,conversation_id,sender_id,message_text,message_type,"
                        "media_url,timestamp,idempotency_key,status,conversation_seq,duration_seconds,"
                        "file_name,file_size,mime_type,thumbnail_url,product_json) "
                        "VALUES($1,$2,$3,$4,$5,$6,$7::bigint,$8,'SENT',$9::bigint,$10,$11,$12::bigint,$13,$14,$15) "
                        "ON CONFLICT (conversation_id, sender_id, idempotency_key) WHERE idempotency_key <> '' DO NOTHING RETURNING id",
                        msgId, id, uid, text, type, media, std::to_string(ts), idem,
                        std::to_string(seq), durationSeconds, fileName, std::to_string(fileSize),
                        mimeType, thumbnailUrl, blobJson);
                    if (insRow.empty() && !idem.empty()) {
                        auto winner = trx->execSqlSync(
                            "SELECT id,conversation_seq,timestamp FROM messages "
                            "WHERE idempotency_key=$1 AND sender_id=$2 AND conversation_id=$3 LIMIT 1",
                            idem, uid, id);
                        if (winner.empty()) {
                            try { trx->rollback(); } catch (...) {}
                            done(errorResp(k409Conflict, "message_send_failed"));
                            return;
                        }
                        duplicate = true;
                        msgId = winner[0]["id"].as<std::string>();
                        try { seq = winner[0]["conversation_seq"].as<long long>(); } catch (...) {}
                        try { ts = winner[0]["timestamp"].as<long long>(); } catch (...) {}
                    }
                }
                // Durable commit BEFORE fan-out/ack: trx.reset() commits
                // asynchronously, so the old code could broadcast and ack a
                // message PostgreSQL then rejected.
                if (!commitAndWaitConv(trx)) {
                    done(errorResp(k503ServiceUnavailable, "message_send_failed"));
                    return;
                }
                const std::string target = (uid == u1) ? u2 : u1;
                ::utils::JsonBuilder out;
                out.beginObj().strField("type", "new_message").strField("conversation_id", id).strField("conversationId", id)
                   .key("message").beginObj().strField("id", msgId).strField("sender_id", uid).strField("senderId", uid);
                // The WebSocket send path includes these; without them the REST
                // broadcast (the only path the Android client actually uses)
                // left every live message with a blank sender name/avatar.
                {
                    std::string sname, savatar;
                    try {
                        auto sr = db->execSqlSync(
                            "SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", uid);
                        if (!sr.empty()) {
                            sname = sr[0]["name"].as<std::string>();
                            savatar = sr[0]["avatar_uri"].as<std::string>();
                        }
                    } catch (...) {}
                    out.strField("sender_name", sname).strField("senderName", sname)
                       .strField("sender_avatar", savatar).strField("senderAvatar", savatar);
                }
                out.strField("text", text).strField("message_type", type).strField("messageType", type)
                   .strField("media_url", media).strField("mediaUrl", media)
                   .intField("durationSeconds", durationSeconds).strField("fileName", fileName)
                   .intField("fileSize", static_cast<long long>(fileSize))
                   .strField("mimeType", mimeType).strField("thumbnailUrl", thumbnailUrl);
                if (isStoredObjectJson(blobJson)) {
                    if (type == "location") out.rawField("location", blobJson);
                    else out.rawField("product", blobJson);
                }
                out.intField("conversation_seq", seq).intField("createdAt", ts).endObj().endObj();
                const std::string encoded = out.take();
                // Duplicate (idempotent retry): the original broadcast
                // already happened — re-sending new_message would
                // double-deliver (the push below was already gated).
                if (!duplicate) {
                    auto fanout = [uid, target, encoded] {
                        ChatWsController::sendToUser(uid, encoded);
                        if (target != uid) ChatWsController::sendToUser(target, encoded);
                    };
                    if (replyLoop) replyLoop->queueInLoop(std::move(fanout));
                    else fanout();
                }
                if (!duplicate) {
                    // The WebSocket path already skips the push for a live recipient.
                    // The REST path did not, so every message cost a DB insert plus
                    // up to 10 sequential FCM HTTPS calls even when the peer was online.
                    if (!ChatWsController::isUserConnected(target)) {
                        // conversations.other_user_name is a single stored column describing
                        // the peer of whoever created the conversation - not the sender of
                        // this message. Passing it through made the push title show the
                        // recipient's own name whenever the recipient sent the message.
                        // Leave it empty so pushChatNotification resolves the real sender
                        // from merchants (one PK lookup, already offloaded).
                        pushChatNotification(uid, target, id,
                                             text.empty() ? std::string("\xF0\x9F\x93\x8E مرفق") : text,
                                             std::string(), std::string());
                    }
                }
                ::utils::JsonBuilder ack;
                ack.beginObj().strField("id", msgId).intField("createdAt", ts).boolField("duplicate", duplicate).intField("conversation_seq", seq).endObj();
                done(::utils::jsonResponse(std::move(ack)));
            } catch (const std::exception& ex) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                LOG_ERROR << "send message failed: " << ex.what();
                done(errorResp(k503ServiceUnavailable, "message_send_failed"));
            } catch (...) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                LOG_ERROR << "send message failed: unknown exception";
                done(errorResp(k503ServiceUnavailable, "message_send_failed"));
            }
        }, std::move(workerCb), std::move(*admissionPtr));
    };
    // Attachment-only messages (voice/image/file with no caption) used to
    // skip moderation entirely. Moderate whatever user-controlled text is
    // available (caption, else file name); media ownership is re-checked in
    // the persistence transaction below.
    // Cheap local pre-moderation gate: the authoritative Redis budget is
    // checked inside the persistence worker, but moderation (provider spend)
    // happens before that. This per-instance counter sheds floods before any
    // provider call; the worker check remains the global authority.
    {
        long long preHits = 0;
        if (!::utils::RedisCache::instance().incrLocalWithTtl("chat:mod:" + uid, 60, preHits) || preHits > 30) {
            cb(errorResp(k429TooManyRequests, "rate_limited"));
            return;
        }
    }
    const std::string modText = !text.empty() ? text : fileName;
    if (!g_ai && !modText.empty()) {
        // No AiService constructed at all: same fail-closed semantics as a
        // provider failure (mirrors Social comments), unless the permissive
        // escape hatch is explicitly on. Previously this skipped moderation
        // and persisted the message unmoderated.
        if (!::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY")) {
            cb(errorResp(k503ServiceUnavailable, "moderation_unavailable"));
            return;
        }
        continuePersistence(std::move(cb));
        return;
    }
    if (g_ai && !modText.empty()) {
        auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
        ::utils::moderateOnPoolAsync(
            "رسالة", "", modText, "ar", 4,
            [continuePersistence, cbHolder](services::ModerationResult mod) mutable {
                if (mod.providerFailed) {
                    if (!::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY")) {
                        if (*cbHolder) (*cbHolder)(errorResp(k503ServiceUnavailable, "moderation_unavailable"));
                        return;
                    }
                } else if (!mod.isSafe) {
                    if (*cbHolder) (*cbHolder)(errorResp(k422UnprocessableEntity, "content_policy_violation"));
                    return;
                }
                if (*cbHolder) continuePersistence(std::move(*cbHolder));
            });
        // moderateOnPoolAsync guarantees exactly one callback invocation
        // (inline on saturation/null provider); no second handling here.
    } else {
        continuePersistence(std::move(cb));
    }
}
void ConversationController::markRead(const drogon::HttpRequestPtr& req,
                                       std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!tryAdmit(cb, admission)) return;
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(id)) { cb(errorResp(k400BadRequest, "invalid_conversation")); return; }
    long long requestedSeq = -1;
    const std::string seqParam = req->getParameter("seq");
    if (!seqParam.empty() && seqParam.size() <= 32) {
        try { requestedSeq = std::stoll(seqParam); } catch (...) { requestedSeq = -1; }
    }
    ::utils::offloadCallback(::utils::WorkerPools::chatPool(),
        [uid, id, requestedSeq](auto&& done) {
            if (!::utils::callerActive(uid)) { done(::utils::accountSuspendedResponse()); return; }
            try {
                auto db = dbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                auto access = db->execSqlSync(
                    "SELECT COALESCE(last_seq,0) AS last_seq FROM conversations "
                    "WHERE id=$1 AND (user1_id=$2 OR user2_id=$2)", id, uid);
                if (access.empty()) { done(errorResp(k403Forbidden, "forbidden")); return; }
                long long lastSeq = 0;
                try { lastSeq = access[0]["last_seq"].as<long long>(); } catch (...) {}
                const long long target = (requestedSeq >= 0 && requestedSeq < lastSeq) ? requestedSeq : lastSeq;
                auto stored = db->execSqlSync(
                    "INSERT INTO conversation_reads(conversation_id,user_id,last_read_seq,updated_at) "
                    "VALUES($1,$2,$3::bigint,NOW()) "
                    "ON CONFLICT(conversation_id,user_id) DO UPDATE SET "
                    "last_read_seq=GREATEST(conversation_reads.last_read_seq,EXCLUDED.last_read_seq),updated_at=NOW() "
                    "RETURNING last_read_seq",
                    id, uid, std::to_string(target));
                long long storedSeq = target;
                if (!stored.empty() && !stored[0]["last_read_seq"].isNull()) {
                    try { storedSeq = stored[0]["last_read_seq"].as<long long>(); } catch (...) {}
                }
                // Real remaining unread count (0 only when actually caught
                // up): a partial mark-read (seq < last_seq) must report the
                // messages still unread, not a hard-coded 0.
                long long unreadRemaining = 0;
                {
                    auto cnt = db->execSqlSync(
                        "SELECT COUNT(*) AS n FROM messages WHERE conversation_id=$1 "
                        "AND sender_id<>$2 AND conversation_seq>$3::bigint",
                        id, uid, std::to_string(storedSeq));
                    if (!cnt.empty() && !cnt[0]["n"].isNull()) {
                        try { unreadRemaining = cnt[0]["n"].as<long long>(); } catch (...) {}
                    }
                }
                ::utils::JsonBuilder out;
                out.beginObj().intField("unreadCount", unreadRemaining).intField("last_read_seq", storedSeq).endObj();
                done(::utils::jsonResponse(std::move(out)));
            } catch (...) { done(errorResp(k503ServiceUnavailable, "mark_read_failed")); }
        }, std::move(cb), std::move(admission));
}
void ConversationController::getOrCreate(const drogon::HttpRequestPtr& req,
                                          std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string userId) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!tryAdmit(cb, admission)) return;
    const auto uid = uidFrom(req);
    if (uid.empty()) { cb(errorResp(k401Unauthorized, "unauthorized")); return; }
    if (!validId(userId) || userId == uid) { cb(errorResp(k400BadRequest, "invalid_user")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::chatPool(),
        [uid, userId](auto&& done) {
            if (!::utils::callerActive(uid)) { done(::utils::accountSuspendedResponse()); return; }
            try {
                auto db = dbClient();
                if (!db) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                auto target = db->execSqlSync(
                    "SELECT id,name,COALESCE(avatar_uri,'') AS avatar_uri FROM merchants "
                    "WHERE id=$1 AND is_banned=false", userId);
                if (target.empty()) { done(errorResp(k404NotFound, "user_not_found")); return; }
                const std::string a = std::min(uid, userId);
                const std::string b = std::max(uid, userId);
                auto trx = db->newTransaction();
                if (!trx) { done(errorResp(k503ServiceUnavailable, "database_unavailable")); return; }
                try { trx->execSqlSync("SET LOCAL statement_timeout='8s'"); } catch (...) {}
                std::string conv;
                try {
                    conv = drogon::utils::getUuid();
                    auto inserted = trx->execSqlSync(
                        "INSERT INTO conversations(id,user1_id,user2_id) "
                        "VALUES($1,$2,$3) "
                        "ON CONFLICT (LEAST(user1_id,user2_id), GREATEST(user1_id,user2_id)) DO NOTHING "
                        "RETURNING id",
                        conv, a, b);
                    if (!inserted.empty()) {
                        conv = inserted[0]["id"].as<std::string>();
                    } else {
                        auto persisted = trx->execSqlSync(
                            "SELECT id FROM conversations "
                            "WHERE LEAST(user1_id,user2_id)=LEAST($1::text,$2::text) "
                            "AND GREATEST(user1_id,user2_id)=GREATEST($1::text,$2::text) LIMIT 1", a, b);
                        if (persisted.empty()) {
                            try { trx->rollback(); } catch (...) {}
                            done(errorResp(k409Conflict, "conversation_create_failed"));
                            return;
                        }
                        conv = persisted[0]["id"].as<std::string>();
                    }
                } catch (const drogon::orm::DrogonDbException& e) {
                    LOG_ERROR << "getOrCreate conversation db error: " << e.base().what();
                    try { trx->rollback(); } catch (...) {}
                    done(errorResp(k503ServiceUnavailable, "conversation_create_failed"));
                    return;
                } catch (...) {
                    try { trx->rollback(); } catch (...) {}
                    done(errorResp(k503ServiceUnavailable, "conversation_create_failed"));
                    return;
                }
                if (!commitAndWaitConv(trx)) {
                    done(errorResp(k503ServiceUnavailable, "conversation_create_failed"));
                    return;
                }
                ::utils::JsonBuilder out;
                out.beginObj().strField("conversationId", conv).strField("otherUserId", userId)
                   .strField("otherUserName", target[0]["name"].as<std::string>())
                   .strField("otherUserAvatar", target[0]["avatar_uri"].as<std::string>())
                   .boolField("otherUserOnline", ChatWsController::isUserConnected(userId)).endObj();
                done(::utils::jsonResponse(std::move(out)));
            } catch (...) { done(errorResp(k503ServiceUnavailable, "conversation_create_failed")); }
        }, std::move(cb), std::move(admission));
}

