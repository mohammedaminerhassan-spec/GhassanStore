#include "SocialController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/Cache.h"
#include "../services/FcmService.h"
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
using namespace drogon;

// P1 FIX: g_jwt/g_fcm declared in utils/Globals.h — no per-file re-extern.

std::string SocialController::extractUserId(const HttpRequestPtr& req) {
    if (!g_jwt) return "";
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    return "";
}

static long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}

// Senior 50k fix: كلشي async — لا يبلوك request thread أبداً
// قبل: INSERT sync كان يبلوك 5ms * 50k = انهيار. الآن enqueue فوري => request يرجع في <1ms
// Deep-link extras: actor/reel/product ids bach Android notification tap
// ydi nichan (profile/reel/product/chat). type LOWERCASE contract m3a app.
static void pushNotification(const std::string& userId, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson = "") {
    std::string uid = userId, t=title, b=body, ty=type, ex=extraJson;
    ::utils::WorkerPools::notificationPool().enqueue([uid,t,b,ty,ex]{
        try {
            auto db = g_db;
            if (db) {
                Json::Value meta; meta["type"] = ty;
                Json::StreamWriterBuilder wb; wb["indentation"] = "";
                try {
                    db->execSqlSync(
                        "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
                        drogon::utils::getUuid(), uid, t, b, ty, Json::writeString(wb, meta));
                } catch (...) {}
            }
            // P1.4 FIX: Multi-device FCM dispatch
            std::vector<std::string> tokens;
            try {
                // P0 FIX: copy g_db to local (avoid TOCTOU/null deref off-loop).
                auto db = g_db; if (!db) return;
                auto r1 = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1", uid);
                for (auto &row : r1) {
                    std::string tok = row["token"].as<std::string>();
                    if (!tok.empty()) tokens.push_back(tok);
                }
            } catch (...) {
                // Notification delivery uses push_tokens exclusively.
                // Legacy merchants.fcm_token is intentionally not a fallback because
                // it breaks multi-device semantics and can reintroduce stale tokens.
            }
            if (g_fcm) {
                for (const auto& tok : tokens) {
                    g_fcm->sendToToken(tok, t, b, ty, ex);
                }
            }
        } catch (...) {}
    });
}

static void unauthorized(std::function<void(const HttpResponsePtr&)>& cb) {
    // P0 FIX: previously empty 401 body broke the Android JSON contract
    // (every other endpoint returns JSON). Now consistent {error}.
    Json::Value e; e["error"] = "unauthorized";
    auto r = HttpResponse::newHttpJsonResponse(e);
    r->setStatusCode(k401Unauthorized);
    cb(r);
}

// ── POST /api/v1/users/follow {following_id} ──
void SocialController::follow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->followBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void SocialController::followBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    auto j = req->getJsonObject();
    std::string target = j ? (*j).get("following_id","").asString() : "";
    if (target.empty()) target = j ? (*j).get("user_id","").asString() : "";
    if (target.empty() || target == me) {
        Json::Value e; e["error"]="invalid following_id";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db;
        // Pre-validate target exists → 400 instead of FK 500
        auto exists = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1", target);
        if (exists.empty()) {
            Json::Value e; e["error"]="user not found";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        std::string fid = me + "_" + target;
        db->execSqlSync(
            "WITH ins AS ("
            " INSERT INTO followers (id,follower_id,following_id,created_at) VALUES ($1,$2,$3,$4::bigint)"
            " ON CONFLICT (id) DO NOTHING RETURNING id"
            ")"
            " UPDATE merchants SET followers_count = followers_count + 1"
            " WHERE id = $3 AND EXISTS (SELECT 1 FROM ins)",
            fid, me, target, std::to_string(nowMs()));
        // Notification to target — with deep-link extras (actor_id/name/avatar)
        // bach tap ydi l profile. type lowercase contract m3a Android.
        std::string myName = me, myAvatar;
        try {
            auto nres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", me);
            if (!nres.empty()) { myName = nres[0]["name"].as<std::string>(); myAvatar = nres[0]["avatar_uri"].as<std::string>(); }
        } catch (...) {}
        Json::Value fex; fex["actor_id"] = me; fex["actor_name"] = myName; fex["actor_avatar"] = myAvatar;
        { Json::StreamWriterBuilder fwb; fwb["indentation"] = "";
          pushNotification(target, myName, myName + " بدأ يتابعك ✓", "follow", Json::writeString(fwb, fex)); }
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── DELETE /api/v1/users/follow/{id} ──
void SocialController::unfollow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->unfollowBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void SocialController::unfollowBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        auto db = g_db;
        db->execSqlSync(
            "WITH del AS ("
            " DELETE FROM followers WHERE follower_id=$1 AND following_id=$2"
            " RETURNING id"
            ")"
            " UPDATE merchants SET followers_count = GREATEST(followers_count - 1, 0)"
            " WHERE id = $2 AND EXISTS (SELECT 1 FROM del)",
            me, id);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /api/v1/users/following — ids I follow ──
void SocialController::following(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->followingBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void SocialController::followingBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    // P1: bound the fan-out (celebrity accounts) + paginate instead of one unbounded dump.
    int limit = 5000, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 5000);
    offset = std::clamp(offset, 0, 100000);
    try {
        auto db = g_db;
        auto res = db->execSqlSync("SELECT following_id FROM followers WHERE follower_id=$1 LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset), me);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) arr.append(row["following_id"].as<std::string>());
        Json::Value out; out["following"] = arr;
        out["count"] = (int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// Shared implementation
static void listNotificationsFor(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>& cb) {
    std::string me;
    if (g_jwt) {
        std::string auth = req->getHeader("Authorization");
        if (auth.rfind("Bearer ", 0) == 0) me = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (me.empty()) {
        // P2 FIX: جسم فارغ كان يكسر عقد JSON في أندرويد (نفس إصلاح السطر ~71).
        Json::Value e; e["error"] = "unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(e);
        r->setStatusCode(k401Unauthorized);
        cb(r);
        return;
    }
    // P3: pagination إضافية (الافتراضي 100/0 = السلوك القديم حرفياً).
    int limit = 100, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 100);
    offset = std::clamp(offset, 0, 100000);
    try {
        auto db = g_db;
        auto res = db->execSqlSync(
            "SELECT id,title,body,type,is_read,created_at FROM notifications WHERE user_id=$1 ORDER BY created_at DESC LIMIT " + std::to_string(limit + 1) + " OFFSET " + std::to_string(offset), me);
        const bool hasMore = res.size() > static_cast<size_t>(limit);
        Json::Value arr(Json::arrayValue);
        for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) {
            auto row = res[i];
            Json::Value n;
            n["id"]=row["id"].as<std::string>();
            n["title"]=row["title"].as<std::string>();
            n["body"]=row["body"].as<std::string>();
            n["type"]=row["type"].as<std::string>();
            // P1: try native bool first (driver-dependent), fall back to PG "t"/"true"/"1" text form.
            try {
                n["is_read"] = row["is_read"].as<bool>();
            } catch (...) {
                try {
                    const std::string s = row["is_read"].as<std::string>();
                    n["is_read"] = (s == "t" || s == "true" || s == "1");
                } catch (...) { n["is_read"] = false; }
            }
            try { n["created_at"]=Json::Int64(row["created_at"].as<long long>()); } catch (...) {}
            arr.append(n);
        }
        Json::Value out; out["notifications"]=arr; out["count"]=(int)arr.size(); out["hasMore"]=hasMore;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// GET /api/ai/notifications/{merchantId} — JWT user wins over path id
void SocialController::notificationsById(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->notificationsByIdBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void SocialController::notificationsByIdBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string) {
    listNotificationsFor(req, cb);
}

// GET /api/v1/_notifications — no path params (separate handler, no placeholder binding)
void SocialController::notificationsList(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->notificationsListBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void SocialController::notificationsListBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    listNotificationsFor(req, cb);
}

// ── POST /notifications/{id}/read ──
void SocialController::markRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->markReadBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void SocialController::markReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        auto db = g_db; if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE id=$1 AND user_id=$2", id, me);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /notifications/read-all ──
void SocialController::markAllRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->markAllReadBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void SocialController::markAllReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        auto db = g_db; if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE user_id=$1", me);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /reels/{id}/comments ──
void SocialController::listComments(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->listCommentsBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb));
}

void SocialController::listCommentsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    // P3: pagination إضافية (الافتراضي 200/0 = السلوك القديم حرفياً).
    int limit = 200, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 200);
    offset = std::clamp(offset, 0, 100000);
    try {
        // Only visible, non-deleted reels expose comments (pending-moderation hidden).
        auto res = g_db->execSqlSync(
            "SELECT c.id,c.reel_id,c.merchant_id,c.merchant_name,c.merchant_avatar,c.comment_text,c.image_url,c.timestamp FROM comments c "
            "JOIN reels r ON r.id=c.reel_id WHERE c.reel_id=$1 AND r.is_visible=true AND r.is_deleted=false "
            "ORDER BY c.timestamp ASC LIMIT " + std::to_string(limit + 1) + " OFFSET " + std::to_string(offset),
            reelId);
        const bool hasMore = res.size() > static_cast<size_t>(limit);
        Json::Value arr(Json::arrayValue);
        for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) {
            auto row = res[i];
            Json::Value c;
            c["id"]=row["id"].as<std::string>();
            c["reel_id"]=row["reel_id"].as<std::string>();
            c["merchant_id"]=row["merchant_id"].as<std::string>();
            c["merchant_name"]=row["merchant_name"].as<std::string>();
            try { c["merchant_avatar"]=row["merchant_avatar"].as<std::string>(); } catch (...) {}
            c["text"]=row["comment_text"].as<std::string>();
            try { c["image_url"]=row["image_url"].as<std::string>(); } catch (...) { c["image_url"]=""; }
            try { c["timestamp"]=Json::Int64(row["timestamp"].as<long long>()); } catch (...) {}
            arr.append(c);
        }
        Json::Value out; out["comments"]=arr; out["count"]=(int)arr.size(); out["hasMore"]=hasMore;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /reels/{id}/comments {text} ──
void SocialController::addComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->addCommentBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb));
}

void SocialController::addCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    auto j = req->getJsonObject();
    std::string text = j ? (*j).get("text","").asString() : "";
    if (text.empty()) text = j ? (*j).get("comment","").asString() : "";
    std::string imageUrl = j ? (*j).get("image_url","").asString() : "";
    if (imageUrl.empty() && j) imageUrl = (*j).get("imageUrl","").asString();
    if ((text.empty() && imageUrl.empty()) || text.size() > 2000) {
        Json::Value e; e["error"]="invalid: provide text or image";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db;
        // Root-cause fix: commenting on a missing reel violated the FK and
        // surfaced as 500. Return 404 like every other lookup.
        auto rex = db->execSqlSync("SELECT 1 FROM reels WHERE id=$1 AND is_deleted=false", reelId);
        if (rex.empty()) { Json::Value e; e["error"]="reel_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        std::string myName = me, avatar = "";
        auto mres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') as avatar_uri FROM merchants WHERE id=$1", me);
        if (!mres.empty()) { myName = mres[0]["name"].as<std::string>(); avatar = mres[0]["avatar_uri"].as<std::string>(); }
        std::string cid = drogon::utils::getUuid();
        long ts = nowMs();
        db->execSqlSync(
            "INSERT INTO comments (id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,image_url,timestamp) VALUES ($1,$2,$3,$4,$5,$6,$7,$8::bigint)",
            cid, reelId, me, myName, avatar, text, imageUrl, std::to_string(ts));

        // Notify reel owner (UTF-8 safe truncation: substr may split multi-byte).
        auto rres = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1", reelId);
        if (!rres.empty()) {
            std::string ownerId = rres[0]["merchant_id"].as<std::string>();
            if (ownerId != me) {
                std::string preview = text.empty() ? (myName + ": صورة") : (myName + ": " + text);
                // Truncate by characters (not bytes) to keep UTF-8 valid.
                size_t count = 0, cut = preview.size();
                for (size_t i = 0; i < preview.size();) {
                    unsigned char c = static_cast<unsigned char>(preview[i]);
                    size_t len = (c < 0x80) ? 1 : ((c >> 5) == 0x6) ? 2 : ((c >> 4) == 0xE) ? 3 : 4;
                    if (count >= 60) { cut = i; break; }
                    i += len; ++count;
                }
                pushNotification(ownerId, "تعليق جديد", preview.substr(0, cut), "comment",
                    [&]{ Json::Value x; x["reel_id"]=reelId; x["actor_id"]=me; x["actor_name"]=myName; x["actor_avatar"]=avatar;
                        Json::StreamWriterBuilder wb; wb["indentation"]=""; return Json::writeString(wb, x); }());
            }
        }

        Json::Value out;
        out["id"]=cid; out["reel_id"]=reelId; out["merchant_id"]=me; out["merchant_name"]=myName;
        out["merchant_avatar"]=avatar; out["text"]=text; out["image_url"]=imageUrl; out["timestamp"]=Json::Int64(ts);
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /reels/{id}/like {liked: bool} ── with dedup (P1 fix)
void SocialController::likeReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->likeReelBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb));
}

void SocialController::likeReelBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }

    auto j = req->getJsonObject();
    const bool liked = j ? (*j).get("liked", true).asBool() : true;

    try {
        auto db = g_db;
        // Root-cause fix: liking a missing reel silently returned 0/liked
        // instead of 404 (and unliking it the same). Check first.
        auto rex = db->execSqlSync("SELECT 1 FROM reels WHERE id=$1 AND is_deleted=false", reelId);
        if (rex.empty()) { Json::Value e; e["error"]="reel_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        int count = 0;
        bool stateChanged = false;

        if (liked) {
            /*
             * Hot-path rule: do not COUNT(*) all likes on every click.
             *
             * The unique (reel_id, user_id) constraint gives us idempotency.
             * The CTE performs the insert only when the user did not already
             * like the reel, and the UPDATE increments the denormalized counter
             * only for that successful insert. Both statements are part of the
             * same SQL command and are concurrency-safe at the database level.
             */
            auto changed = db->execSqlSync(
                "WITH inserted AS ("
                " INSERT INTO reel_likes (id,reel_id,user_id) VALUES ($1,$2,$3)"
                " ON CONFLICT (reel_id,user_id) DO NOTHING RETURNING reel_id"
                ")"
                " UPDATE reels SET likes_count = likes_count + 1"
                " WHERE id IN (SELECT reel_id FROM inserted)"
                " RETURNING likes_count",
                drogon::utils::getUuid(), reelId, me);

            stateChanged = !changed.empty();
            if (stateChanged) {
                count = changed[0]["likes_count"].as<int>();
            } else {
                // Idempotent duplicate like: return the current authoritative counter.
                auto current = db->execSqlSync(
                    "SELECT likes_count FROM reels WHERE id=$1", reelId);
                if (current.empty()) {
                    cb(HttpResponse::newHttpJsonResponse(Json::Value(Json::objectValue)));
                    return;
                }
                count = current[0]["likes_count"].as<int>();
            }
        } else {
            /*
             * Unlike mirrors the like operation: DELETE is idempotent and the
             * counter is decremented only when a row was actually deleted.
             * This avoids both COUNT(*) scans and negative drift under retries.
             */
            auto changed = db->execSqlSync(
                "WITH deleted AS ("
                " DELETE FROM reel_likes WHERE reel_id=$1 AND user_id=$2"
                " RETURNING reel_id"
                ")"
                " UPDATE reels SET likes_count = GREATEST(likes_count - 1, 0)"
                " WHERE id IN (SELECT reel_id FROM deleted)"
                " RETURNING likes_count",
                reelId, me);

            stateChanged = !changed.empty();
            if (stateChanged) {
                count = changed[0]["likes_count"].as<int>();
            } else {
                auto current = db->execSqlSync(
                    "SELECT likes_count FROM reels WHERE id=$1", reelId);
                count = current.empty() ? 0 : current[0]["likes_count"].as<int>();
            }
        }

        // Notifications are emitted only when the social state actually changed.
        if (stateChanged && liked) {
            auto owner = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1", reelId);
            if (!owner.empty()) {
                const std::string ownerId = owner[0]["merchant_id"].as<std::string>();
                if (ownerId != me) {
                    std::string likerName = me, likerAvatar;
                    try {
                        auto lr = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", me);
                        if (!lr.empty()) { likerName = lr[0]["name"].as<std::string>(); likerAvatar = lr[0]["avatar_uri"].as<std::string>(); }
                    } catch (...) {}
                    Json::Value lx; lx["reel_id"]=reelId; lx["actor_id"]=me; lx["actor_name"]=likerName; lx["actor_avatar"]=likerAvatar;
                    Json::StreamWriterBuilder lwb; lwb["indentation"]="";
                    pushNotification(ownerId, "إعجاب جديد ❤️", likerName + " أعجب بـ ريلزك", "like", Json::writeString(lwb, lx));
                }
            }
        }

        Json::Value out;
        out["likes_count"] = count;
        out["liked"] = liked;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = "internal_error"; /* internal exception intentionally not returned to client */
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k500InternalServerError);
        cb(r);
    }
}

// ── GET /api/v1/users — paginated merchants discovery ──
void SocialController::listMerchants(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->listMerchantsBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void SocialController::listMerchantsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // PII guard: merchant discovery requires a valid session. Email/phone are
    // only returned for the caller's own row; other rows omit them.
    const std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    if (page < 1) page = 1;
    if (page > 10000) page = 10000;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    // P0 FIX: long long offset (int overflow on deep pages) + clamp page 1..10000 like AdminController.
    long long offset = (static_cast<long long>(page) - 1) * limit;
    try {
        auto db = g_db;
        // NEVER expose password_hash / fcm_token — paginated to prevent 500-row dump
        auto res = db->execSqlSync(
            "SELECT id,name,email,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
            " COALESCE(cover_uri,'') AS cover_uri,followers_count,products_count,reels_count,"
            " is_verified,is_banned,has_subscription,created_at"
            " FROM merchants WHERE is_banned=FALSE ORDER BY created_at DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset));
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value m;
            m["id"]=row["id"].as<std::string>();
            m["name"]=row["name"].as<std::string>();
            const bool isSelf = (m["id"].asString() == me);
            if (isSelf) {
                try { m["email"]=row["email"].as<std::string>(); } catch (...) {}
                try { m["phone"]=row["phone"].as<std::string>(); } catch (...) {}
            }
            try { m["avatar_uri"]=row["avatar_uri"].as<std::string>(); } catch (...) {}
            try { m["cover_uri"]=row["cover_uri"].as<std::string>(); } catch (...) {}
            try { m["followers_count"]=row["followers_count"].as<int>(); } catch (...) { m["followers_count"]=0; }
            try { m["products_count"]=row["products_count"].as<int>(); } catch (...) { m["products_count"]=0; }
            try { m["reels_count"]=row["reels_count"].as<int>(); } catch (...) { m["reels_count"]=0; }
            // P2 FIX: جرّب bool الأصلي أولاً (نفس نمط الإشعارات) — المقارنة النصية
            // وحدها كانت ترمي false خطأً عندما يرجع السائق bool.
            try { m["is_verified"]=row["is_verified"].as<bool>(); } catch (...) { try { m["is_verified"]=row["is_verified"].as<std::string>()=="t"||row["is_verified"].as<std::string>()=="true"||row["is_verified"].as<std::string>()=="1"; } catch (...) { m["is_verified"]=false; } }
            try { m["has_subscription"]=row["has_subscription"].as<bool>(); } catch (...) { try { m["has_subscription"]=row["has_subscription"].as<std::string>()=="t"||row["has_subscription"].as<std::string>()=="true"||row["has_subscription"].as<std::string>()=="1"; } catch (...) { m["has_subscription"]=false; } }
            arr.append(m);
        }
        Json::Value out; out["users"]=arr; out["count"]=(int)arr.size();
        out["page"]=page; out["limit"]=limit;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── DELETE /api/v1/notifications/{id} (owner only) ──
void SocialController::deleteNotification(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->deleteNotificationBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void SocialController::deleteNotificationBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto res = g_db->execSqlSync("DELETE FROM notifications WHERE id=$1 AND user_id=$2 RETURNING id", id, me);
        if (res.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (...) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}