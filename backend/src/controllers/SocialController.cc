#include "SocialController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/WorkerPools.h"
#include "../utils/Cache.h"
#include "../utils/MediaCleanup.h"
#include "../utils/ModerationRunner.h"
#include "../services/FcmService.h"
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <mutex>
#include <unordered_map>
#include <vector>
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
#include "../services/AiService.h"
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
using namespace drogon;
std::string SocialController::extractUserId(const HttpRequestPtr& req) {
    if (!g_jwt) return "";
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0) return "";
    const std::string token = auth.substr(7);
    if (token.empty() || token.size() > 8192) return "";
    return g_jwt->verifyAccessToken(token);
}
static long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}
static drogon::orm::DbClientPtr resolveDb() {
    auto db = g_db;
    if (db) return db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
class ActionLimiter {
public:
    using steady_time = std::chrono::steady_clock::time_point;
    bool allow(const std::string& key, int cap, std::chrono::seconds window) {
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        // Sweep every 32 calls (not 64) to bound memory under high concurrency.
        if (++sweep_ >= 32) {
            sweep_ = 0;
            // Erase entries whose last activity is older than the window + 60s
            // grace. This covers BOTH inactive users (old last_hit) AND active
            // users whose sliding window has fully expired (all timestamps are
            // old). Previously only entries idle for > 5 min were evicted, so
            // an active user with an expired window was never cleaned up.
            for (auto it = hits_.begin(); it != hits_.end();) {
                const auto& v = it->second;
                const bool allExpired = v.empty() ||
                    (now - v.back() > window + std::chrono::seconds(60));
                if (allExpired)
                    it = hits_.erase(it);
                else
                    ++it;
            }
            // Hard cap: evict the 25% stalest entries when map is full.
            if (hits_.size() >= kMaxKeys) {
                std::vector<std::pair<steady_time, std::string>> ages;
                ages.reserve(hits_.size());
                for (const auto& kv : hits_) {
                    steady_time last{};
                    if (!kv.second.empty()) last = kv.second.back();
                    ages.emplace_back(last, kv.first);
                }
                std::sort(ages.begin(), ages.end());
                const size_t drop = std::max<size_t>(1, hits_.size() / 4);
                for (size_t i = 0; i < drop && i < ages.size(); ++i)
                    hits_.erase(ages[i].second);
            }
        }
        auto& v = hits_[key];
        // Always prune expired timestamps on access — not only during sweep —
        // so per-entry vectors do not grow unbounded between sweep cycles.
        v.erase(std::remove_if(v.begin(), v.end(),
            [&](const auto& t) { return now - t > window; }), v.end());
        if (static_cast<int>(v.size()) >= cap) return false;
        v.push_back(now);
        return true;
    }
private:
    // Lower than the old 20 000: each entry holds a vector<steady_time> plus
    // an unordered_map node (~80 B + vector data). 5 000 active keys ≈ 2-4 MB.
    static constexpr size_t kMaxKeys = 5000;
    std::mutex mtx_;
    unsigned sweep_ = 0;
    std::unordered_map<std::string, std::vector<steady_time>> hits_;
};
static bool socialActionAllowed(const std::string& uid, const char* action, int cap, int windowSec) {
    static ActionLimiter limiter;
    return limiter.allow(std::string(action) + ":" + uid, cap, std::chrono::seconds(windowSec));
}
static bool requireDb(const drogon::orm::DbClientPtr& db,
                      std::function<void(const HttpResponsePtr&)>& cb,
                      const char* where) {
    if (db) return true;
    LOG_ERROR << "SocialController::" << (where ? where : "?") << " database_unavailable (g_db null)";
    Json::Value e; e["error"] = "service_unavailable";
    auto r = ::utils::jsonResponse(e);
    r->setStatusCode(k503ServiceUnavailable);
    cb(r);
    return false;
}
static void pushNotification(const std::string& userId, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson = "") {
    std::string uid = userId, t=title, b=body, ty=type, ex=extraJson;
    const bool queued = ::utils::WorkerPools::notificationPool().enqueue([uid,t,b,ty,ex]{
        try {
            auto db = g_db;
            if (db) {
                Json::Value meta; meta["type"] = ty;
                try {
                    db->execSqlSync(
                        "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
                        drogon::utils::getUuid(), uid, t, b, ty, ::utils::jsonString(meta));
                } catch (const std::exception& e) {
                    LOG_WARN << "pushNotification DB insert failed for user=" << uid << ": " << e.what();
                } catch (...) {}
            }
            if (!g_fcm) return;
            std::vector<std::string> tokens;
            try {
                auto db2 = g_db; if (!db2) return;
                auto r1 = db2->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", uid);
                for (auto &row : r1) {
                    std::string tok = row["token"].as<std::string>();
                    if (!tok.empty()) tokens.push_back(tok);
                }
            } catch (...) {
            }
            if (!tokens.empty()) {
                try { g_fcm->sendBatch(tokens, t, b, ty, ex); }
                catch (const std::exception& e) {
                    LOG_WARN << "pushNotification FCM batch threw for user=" << uid << ": " << e.what();
                } catch (...) {}
            }
        } catch (...) {}
    });
    if (!queued) LOG_WARN << "pushNotification dropped, notification queue full, user=" << uid;
}
static void unauthorized(std::function<void(const HttpResponsePtr&)>& cb) {
    Json::Value e; e["error"] = "unauthorized";
    auto r = ::utils::jsonResponse(e);
    r->setStatusCode(k401Unauthorized);
    cb(r);
}
void SocialController::follow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->followBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void SocialController::followBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    auto j = ::utils::JsonIn::parseBody(req);
    std::string target = j ? (*j).get("following_id","").asString() : "";
    if (target.empty()) target = j ? (*j).get("user_id","").asString() : "";
    if (target.empty() || target == me || target.size() > 128) {
        Json::Value e; e["error"]="invalid following_id";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "follow", 30, 60)) {
        Json::Value e; e["error"]="rate_limited";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "followBlocking")) return;
        auto exists = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", target);
        if (exists.empty()) {
            Json::Value e; e["error"]="user not found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        const std::string fid = me + "_" + target;
        const bool newlyFollowed = !db->execSqlSync(
            "WITH ins AS ("
            " INSERT INTO followers (id,follower_id,following_id,created_at) VALUES ($1,$2,$3,$4::bigint)"
            " ON CONFLICT (follower_id,following_id) DO NOTHING RETURNING id"
            ")"
            " SELECT 1 FROM ins",
            fid, me, target, std::to_string(nowMs())).empty();
        if (newlyFollowed) {
            std::string myName = me, myAvatar;
            try {
                auto nres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", me);
                if (!nres.empty()) { myName = nres[0]["name"].as<std::string>(); myAvatar = nres[0]["avatar_uri"].as<std::string>(); }
            } catch (...) {}
            Json::Value fex; fex["actor_id"] = me; fex["actor_name"] = myName; fex["actor_avatar"] = myAvatar;
            pushNotification(target, myName, myName + " بدأ يتابعك ✓", "follow", ::utils::jsonString(fex));
        }
        Json::Value out; out["ok"]=true;
        out["already_following"] = !newlyFollowed;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::followBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::unfollow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->unfollowBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void SocialController::unfollowBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "unfollow", 30, 60)) {
        Json::Value e; e["error"]="rate_limited";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "unfollowBlocking")) return;
        db->execSqlSync(
            "DELETE FROM followers WHERE follower_id=$1 AND following_id=$2",
            me, id);
        try {
            db->execSqlSync(
                "DELETE FROM notifications WHERE user_id=$1 AND type='follow' "
                "AND metadata_json @> jsonb_build_object('actor_id', to_jsonb($2::text))",
                id, me);
        } catch (const std::exception& ne) {
            LOG_WARN << "SocialController::unfollowBlocking notif cleanup failed: " << ne.what();
        } catch (...) {}
        Json::Value out; out["ok"]=true;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::unfollowBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::following(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->followingBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void SocialController::followingBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    int limit = 100, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    // A single request used to be able to pull 5000 rows and materialise them
    // as a JSON array. The client renders a following list incrementally, so a
    // bounded page is both sufficient and far cheaper on memory and latency.
    limit = std::clamp(limit, 1, 200);
    offset = std::clamp(offset, 0, 2000);  // deep-OFFSET bound (was 100000 rows walked per request)
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "followingBlocking")) return;
        auto res = db->execSqlSync("SELECT following_id FROM followers WHERE follower_id=$1 ORDER BY created_at DESC LIMIT $2 OFFSET $3", me, static_cast<long long>(limit), static_cast<long long>(offset));
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) arr.append(row["following_id"].as<std::string>());
        Json::Value out; out["following"] = arr;
        out["count"] = (int)arr.size();
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::followingBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
static void listNotificationsFor(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>& cb) {
    std::string me;
    if (g_jwt) {
        std::string auth = req->getHeader("Authorization");
        if (auth.rfind("Bearer ", 0) == 0) me = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (me.empty()) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(e);
        r->setStatusCode(k401Unauthorized);
        cb(r);
        return;
    }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    int limit = 100, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 100);
    offset = std::clamp(offset, 0, 2000);  // deep-OFFSET bound (was 100000 rows walked per request)
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "listNotificationsFor")) return;
        auto res = db->execSqlSync(
            "SELECT id,title,body,type,is_read,created_at FROM notifications WHERE user_id=$1 ORDER BY created_at DESC LIMIT $2 OFFSET $3", me, static_cast<long long>(limit + 1), static_cast<long long>(offset));
        const bool hasMore = res.size() > static_cast<size_t>(limit);
        Json::Value arr(Json::arrayValue);
        for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) {
            auto row = res[i];
            Json::Value n;
            n["id"]=row["id"].as<std::string>();
            n["title"]=row["title"].as<std::string>();
            n["body"]=row["body"].as<std::string>();
            n["type"]=row["type"].as<std::string>();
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
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listNotificationsFor failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::notificationsList(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->notificationsListBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void SocialController::notificationsListBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    listNotificationsFor(req, cb);
}
void SocialController::markRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->markReadBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void SocialController::markReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db; if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE id=$1 AND user_id=$2", id, me);
        Json::Value out; out["ok"]=true;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::markAllRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->markAllReadBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void SocialController::markAllReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    try {
        auto db = g_db; if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        long long total = 0;
        // One set-based UPDATE instead of up to 40 batched round-trips of 5000
        // rows each (up to 200k row locks while holding a critical-pool thread).
        // RETURNING keeps the exact affected-row count without a second query.
        auto done = db->execSqlSync(
            "WITH upd AS (UPDATE notifications SET is_read=TRUE "
            "WHERE user_id=$1 AND is_read=false RETURNING 1) SELECT COUNT(*) FROM upd", me);
        if (!done.empty() && !done[0][0].isNull()) total = done[0][0].as<long long>();
        Json::Value out; out["ok"]=true; out["marked"]=static_cast<Json::Int64>(total);
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::listComments(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req, reelId](auto&& workerCb) {
            this->listCommentsBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb));
}
void SocialController::listCommentsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    if (reelId.empty() || reelId.size() > 128) {
        Json::Value e; e["error"] = "invalid_id";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    int limit = 200, offset = 0;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
        if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 200);
    offset = std::clamp(offset, 0, 2000);  // deep-OFFSET bound (was 100000 rows walked per request)
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "listCommentsBlocking")) return;
        auto res = db->execSqlSync(
            "SELECT c.id,c.reel_id,c.merchant_id,c.merchant_name,c.merchant_avatar,c.comment_text,c.image_url,c.timestamp FROM comments c "
            "JOIN reels r ON r.id=c.reel_id WHERE c.reel_id=$1 AND r.is_visible=true AND r.is_deleted=false AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=r.merchant_id AND m.is_banned) "
            "ORDER BY c.timestamp ASC LIMIT $2 OFFSET $3",
            reelId, static_cast<long long>(limit + 1), static_cast<long long>(offset));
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
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listCommentsBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::addComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    // FIX #2: addComment is a DB INSERT + up-to-7s AI moderation blocking wait.
    // It was wrongly on readPool(), starving fast product/reel GET requests.
    // Move to criticalPool() which tolerates heavier, write-oriented tasks.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->addCommentBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::addCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (reelId.empty() || reelId.size() > 128) {
        Json::Value e; e["error"]="invalid_request";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    std::string text = j ? (*j).get("text","").asString() : "";
    if (text.empty()) text = j ? (*j).get("comment","").asString() : "";
    std::string imageUrl = j ? (*j).get("image_url","").asString() : "";
    if (imageUrl.empty() && j) imageUrl = (*j).get("imageUrl","").asString();
    if (imageUrl.size() > 2048) {
        Json::Value e; e["error"]="invalid: image url too long";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!imageUrl.empty() && !::utils::MediaCleanup::isAllowedPublicMediaUrl(imageUrl, false)) {
        Json::Value e; e["error"]="invalid:image_url";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if ((text.empty() && imageUrl.empty()) || text.size() > 2000) {
        Json::Value e; e["error"]="invalid: provide text or image";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "comment", 10, 60)) {
        Json::Value e; e["error"]="rate_limited";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    // Async moderation (same pattern as chat): never block the criticalPool
    // thread waiting on the provider. Text goes through moderateOnPoolAsync,
    // images run on the moderation pool, and the DB insert re-enqueues onto
    // criticalPool from the moderation callback.
    auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
    auto doInsert = [this, me, reelId, text, imageUrl, cbHolder]() {
        try {
            auto db = resolveDb();
            if (!db) {
                Json::Value e; e["error"]="internal";
                auto r=::utils::jsonResponse(e); r->setStatusCode(k500InternalServerError); (*cbHolder)(r); return;
            }
            auto rex = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned)", reelId);
            if (rex.empty()) { Json::Value e; e["error"]="reel_not_found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); (*cbHolder)(r); return; }
            const std::string ownerId = rex[0]["merchant_id"].as<std::string>();
            std::string myName = me, avatar = "";
            auto mres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') as avatar_uri FROM merchants WHERE id=$1", me);
            if (!mres.empty()) { myName = mres[0]["name"].as<std::string>(); avatar = mres[0]["avatar_uri"].as<std::string>(); }
            std::string cid = drogon::utils::getUuid();
            long long ts = nowMs();
            db->execSqlSync(
                "INSERT INTO comments (id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,image_url,timestamp) VALUES ($1,$2,$3,$4,$5,$6,$7,$8::bigint)",
                cid, reelId, me, myName, avatar, text, imageUrl, std::to_string(ts));
            {
                if (ownerId != me) {
                    std::string preview = text.empty() ? (myName + ": صورة") : (myName + ": " + text);
                    size_t count = 0, cut = preview.size();
                    for (size_t i = 0; i < preview.size();) {
                        unsigned char c = static_cast<unsigned char>(preview[i]);
                        size_t len = (c < 0x80) ? 1 : ((c >> 5) == 0x6) ? 2 : ((c >> 4) == 0xE) ? 3 : 4;
                        if (count >= 60) { cut = i; break; }
                        i += len; ++count;
                    }
                    pushNotification(ownerId, "تعليق جديد", preview.substr(0, cut), "comment",
                        [&]{ Json::Value x; x["reel_id"]=reelId; x["actor_id"]=me; x["actor_name"]=myName; x["actor_avatar"]=avatar; return ::utils::jsonString(x); }());
                }
            }
            // The reel detail/feed caches embed comments_count: drop the
            // detail entry (comment count refreshes within the feed TTL;
            // no global version bump — that nuked the whole feed cache).
            ::utils::LruCache::instance().del("reel:" + reelId);
            ::utils::RedisCache::instance().del("reel:" + reelId);
            Json::Value out;
            out["id"]=cid; out["reel_id"]=reelId; out["merchant_id"]=me; out["merchant_name"]=myName;
            out["merchant_avatar"]=avatar; out["text"]=text; out["image_url"]=imageUrl; out["timestamp"]=Json::Int64(ts);
            (*cbHolder)(::utils::jsonResponse(out));
        } catch (const std::exception& e) {
            LOG_ERROR << "SocialController::addCommentBlocking failed: " << e.what();
            Json::Value err; err["error"]="internal";
            auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); (*cbHolder)(r);
        }
    };
    auto finishMod = [cbHolder, doInsert](services::ModerationResult mod) {
        if (mod.providerFailed) {
            Json::Value e; e["error"] = "moderation_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return;
        }
        if (!mod.isSafe) {
            Json::Value e; e["error"] = "content_policy_violation";
            e["reason"] = mod.reason.empty() ? "comment violated community safety guidelines" : mod.reason;
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k422UnprocessableEntity); (*cbHolder)(r); return;
        }
        if (!::utils::WorkerPools::criticalPool().enqueue(doInsert)) {
            Json::Value e; e["error"] = "internal";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r);
        }
    };
    if (!text.empty() || !imageUrl.empty()) {
        if (!g_ai) {
            Json::Value e; e["error"] = "moderation_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return;
        }
        if (!imageUrl.empty()) {
            const bool queued = ::utils::WorkerPools::moderationPool().enqueue(
                [imageUrl, text, finishMod]() mutable {
                    services::ModerationResult mod;
                    try {
                        mod = g_ai->moderateImages({imageUrl}, "تعليق", "", text, "ar", 7);
                    } catch (...) {
                        mod.providerFailed = true;
                    }
                    finishMod(std::move(mod));
                });
            if (!queued) {
                services::ModerationResult mod;
                mod.providerFailed = true;
                finishMod(std::move(mod));
            }
        } else {
            ::utils::moderateOnPoolAsync("تعليق", "", text, "ar", 5,
                [finishMod](services::ModerationResult mod) mutable { finishMod(std::move(mod)); });
        }
        return;
    }
    doInsert();
}
void SocialController::deleteComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId, commentId](auto&& workerCb) {
            this->deleteCommentBlocking(req, std::move(workerCb), reelId, commentId);
        },
        std::move(cb));
}
void SocialController::deleteCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (reelId.empty() || reelId.size() > 128 || commentId.empty() || commentId.size() > 128) {
        Json::Value e; e["error"]="invalid_request";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "deleteCommentBlocking")) return;
        auto cres = db->execSqlSync(
            "SELECT merchant_id FROM comments WHERE id=$1 AND reel_id=$2", commentId, reelId);
        if (cres.empty()) { Json::Value e; e["error"]="comment_not_found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        const std::string authorId = cres[0]["merchant_id"].as<std::string>();
        bool allowed = (authorId == me);
        if (!allowed) {
            try {
                auto rres = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1", reelId);
                if (!rres.empty() && rres[0]["merchant_id"].as<std::string>() == me) allowed = true;
            } catch (...) {}
        }
        if (!allowed) {
            try {
                auto ares = db->execSqlSync("SELECT is_admin FROM merchants WHERE id=$1", me);
                if (!ares.empty() && !ares[0]["is_admin"].isNull()) {
                    const auto& ac = ares[0]["is_admin"];
                    bool isAdmin = false;
                    try {
                        isAdmin = ac.as<bool>();
                        if (!isAdmin) {
                            const std::string s = ac.as<std::string>();
                            isAdmin = (s == "t" || s == "true" || s == "1");
                        }
                    } catch (...) { isAdmin = false; }
                    if (isAdmin) allowed = true;
                }
            } catch (...) {}
        }
        if (!allowed) { Json::Value e; e["error"]="forbidden"; auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        db->execSqlSync("DELETE FROM comments WHERE id=$1", commentId);
        ::utils::LruCache::instance().del("reel:" + reelId);
        ::utils::RedisCache::instance().del("reel:" + reelId);
        // No version bump: feed TTL (10s) bounds count staleness, and a bump
        // here would nuke the whole feed cache on every comment delete.
        Json::Value out; out["deleted"] = true; out["id"] = commentId;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::deleteCommentBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::likeReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->likeReelBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb));
}
void SocialController::likeReelBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (!socialActionAllowed(me, "like", 30, 60)) {
        Json::Value e; e["error"]="rate_limited";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    const bool liked = j ? (*j).get("liked", true).asBool() : true;
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "likeReelBlocking")) return;
        auto rex = db->execSqlSync("SELECT 1 FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned)", reelId);
        if (rex.empty()) { Json::Value e; e["error"]="reel_not_found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        int count = 0;
        bool stateChanged = false;
        if (liked) {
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
                auto current = db->execSqlSync(
                    "SELECT likes_count FROM reels WHERE id=$1", reelId);
                if (current.empty()) {
                    cb(::utils::jsonResponse(Json::Value(Json::objectValue)));
                    return;
                }
                count = current[0]["likes_count"].as<int>();
            }
        } else {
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
                    pushNotification(ownerId, "إعجاب جديد ❤️", likerName + " أعجب بـ ريلزك", "like", ::utils::jsonString(lx));
                }
            }
        }
        if (stateChanged) {
            ::utils::LruCache::instance().del("reel:" + reelId);
            ::utils::RedisCache::instance().del("reel:" + reelId);
            // No version bump on like toggle: would invalidate the entire
            // feed cache for a one-row count change (TTL bounds staleness).
        }
        Json::Value out;
        out["likes_count"] = count;
        out["liked"] = liked;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::likeReelBlocking failed: " << e.what();
        Json::Value err; err["error"] = "internal_error";
        auto r = ::utils::jsonResponse(err);
        r->setStatusCode(k500InternalServerError);
        cb(r);
    }
}
void SocialController::listMerchants(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // FIX #2: listMerchants is a read-only SELECT paginated browse.
    // It was wrongly on criticalPool(), competing with payments and auth.
    // Move to readPool() where it belongs.
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->listMerchantsBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void SocialController::listMerchantsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    if (page < 1) page = 1;
    // A deep OFFSET makes PostgreSQL walk and discard every skipped index
    // entry: page 10000 with limit 100 meant a million discarded rows per
    // request. The client only ever renders the first few pages, so the
    // depth is bounded well below that.
    if (page > 200) page = 200;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    long long offset = (static_cast<long long>(page) - 1) * limit;
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "listMerchantsBlocking")) return;
        auto res = db->execSqlSync(
            "SELECT id,name,email,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
            " COALESCE(cover_uri,'') AS cover_uri,"
            " COALESCE(account_type,'personal') AS account_type,"
            " COALESCE(store_description,'') AS store_description,"
            " COALESCE(store_address,'') AS store_address,"
            " followers_count,products_count,reels_count,"
            " is_verified,is_banned,has_subscription,created_at"
             // account_type is NOT NULL (migration 49): matching the bare column
             // lets the partial index idx_merchants_professional_created apply.
             " FROM merchants WHERE is_banned=FALSE AND account_type='professional' ORDER BY created_at DESC LIMIT $1 OFFSET $2", static_cast<long long>(limit), offset);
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
            try { m["account_type"]=row["account_type"].as<std::string>(); } catch (...) { m["account_type"]="professional"; }
            try { m["store_description"]=row["store_description"].as<std::string>(); } catch (...) {}
            try { m["store_address"]=row["store_address"].as<std::string>(); } catch (...) {}
            try { m["followers_count"]=row["followers_count"].as<int>(); } catch (...) { m["followers_count"]=0; }
            try { m["products_count"]=row["products_count"].as<int>(); } catch (...) { m["products_count"]=0; }
            try { m["reels_count"]=row["reels_count"].as<int>(); } catch (...) { m["reels_count"]=0; }
            try { m["is_verified"]=row["is_verified"].as<bool>(); } catch (...) { try { m["is_verified"]=row["is_verified"].as<std::string>()=="t"||row["is_verified"].as<std::string>()=="true"||row["is_verified"].as<std::string>()=="1"; } catch (...) { m["is_verified"]=false; } }
            try { m["has_subscription"]=row["has_subscription"].as<bool>(); } catch (...) { try { m["has_subscription"]=row["has_subscription"].as<std::string>()=="t"||row["has_subscription"].as<std::string>()=="true"||row["has_subscription"].as<std::string>()=="1"; } catch (...) { m["has_subscription"]=false; } }
            arr.append(m);
        }
        Json::Value out; out["users"]=arr; out["count"]=(int)arr.size();
        out["page"]=page; out["limit"]=limit;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listMerchantsBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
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
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "deleteNotificationBlocking")) return;
        auto res = db->execSqlSync("DELETE FROM notifications WHERE id=$1 AND user_id=$2 RETURNING id", id, me);
        if (res.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        Json::Value out; out["ok"]=true;
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::deleteNotificationBlocking failed: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    } catch (...) {
        LOG_ERROR << "SocialController::deleteNotificationBlocking failed (unknown)";
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
