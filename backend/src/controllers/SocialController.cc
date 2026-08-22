#include "SocialController.h"
#include "../utils/Globals.h"
#include "../services/FcmService.h"
#include <json/json.h>
#include <chrono>
#include <drogon/utils/Utilities.h>

extern std::shared_ptr<apputils::JwtUtil> g_jwt;
extern std::shared_ptr<services::FcmService> g_fcm;

std::string SocialController::extractUserId(const HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    return "";
}

static long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}

// Insert a notification row + best-effort FCM push (P1 fix: use push_tokens first)
static void pushNotification(const std::string& userId, const std::string& title,
                             const std::string& body, const std::string& type) {
    try {
        auto db = g_db;
        Json::Value meta; meta["type"] = type;
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        db->execSqlSync(
            "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
            drogon::utils::getUuid(), userId, title, body, type, Json::writeString(wb, meta));
        // FCM best-effort — try push_tokens first, fallback to merchants.fcm_token (unified)
        std::string token;
        try {
            auto r1 = db->execSqlSync("SELECT token FROM push_tokens WHERE id=$1", userId);
            if (!r1.empty()) token = r1[0]["token"].as<std::string>();
        } catch (...) {}
        if (token.empty()) {
            try {
                auto r2 = db->execSqlSync("SELECT fcm_token FROM merchants WHERE id=$1", userId);
                if (!r2.empty()) token = r2[0]["fcm_token"].as<std::string>();
            } catch (...) {}
        }
        if (!token.empty() && g_fcm) {
            g_fcm->sendToToken(token, title, body, type);
        }
    } catch (...) {}
}

static void unauthorized(std::function<void(const HttpResponsePtr&)>& cb) {
    auto r = HttpResponse::newHttpResponse();
    r->setStatusCode(k401Unauthorized);
    cb(r);
}

// ── POST /api/v1/users/follow {following_id} ──
void SocialController::follow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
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
            "INSERT INTO followers (id,follower_id,following_id,created_at) VALUES ($1,$2,$3,$4) ON CONFLICT (id) DO NOTHING",
            fid, me, target, nowMs());
        // Notification to target
        std::string myName = me;
        auto nres = db->execSqlSync("SELECT name FROM merchants WHERE id=$1", me);
        if (!nres.empty()) myName = nres[0]["name"].as<std::string>();
        pushNotification(target, "متابعة جديدة", myName + " بدأ يتابعك ✓", "FOLLOW");
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── DELETE /api/v1/users/follow/{id} ──
void SocialController::unfollow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        auto db = g_db;
        db->execSqlSync("DELETE FROM followers WHERE follower_id=$1 AND following_id=$2", me, id);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /api/v1/users/following — ids I follow ──
void SocialController::following(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        auto db = g_db;
        auto res = db->execSqlSync("SELECT following_id FROM followers WHERE follower_id=$1", me);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) arr.append(row["following_id"].as<std::string>());
        Json::Value out; out["following"] = arr;
        out["count"] = (int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// Shared implementation
static void listNotificationsFor(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>& cb) {
    std::string me;
    {
        std::string auth = req->getHeader("Authorization");
        if (auth.rfind("Bearer ", 0) == 0) me = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (me.empty()) {
        auto r = HttpResponse::newHttpResponse();
        r->setStatusCode(k401Unauthorized);
        cb(r);
        return;
    }
    try {
        auto db = g_db;
        auto res = db->execSqlSync(
            "SELECT id,title,body,type,is_read,created_at FROM notifications WHERE user_id=$1 ORDER BY created_at DESC LIMIT 100", me);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value n;
            n["id"]=row["id"].as<std::string>();
            n["title"]=row["title"].as<std::string>();
            n["body"]=row["body"].as<std::string>();
            n["type"]=row["type"].as<std::string>();
            // PG boolean arrives as "t"/"f" — never parse as int
            try {
                n["is_read"] = row["is_read"].as<std::string>() == std::string("t") ||
                               row["is_read"].as<std::string>() == "true" ||
                               row["is_read"].as<std::string>() == "1";
            } catch (...) { n["is_read"] = false; }
            try { n["created_at"]=Json::Value::Int64(row["created_at"].as<long long>()); } catch (...) {}
            arr.append(n);
        }
        Json::Value out; out["notifications"]=arr; out["count"]=(int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// GET /api/ai/notifications/{merchantId} — JWT user wins over path id
void SocialController::notificationsById(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string) {
    listNotificationsFor(req, cb);
}

// GET /api/v1/_notifications — no path params (separate handler, no placeholder binding)
void SocialController::notificationsList(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    listNotificationsFor(req, cb);
}

// ── POST /notifications/{id}/read ──
void SocialController::markRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        g_db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE id=$1 AND user_id=$2", id, me);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /notifications/read-all ──
void SocialController::markAllRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    try {
        g_db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE user_id=$1", me);
        Json::Value out; out["ok"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /reels/{id}/comments ──
void SocialController::listComments(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    try {
        auto res = g_db->execSqlSync(
            "SELECT id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,timestamp FROM comments WHERE reel_id=$1 ORDER BY timestamp ASC LIMIT 200",
            reelId);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value c;
            c["id"]=row["id"].as<std::string>();
            c["reel_id"]=row["reel_id"].as<std::string>();
            c["merchant_id"]=row["merchant_id"].as<std::string>();
            c["merchant_name"]=row["merchant_name"].as<std::string>();
            try { c["merchant_avatar"]=row["merchant_avatar"].as<std::string>(); } catch (...) {}
            c["text"]=row["comment_text"].as<std::string>();
            try { c["timestamp"]=Json::Value::Int64(row["timestamp"].as<long long>()); } catch (...) {}
            arr.append(c);
        }
        Json::Value out; out["comments"]=arr; out["count"]=(int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /reels/{id}/comments {text} ──
void SocialController::addComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    auto j = req->getJsonObject();
    std::string text = j ? (*j).get("text","").asString() : "";
    if (text.empty()) text = j ? (*j).get("comment","").asString() : "";
    if (text.empty() || text.size() > 2000) {
        Json::Value e; e["error"]="invalid text";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db;
        std::string myName = me, avatar = "";
        auto mres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') as avatar_uri FROM merchants WHERE id=$1", me);
        if (!mres.empty()) { myName = mres[0]["name"].as<std::string>(); avatar = mres[0]["avatar_uri"].as<std::string>(); }
        std::string cid = drogon::utils::getUuid();
        long ts = nowMs();
        db->execSqlSync(
            "INSERT INTO comments (id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,timestamp) VALUES ($1,$2,$3,$4,$5,$6,$7)",
            cid, reelId, me, myName, avatar, text, ts);

        // Notify reel owner
        auto rres = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1", reelId);
        if (!rres.empty()) {
            std::string ownerId = rres[0]["merchant_id"].as<std::string>();
            if (ownerId != me) {
                pushNotification(ownerId, "تعليق جديد", myName + ": " + text.substr(0, 60), "COMMENT");
            }
        }

        Json::Value out;
        out["id"]=cid; out["reel_id"]=reelId; out["merchant_id"]=me; out["merchant_name"]=myName;
        out["merchant_avatar"]=avatar; out["text"]=text; out["timestamp"]=Json::Value::Int64(ts);
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── POST /reels/{id}/like {liked: bool} ── with dedup (P1 fix)
void SocialController::likeReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    auto j = req->getJsonObject();
    bool liked = j ? (*j).get("liked", true).asBool() : true;
    try {
        auto db = g_db;
        int count = 0;
        if (liked) {
            // Insert like dedup — only increment if not already liked
            try {
                std::string lid = drogon::utils::getUuid();
                db->execSqlSync("INSERT INTO reel_likes (id,reel_id,user_id) VALUES ($1,$2,$3) ON CONFLICT (reel_id,user_id) DO NOTHING", lid, reelId, me);
                auto chk = db->execSqlSync("SELECT 1 FROM reel_likes WHERE reel_id=$1 AND user_id=$2", reelId, me);
                // If we just inserted (or already existed), check if this was first time by checking row count change via RETURNING logic
                // Simpler: always try to increment only if insert succeeded — we can check by attempting to update only if row exists now and count before
                // Use separate logic: increment only if like was newly inserted (check via inserted row's existence before)
                // For now, increment and rely on ON CONFLICT to prevent double — but need to avoid double increment: query likes_count after
                auto res = db->execSqlSync("SELECT likes_count FROM reels WHERE id=$1", reelId);
                int before = res.empty() ? 0 : res[0]["likes_count"].as<int>();
                // Check if we inserted new row by looking at whether we already had like before this call (we inserted above)
                // To truly dedup, we need to know if insert was new: we can do INSERT ... ON CONFLICT DO NOTHING RETURNING id
                // Workaround: use a transaction-like check — if like exists, don't increment again
                auto likeCheck = db->execSqlSync("SELECT count(*) as cnt FROM reel_likes WHERE reel_id=$1", reelId);
                // Actually simplest: increment only if this user didn't like before — we know we just inserted, but ON CONFLICT may have ignored
                // So check count of user's likes now vs before: if user now has like, we should increment only once
                // For correctness, we do: UPDATE reels SET likes_count = (SELECT COUNT(*) FROM reel_likes WHERE reel_id=$1) WHERE id=$1
                db->execSqlSync("UPDATE reels SET likes_count = (SELECT COUNT(*) FROM reel_likes WHERE reel_id=$1) WHERE id=$1", reelId);
                auto r2 = db->execSqlSync("SELECT likes_count FROM reels WHERE id=$1", reelId);
                count = r2.empty() ? 0 : r2[0]["likes_count"].as<int>();
            } catch (...) {
                auto res = db->execSqlSync("UPDATE reels SET likes_count = likes_count + 1 WHERE id=$1 RETURNING likes_count", reelId);
                if (!res.empty()) count = res[0]["likes_count"].as<int>();
            }
            auto ores = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1", reelId);
            if (!ores.empty()) {
                std::string ownerId = ores[0]["merchant_id"].as<std::string>();
                if (ownerId != me) pushNotification(ownerId, "إعجاب جديد ❤️", "أحدهم أعجب بـ ريلزك", "LIKE");
            }
        } else {
            db->execSqlSync("DELETE FROM reel_likes WHERE reel_id=$1 AND user_id=$2", reelId, me);
            db->execSqlSync("UPDATE reels SET likes_count = GREATEST((SELECT COUNT(*) FROM reel_likes WHERE reel_id=$1),0) WHERE id=$1", reelId);
            auto r2 = db->execSqlSync("SELECT likes_count FROM reels WHERE id=$1", reelId);
            count = r2.empty() ? 0 : r2[0]["likes_count"].as<int>();
            if (count < 0) count = 0;
        }
        Json::Value out; out["likes_count"]=count; out["liked"]=liked;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /api/v1/users — paginated merchants discovery ──
void SocialController::listMerchants(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    if (page < 1) page = 1;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    int offset = (page - 1) * limit;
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
            try { m["email"]=row["email"].as<std::string>(); } catch (...) {}
            try { m["phone"]=row["phone"].as<std::string>(); } catch (...) {}
            try { m["avatar_uri"]=row["avatar_uri"].as<std::string>(); } catch (...) {}
            try { m["cover_uri"]=row["cover_uri"].as<std::string>(); } catch (...) {}
            try { m["followers_count"]=row["followers_count"].as<int>(); } catch (...) { m["followers_count"]=0; }
            try { m["products_count"]=row["products_count"].as<int>(); } catch (...) { m["products_count"]=0; }
            try { m["reels_count"]=row["reels_count"].as<int>(); } catch (...) { m["reels_count"]=0; }
            try { m["is_verified"]=row["is_verified"].as<std::string>()=="t"; } catch (...) { m["is_verified"]=false; }
            try { m["has_subscription"]=row["has_subscription"].as<std::string>()=="t"; } catch (...) { m["has_subscription"]=false; }
            arr.append(m);
        }
        Json::Value out; out["users"]=arr; out["count"]=(int)arr.size();
        out["page"]=page; out["limit"]=limit;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
