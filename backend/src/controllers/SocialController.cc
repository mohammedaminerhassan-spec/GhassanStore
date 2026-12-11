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
#include <algorithm>
#include <array>
#include <chrono>
#include <mutex>
#include <unordered_map>
#include <vector>
#include <drogon/utils/Utilities.h>
#include <atomic>
#include <future>
#include "../utils/JwtUtil.h"
#include "../services/AiService.h"
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
using namespace drogon;
std::string SocialController::extractUserId(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
static long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}
static drogon::orm::DbClientPtr resolveDb() {
    // NOTE: unqualified resolveDb() here recursed into this very function
    // (stack-overflow crash on any Social endpoint). The global is g_db.
    auto db = g_db;
    if (db) return db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
class ActionLimiter {
public:
    using steady_time = std::chrono::steady_clock::time_point;
    bool allow(const std::string& key, int cap, std::chrono::seconds window) {
        // Sharded by key hash: one global mutex + full-map sweep made every
        // social action stall behind every other during the periodic sweep.
        auto& shard = shards_[std::hash<std::string>{}(key) % kShards];
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(shard.mtx);
        // Sweep every 32 calls to this shard to bound memory under concurrency.
        if (++shard.sweep >= 32) {
            shard.sweep = 0;
            for (auto it = shard.hits.begin(); it != shard.hits.end();) {
                const auto& v = it->second;
                const bool allExpired = v.empty() ||
                    (now - v.back() > window + std::chrono::seconds(60));
                if (allExpired)
                    it = shard.hits.erase(it);
                else
                    ++it;
            }
            // Hard cap per shard: evict the 25% stalest entries when full.
            if (shard.hits.size() >= kMaxKeysPerShard) {
                std::vector<std::pair<steady_time, std::string>> ages;
                ages.reserve(shard.hits.size());
                for (const auto& kv : shard.hits) {
                    steady_time last{};
                    if (!kv.second.empty()) last = kv.second.back();
                    ages.emplace_back(last, kv.first);
                }
                std::sort(ages.begin(), ages.end());
                const size_t drop = std::max<size_t>(1, shard.hits.size() / 4);
                for (size_t i = 0; i < drop && i < ages.size(); ++i)
                    shard.hits.erase(ages[i].second);
            }
        }
        auto& v = shard.hits[key];
        // Always prune expired timestamps on access — not only during sweep —
        // so per-entry vectors do not grow unbounded between sweep cycles.
        v.erase(std::remove_if(v.begin(), v.end(),
            [&](const auto& t) { return now - t > window; }), v.end());
        if (static_cast<int>(v.size()) >= cap) return false;
        v.push_back(now);
        return true;
    }
private:
    // 5 000 active keys total ≈ 2-4 MB (each entry: vector<steady_time> plus
    // an unordered_map node, ~80 B + vector data).
    static constexpr size_t kShards = 16;
    static constexpr size_t kMaxKeysPerShard = 5000 / kShards + 64;
    struct Shard {
        std::mutex mtx;
        unsigned sweep = 0;
        std::unordered_map<std::string, std::vector<steady_time>> hits;
    };
    std::array<Shard, kShards> shards_;
};
static bool socialActionAllowed(const std::string& uid, const char* action, int cap, int windowSec) {
    static ActionLimiter limiter;
    return limiter.allow(std::string(action) + ":" + uid, cap, std::chrono::seconds(windowSec));
}
// comments.moderation_status exists only where the column migration has run
// (it is absent from schema.sql/migrations 22/23, which cover reels/products):
// probe information_schema once (positive cached forever, negative for 60s)
// so listComments can require 'approved' without breaking unmigrated DBs.
static bool commentsHaveModerationStatus() {
    static std::atomic<int> cached{-1};
    static std::atomic<long long> nextNegativeCheck{0};
    const int c = cached.load(std::memory_order_relaxed);
    if (c == 1) return true;
    const long long nowSec = nowMs() / 1000;
    if (c == 0 && nowSec < nextNegativeCheck.load(std::memory_order_relaxed)) return false;
    int verdict = 0;
    try {
        auto db = resolveDb();
        if (db) {
            auto r = db->execSqlSync("SELECT 1 FROM information_schema.columns WHERE table_name='comments' AND column_name='moderation_status' LIMIT 1");
            verdict = r.empty() ? 0 : 1;
        }
    } catch (...) { verdict = 0; }
    if (verdict == 1) cached.store(1, std::memory_order_relaxed);
    else { cached.store(0, std::memory_order_relaxed); nextNegativeCheck.store(nowSec + 60, std::memory_order_relaxed); }
    return verdict == 1;
}
// Relative /uploads/... comment images are stored absolute (https public
// base) so every viewer — not just this backend's nginx — can load them.
static std::string absolutizeCommentImage(const std::string& u) {
    if (u.empty() || u.front() != '/') return u;
    std::string base = ::utils::MediaCleanup::publicBaseUrl();
    while (!base.empty() && base.back() == '/') base.pop_back();
    if (base.rfind("https://", 0) != 0) return u;
    return base + u;
}
// Commit via Drogon's async commit and wait for PostgreSQL confirmation
// (same pattern as AuthService::commitAndWait) so a comment + its media
// attach cannot be acknowledged before they actually landed.
static bool commitTxAndWait(std::shared_ptr<drogon::orm::Transaction>& trx) {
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
static bool requireDb(const drogon::orm::DbClientPtr& db,
                      std::function<void(const HttpResponsePtr&)>& cb,
                      const char* where) {
    if (db) return true;
    LOG_ERROR << "SocialController::" << (where ? where : "?") << " database_unavailable (g_db null)";
    auto r = ::utils::jsonError("service_unavailable");
    r->setStatusCode(k503ServiceUnavailable);
    cb(r);
    return false;
}
static void pushNotification(const std::string& userId, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson = "") {
    std::string uid = userId, t=title, b=body, ty=type, ex=extraJson;
    auto notifTicket = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Normal);
    if (!notifTicket->admitted()) {
        LOG_WARN << "pushNotification dropped, governor saturated, user=" << uid;
        return;
    }
    const bool queued = ::utils::WorkerPools::notificationPool().enqueue([uid,t,b,ty,ex,notifTicket]{
        try {
            auto db = resolveDb();
            if (db) {
                // Persist the flattened extra fields too (actor_id etc.):
                // DB metadata previously held only {"type":...}, so the
                // unfollow cleanup DELETE ... metadata_json @> actor_id could
                // never match and follow notifications were never retracted.
                ::utils::JsonBuilder metaB;
                metaB.beginObj().strField("type", ty);
                if (const auto extra = ::utils::JsonIn::parse(ex); extra && extra->isObject()) {
                    for (auto& [k, v] : extra->members()) {
                        if (k == "type") continue;
                        if (v.isString()) metaB.strField(k, v.asString());
                        else if (v.isBool()) metaB.boolField(k, v.asBool());
                        else if (v.isIntegral()) metaB.intField(k, v.asInt64());
                        else if (v.isDouble()) metaB.numField(k, v.asDouble());
                        else if (!v.isNull()) metaB.rawField(k, v.toJsonString());
                    }
                }
                metaB.endObj();
                try {
                    db->execSqlSync(
                        "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) VALUES ($1,$2,$3,$4,$5,$6)",
                        drogon::utils::getUuid(), uid, t, b, ty, metaB.take());
                } catch (const std::exception& e) {
                    LOG_WARN << "pushNotification DB insert failed for user=" << uid << ": " << e.what();
                } catch (...) {}
            }
            if (!g_fcm) return;
            std::vector<std::string> tokens;
            try {
                auto db2 = resolveDb(); if (!db2) return;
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
    auto r = ::utils::jsonError("unauthorized");
    r->setStatusCode(k401Unauthorized);
    cb(r);
}
void SocialController::follow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->followBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::followBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    auto j = ::utils::JsonIn::parseBody(req);
    std::string target = j ? (*j).get("following_id","").asString() : "";
    if (target.empty()) target = j ? (*j).get("user_id","").asString() : "";
    if (target.empty() || target == me || target.size() > 128) {
        auto r = ::utils::jsonError("invalid following_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "follow", 30, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "followBlocking")) return;
        auto exists = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1 AND is_banned=false", target);
        if (exists.empty()) {
            auto r = ::utils::jsonError("user not found"); r->setStatusCode(k404NotFound); cb(r); return;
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
            ::utils::JsonBuilder fexB;
            fexB.beginObj().strField("actor_id", me).strField("actor_name", myName).strField("actor_avatar", myAvatar).endObj();
            pushNotification(target, myName, myName + " بدأ يتابعك ✓", "follow", fexB.take());
        }
        ::utils::JsonBuilder out;
        out.beginObj().boolField("ok", true).boolField("already_following", !newlyFollowed).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::followBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::unfollow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->unfollowBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::unfollowBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "unfollow", 30, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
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
        ::utils::JsonBuilder out;
        out.beginObj().boolField("ok", true).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::unfollowBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::following(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->followingBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Light);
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
        ::utils::JsonBuilder out;
        out.beginObj().key("following").beginArr();
        for (auto &row : res) out.str(row["following_id"].as<std::string>());
        out.endArr().intField("count", static_cast<int>(res.size())).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::followingBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
static void listNotificationsFor(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>& cb) {
    std::string me = ::utils::bearerUid(req);
    if (me.empty()) {
        auto r = ::utils::jsonError("unauthorized");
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
            // notifications.created_at is BIGINT epoch-ms (schema default
            // EXTRACT(epoch FROM now())*1000), not a timestamp: EXTRACT()
            // on it failed every list call with a 500.
            "SELECT id,title,body,type,is_read,COALESCE(metadata_json,'{}') AS metadata_json,COALESCE(created_at,0) AS created_at_ms FROM notifications WHERE user_id=$1 ORDER BY created_at DESC LIMIT $2 OFFSET $3", me, static_cast<long long>(limit + 1), static_cast<long long>(offset));
        const bool hasMore = res.size() > static_cast<size_t>(limit);
        ::utils::JsonBuilder out;
        out.beginObj().key("notifications").beginArr();
        int notifCount = 0;
        for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) {
            auto row = res[i];
            bool isRead = false;
            { bool k=false; const bool v=::utils::parsePgBool(row["is_read"],k); isRead = k && v; }
            out.beginObj().strField("id", row["id"].as<std::string>())
               .strField("title", row["title"].as<std::string>())
               .strField("body", row["body"].as<std::string>())
               .strField("type", row["type"].as<std::string>())
               .boolField("is_read", isRead);
            try {
                const std::string meta = row["metadata_json"].isNull() ? std::string{} : row["metadata_json"].as<std::string>();
                if (!meta.empty()) {
                    const auto mj = ::utils::JsonIn::parse(meta);
                    if (mj && mj->isObject()) out.rawField("metadata_json", meta);
                    else out.strField("metadata_json", meta);
                }
            } catch (...) {}
            try { out.intField("created_at", row["created_at_ms"].as<long long>()); } catch (...) {}
            out.endObj();
            ++notifCount;
        }
        out.endArr().intField("count", notifCount).boolField("hasMore", hasMore).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listNotificationsFor failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::notificationsList(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->notificationsListBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
void SocialController::notificationsListBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    listNotificationsFor(req, cb);
}
void SocialController::markRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->markReadBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::markReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (!socialActionAllowed(me, "notif_read", 120, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb(); if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto upd = db->execSqlSync("UPDATE notifications SET is_read=TRUE WHERE id=$1 AND user_id=$2 RETURNING id", id, me);
        if (upd.empty()) { auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r); return; }
        ::utils::JsonBuilder out;
        out.beginObj().boolField("ok", true).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::markAllRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->markAllReadBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::markAllReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (!socialActionAllowed(me, "notif_read_all", 10, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb(); if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        long long total = 0;
        // Bounded set-based UPDATE: at most 5000 rows per call (the client
        // repeats until marked < 5000 or none remain), so one request can
        // never lock a user's entire unread backlog on a critical thread.
        // RETURNING keeps the exact affected-row count without a second query.
        auto done = db->execSqlSync(
            "WITH upd AS (UPDATE notifications SET is_read=TRUE "
            "WHERE id IN (SELECT id FROM notifications WHERE user_id=$1 AND is_read=false ORDER BY created_at ASC LIMIT 5000) RETURNING 1) SELECT COUNT(*) FROM upd", me);
        if (!done.empty() && !done[0][0].isNull()) total = done[0][0].as<long long>();
        ::utils::JsonBuilder out;
        out.beginObj().boolField("ok", true).intField("marked", static_cast<long long>(total)).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::listComments(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req, reelId](auto&& workerCb) {
            this->listCommentsBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
void SocialController::listCommentsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    if (reelId.empty() || reelId.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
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
        const std::string modFilter = commentsHaveModerationStatus() ? " AND c.moderation_status='approved'" : "";
        auto res = db->execSqlSync(
            "SELECT c.id,c.reel_id,c.merchant_id,c.merchant_name,c.merchant_avatar,c.comment_text,c.image_url,c.timestamp FROM comments c "
            "JOIN reels r ON r.id=c.reel_id WHERE c.reel_id=$1 AND r.is_visible=true AND r.is_deleted=false AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=r.merchant_id AND m.is_banned) AND NOT EXISTS (SELECT 1 FROM merchants am WHERE am.id=c.merchant_id AND am.is_banned)" + modFilter + " "
            "ORDER BY c.timestamp ASC LIMIT $2 OFFSET $3",
            reelId, static_cast<long long>(limit + 1), static_cast<long long>(offset));
        const bool hasMore = res.size() > static_cast<size_t>(limit);
        ::utils::JsonBuilder out;
        out.beginObj().key("comments").beginArr();
        int commentCount = 0;
        for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) {
            auto row = res[i];
            out.beginObj().strField("id", row["id"].as<std::string>())
               .strField("reel_id", row["reel_id"].as<std::string>())
               .strField("merchant_id", row["merchant_id"].as<std::string>())
               .strField("merchant_name", row["merchant_name"].as<std::string>());
            try { out.strField("merchant_avatar", row["merchant_avatar"].as<std::string>()); } catch (...) {}
            out.strField("text", row["comment_text"].as<std::string>());
            try { out.strField("image_url", absolutizeCommentImage(row["image_url"].as<std::string>())); } catch (...) { out.strField("image_url", ""); }
            try { out.intField("timestamp", row["timestamp"].as<long long>()); } catch (...) {}
            out.endObj();
            ++commentCount;
        }
        out.endArr().intField("count", commentCount).boolField("hasMore", hasMore).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listCommentsBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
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
        auto r = ::utils::jsonError("invalid_request"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    std::string text = j ? (*j).get("text","").asString() : "";
    if (text.empty()) text = j ? (*j).get("comment","").asString() : "";
    std::string imageUrl = j ? (*j).get("image_url","").asString() : "";
    if (imageUrl.empty() && j) imageUrl = (*j).get("imageUrl","").asString();
    if (imageUrl.size() > 2048) {
        auto r = ::utils::jsonError("invalid: image url too long"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!imageUrl.empty() && imageUrl.front() == '/') {
        std::string abs = absolutizeCommentImage(imageUrl);
        if (abs == imageUrl) {
            auto r = ::utils::jsonError("public_image_base_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        imageUrl = std::move(abs);
    }
    if (!imageUrl.empty() && !::utils::MediaCleanup::isAllowedPublicMediaUrl(imageUrl, false)) {
        auto r = ::utils::jsonError("invalid:image_url"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if ((text.empty() && imageUrl.empty()) || text.size() > 2000) {
        auto r = ::utils::jsonError("invalid: provide text or image"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Optional client-supplied idempotency id: a retry after an ambiguous
    // timeout reuses the same id and the INSERT below conflicts harmlessly
    // instead of duplicating the comment.
    std::string clientCid;
    if (j && j->isMember("id") && (*j)["id"].isString()) {
        clientCid = (*j)["id"].asString();
        bool cidOk = !clientCid.empty() && clientCid.size() <= 128;
        for (char c : clientCid) {
            const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                            (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) { cidOk = false; break; }
        }
        if (!cidOk) {
            auto r = ::utils::jsonError("invalid: id"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }
    if (!socialActionAllowed(me, "comment", 10, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    // Async moderation (same pattern as chat): never block the criticalPool
    // thread waiting on the provider. Text goes through moderateOnPoolAsync,
    // images run on the moderation pool, and the DB insert re-enqueues onto
    // criticalPool from the moderation callback.
    auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
    auto doInsert = [this, me, reelId, text, imageUrl, cbHolder, clientCid]() {
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            auto db = resolveDb();
            if (!db) {
                auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); (*cbHolder)(r); return;
            }
            auto rex = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned)", reelId);
            if (rex.empty()) { auto r = ::utils::jsonError("reel_not_found"); r->setStatusCode(k404NotFound); (*cbHolder)(r); return; }
            const std::string ownerId = rex[0]["merchant_id"].as<std::string>();
            std::string myName = me, avatar = "";
            auto mres = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') as avatar_uri FROM merchants WHERE id=$1", me);
            if (!mres.empty()) { myName = mres[0]["name"].as<std::string>(); avatar = mres[0]["avatar_uri"].as<std::string>(); }
            std::string cid = clientCid.empty() ? drogon::utils::getUuid() : clientCid;
            long long ts = nowMs();
            // Comment insert + media attach in ONE transaction: the image
            // asset binds to the comment atomically (a crash between the two
            // previously left the asset orphaned for the purge sweep while
            // the comment kept referencing its URL). Comments reaching this
            // point already passed async moderation, hence 'approved' where
            // the column exists.
            trx = db->newTransaction();
            if (!trx) { auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); (*cbHolder)(r); return; }
            drogon::orm::Result inserted{nullptr};
            if (commentsHaveModerationStatus()) {
                inserted = trx->execSqlSync(
                    "INSERT INTO comments (id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,image_url,timestamp,moderation_status) VALUES ($1,$2,$3,$4,$5,$6,$7,$8::bigint,'approved') ON CONFLICT (id) DO NOTHING RETURNING id",
                    cid, reelId, me, myName, avatar, text, imageUrl, std::to_string(ts));
            } else {
                inserted = trx->execSqlSync(
                    "INSERT INTO comments (id,reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,image_url,timestamp) VALUES ($1,$2,$3,$4,$5,$6,$7,$8::bigint) ON CONFLICT (id) DO NOTHING RETURNING id",
                    cid, reelId, me, myName, avatar, text, imageUrl, std::to_string(ts));
            }
            if (inserted.empty()) {
                try { trx->rollback(); } catch (...) {}
                // Client-id retry of an already-stored comment: return the
                // existing row instead of duplicating or erroring.
                auto existing = db->execSqlSync(
                    "SELECT reel_id,merchant_id,merchant_name,merchant_avatar,comment_text,image_url,timestamp FROM comments WHERE id=$1", cid);
                if (existing.empty() || existing[0]["reel_id"].as<std::string>() != reelId ||
                    existing[0]["merchant_id"].as<std::string>() != me) {
                    auto r = ::utils::jsonError("comment_conflict"); r->setStatusCode(k409Conflict); (*cbHolder)(r); return;
                }
                const auto& er = existing[0];
                ::utils::JsonBuilder eout;
                eout.beginObj().strField("id", cid).strField("reel_id", reelId).strField("merchant_id", me)
                    .strField("merchant_name", er["merchant_name"].isNull() ? "" : er["merchant_name"].as<std::string>())
                    .strField("merchant_avatar", er["merchant_avatar"].isNull() ? "" : er["merchant_avatar"].as<std::string>())
                    .strField("text", er["comment_text"].isNull() ? "" : er["comment_text"].as<std::string>())
                    .strField("image_url", er["image_url"].isNull() ? "" : er["image_url"].as<std::string>())
                    .intField("timestamp", er["timestamp"].isNull() ? ts : er["timestamp"].as<long long>()).endObj();
                (*cbHolder)(::utils::jsonResponse(std::move(eout)));
                return;
            }
            if (!imageUrl.empty())
                ::utils::MediaCleanup::attachUrls(trx, ::utils::AssetKind::Comment, me, "comments", cid, std::vector<std::string>{imageUrl});
            if (!commitTxAndWait(trx)) {
                auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); (*cbHolder)(r); return;
            }
            {
                if (ownerId != me) {
                    std::string preview = text.empty() ? (myName + ": صورة") : (myName + ": " + text);
                    size_t count = 0, cut = preview.size();
                    for (size_t i = 0; i < preview.size();) {
                        unsigned char c = static_cast<unsigned char>(preview[i]);
                        size_t len = (c < 0x80) ? 1 : ((c & 0xC0) == 0x80) ? 1 : ((c >> 5) == 0x6) ? 2 : ((c >> 4) == 0xE) ? 3 : 4;
                        if (count >= 60) { cut = i; break; }
                        i += len; ++count;
                    }
                    pushNotification(ownerId, "تعليق جديد", preview.substr(0, cut), "comment",
                        [&]{ ::utils::JsonBuilder x; x.beginObj().strField("reel_id",reelId).strField("actor_id",me).strField("actor_name",myName).strField("actor_avatar",avatar).endObj(); return x.take(); }());
                }
            }
            // The reel detail/feed caches embed comments_count: drop the
            // detail entry (comment count refreshes within the feed TTL;
            // no global version bump — that nuked the whole feed cache).
            ::utils::LruCache::instance().del("reel:" + reelId);
            ::utils::RedisCache::instance().del("reel:" + reelId);
            ::utils::JsonBuilder out;
            out.beginObj().strField("id",cid).strField("reel_id",reelId).strField("merchant_id",me).strField("merchant_name",myName)
               .strField("merchant_avatar",avatar).strField("text",text).strField("image_url",imageUrl).intField("timestamp",ts).endObj();
            (*cbHolder)(::utils::jsonResponse(std::move(out)));
        } catch (const std::exception& e) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            LOG_ERROR << "SocialController::addCommentBlocking failed: " << e.what();
            auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); (*cbHolder)(r);
        }
    };
    auto finishMod = [cbHolder, doInsert](services::ModerationResult mod) {
        if (mod.providerFailed) {
            auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return;
        }
        if (!mod.isSafe) {
            ::utils::JsonBuilder eb;
            eb.beginObj().strField("error", "content_policy_violation")
              .strField("reason", mod.reason.empty() ? "comment violated community safety guidelines" : mod.reason).endObj();
            auto r = ::utils::jsonResponse(std::move(eb)); r->setStatusCode(k422UnprocessableEntity); (*cbHolder)(r); return;
        }
        auto insertTicket = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
        if (!insertTicket->admitted() || !::utils::WorkerPools::criticalPool().enqueue([doInsert, insertTicket]() { doInsert(); })) {
            auto r = ::utils::jsonError("internal"); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r);
        }
    };
    if (!text.empty() || !imageUrl.empty()) {
        if (!g_ai) {
            auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return;
        }
        if (!imageUrl.empty()) {
            auto ai = g_ai;
            auto modTicket = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
            const bool queued = modTicket->admitted() && ::utils::WorkerPools::moderationPool().enqueue(
                [imageUrl, text, finishMod, ai, modTicket]() mutable {
                    services::ModerationResult mod;
                    try {
                        mod = ai ? ai->moderateImages({imageUrl}, "تعليق", "", text, "ar", 7)
                                 : services::ModerationResult{false, true, "moderation provider unavailable", {}, {}, 0.0f};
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
    // Unreachable: text/image emptiness is rejected above, so the moderation
    // branch always runs. Fail loudly instead of inserting unmoderated.
    LOG_ERROR << "SocialController::addCommentBlocking unreachable unmoderated path";
    auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); (*cbHolder)(r);
}
void SocialController::deleteComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId, commentId](auto&& workerCb) {
            this->deleteCommentBlocking(req, std::move(workerCb), reelId, commentId);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::deleteCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (reelId.empty() || reelId.size() > 128 || commentId.empty() || commentId.size() > 128) {
        auto r = ::utils::jsonError("invalid_request"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "deleteCommentBlocking")) return;
        auto cres = db->execSqlSync(
            "SELECT merchant_id FROM comments WHERE id=$1 AND reel_id=$2", commentId, reelId);
        if (cres.empty()) { auto r = ::utils::jsonError("comment_not_found"); r->setStatusCode(k404NotFound); cb(r); return; }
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
                    { bool k=false; const bool v=::utils::parsePgBool(ac,k); isAdmin = k && v; }
                    if (isAdmin) allowed = true;
                }
            } catch (...) {}
        }
        if (!allowed) { auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return; }
        db->execSqlSync("DELETE FROM comments WHERE id=$1", commentId);
        ::utils::LruCache::instance().del("reel:" + reelId);
        ::utils::RedisCache::instance().del("reel:" + reelId);
        // No version bump: feed TTL (10s) bounds count staleness, and a bump
        // here would nuke the whole feed cache on every comment delete.
        ::utils::JsonBuilder out;
        out.beginObj().boolField("deleted", true).strField("id", commentId).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::deleteCommentBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::likeReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, reelId](auto&& workerCb) {
            this->likeReelBlocking(req, std::move(workerCb), reelId);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::likeReelBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId) {
    std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (reelId.empty() || reelId.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "like", 30, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    const bool liked = j ? (*j).get("liked", true).asBool() : true;
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "likeReelBlocking")) return;
        auto rex = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned)", reelId);
        if (rex.empty()) { auto r = ::utils::jsonError("reel_not_found"); r->setStatusCode(k404NotFound); cb(r); return; }
        int count = 0;
        bool stateChanged = false;
        if (liked) {
            // likes_count is owned by the sync_reel_likes_count trigger
            // (migration 62 §8, AFTER INSERT): app-side +/-1 here would
            // double-count. Insert idempotently, then read the counter the
            // trigger already updated.
            auto changed = db->execSqlSync(
                "INSERT INTO reel_likes (id,reel_id,user_id) VALUES ($1,$2,$3)"
                " ON CONFLICT (reel_id,user_id) DO NOTHING RETURNING reel_id",
                drogon::utils::getUuid(), reelId, me);
            stateChanged = !changed.empty();
            {
                auto current = db->execSqlSync(
                    "SELECT likes_count FROM reels WHERE id=$1", reelId);
                if (current.empty()) {
                    cb(::utils::jsonResponseStr("{}"));
                    return;
                }
                count = current[0]["likes_count"].as<int>();
            }
        } else {
            // Trigger-owned counter (migration 62 §8): DELETE only, then read.
            auto changed = db->execSqlSync(
                "DELETE FROM reel_likes WHERE reel_id=$1 AND user_id=$2 RETURNING reel_id",
                reelId, me);
            stateChanged = !changed.empty();
            {
                auto current = db->execSqlSync(
                    "SELECT likes_count FROM reels WHERE id=$1", reelId);
                count = current.empty() ? 0 : current[0]["likes_count"].as<int>();
            }
        }
        if (stateChanged && liked) {
            std::string ownerId;
            try { if (!rex[0]["merchant_id"].isNull()) ownerId = rex[0]["merchant_id"].as<std::string>(); } catch (...) {}
            if (!ownerId.empty()) {
                if (ownerId != me) {
                    std::string likerName = me, likerAvatar;
                    try {
                        auto lr = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", me);
                        if (!lr.empty()) { likerName = lr[0]["name"].as<std::string>(); likerAvatar = lr[0]["avatar_uri"].as<std::string>(); }
                    } catch (...) {}
                ::utils::JsonBuilder lxB;
                    lxB.beginObj().strField("reel_id",reelId).strField("actor_id",me).strField("actor_name",likerName).strField("actor_avatar",likerAvatar).endObj();
                    pushNotification(ownerId, "إعجاب جديد ❤️", likerName + " أعجب بـ ريلزك", "like", lxB.take());
                }
            }
        }
        if (stateChanged) {
            ::utils::LruCache::instance().del("reel:" + reelId);
            ::utils::RedisCache::instance().del("reel:" + reelId);
            // No version bump on like toggle: would invalidate the entire
            // feed cache for a one-row count change (TTL bounds staleness).
        }
        ::utils::JsonBuilder out;
        out.beginObj().intField("likes_count", count).boolField("liked", liked).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::likeReelBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal_error");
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
        std::move(cb), ::utils::Governor::Class::Light);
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
            " COALESCE(store_response_time,'') AS store_response_time,"
            " COALESCE(store_payment_info,'') AS store_payment_info,"
            " followers_count,products_count,reels_count,"
            " is_verified,has_subscription,created_at"
             // account_type is NOT NULL (migration 49): matching the bare column
             // lets the partial index idx_merchants_professional_created apply.
             " FROM merchants WHERE is_banned=FALSE AND account_type='professional' ORDER BY created_at DESC LIMIT $1 OFFSET $2", static_cast<long long>(limit), offset);
        ::utils::JsonBuilder out;
        out.beginObj().key("users").beginArr();
        int usersCount = 0;
        for (auto &row : res) {
            const std::string rowId = row["id"].as<std::string>();
            const bool isSelf = (rowId == me);
            out.beginObj().strField("id", rowId).strField("name", row["name"].as<std::string>());
            if (isSelf) {
                try { out.strField("email", row["email"].as<std::string>()); } catch (...) {}
                try { out.strField("phone", row["phone"].as<std::string>()); } catch (...) {}
            }
            try { out.strField("avatar_uri", row["avatar_uri"].as<std::string>()); } catch (...) {}
            try { out.strField("cover_uri", row["cover_uri"].as<std::string>()); } catch (...) {}
            try { out.strField("account_type", row["account_type"].as<std::string>()); } catch (...) { out.strField("account_type", "professional"); }
            try { out.strField("store_description", row["store_description"].as<std::string>()); } catch (...) {}
            try { out.strField("store_address", row["store_address"].as<std::string>()); } catch (...) {}
            try { out.strField("store_response_time", row["store_response_time"].as<std::string>()); } catch (...) {}
            try { out.strField("store_payment_info", row["store_payment_info"].as<std::string>()); } catch (...) {}
            try { out.intField("followers_count", row["followers_count"].as<int>()); } catch (...) { out.intField("followers_count", 0); }
            try { out.intField("products_count", row["products_count"].as<int>()); } catch (...) { out.intField("products_count", 0); }
            try { out.intField("reels_count", row["reels_count"].as<int>()); } catch (...) { out.intField("reels_count", 0); }
            { bool k=false; const bool v=::utils::parsePgBool(row["is_verified"],k); out.boolField("is_verified", k&&v); }
            { bool k=false; const bool v=::utils::parsePgBool(row["has_subscription"],k); out.boolField("has_subscription", k&&v); }
            out.endObj();
            ++usersCount;
        }
        out.endArr().intField("count", usersCount).intField("page", page).intField("limit", limit).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::listMerchantsBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void SocialController::deleteNotification(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->deleteNotificationBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void SocialController::deleteNotificationBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string me = extractUserId(req);
    if (me.empty()) { unauthorized(cb); return; }
    if (!::utils::callerActive(me)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!socialActionAllowed(me, "notif_delete", 60, 60)) {
        auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    try {
        auto db = resolveDb();
        if (!requireDb(db, cb, "deleteNotificationBlocking")) return;
        auto res = db->execSqlSync("DELETE FROM notifications WHERE id=$1 AND user_id=$2 RETURNING id", id, me);
        if (res.empty()) {
            auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        ::utils::JsonBuilder out;
        out.beginObj().boolField("ok", true).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        LOG_ERROR << "SocialController::deleteNotificationBlocking failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    } catch (...) {
        LOG_ERROR << "SocialController::deleteNotificationBlocking failed (unknown)";
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
