#include "ReelController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <optional>
#include "../services/GroqService.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/Cache.h"
#include "../utils/AsyncWorker.h"
#include "../utils/MediaCleanup.h"
#include "../utils/ModerationRunner.h"
#include <drogon/utils/Utilities.h>
#include <atomic>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
#include "../utils/RowJson.h"
#include "../utils/Coalescer.h"
using namespace drogon;
namespace {
const char* const kReelSelect =
    "SELECT r.id,COALESCE(r.product_id::text,'') AS product_id,r.video_uri,r.thumbnail_uri,"
    "COALESCE(r.audio_uri,'') AS audio_uri,COALESCE(r.description,'') AS description,"
    "COALESCE(r.title,'') AS title,COALESCE(r.category,'') AS category,COALESCE(r.language,'') AS language,"
    "COALESCE(r.media_type,'') AS media_type,COALESCE(r.mime_type,'') AS mime_type,"
    "COALESCE(r.file_size,0) AS file_size,COALESCE(r.duration_seconds,0) AS duration_seconds,"
    "COALESCE(r.width,0) AS width,COALESCE(r.height,0) AS height,"
    "r.views_count,r.likes_count,r.comments_count,r.merchant_id,r.merchant_name,"
    "COALESCE(NULLIF(r.merchant_avatar,''),COALESCE(m.avatar_uri,'')) AS merchant_avatar,"
    "COALESCE(r.moderation_status,'approved') AS moderation_status,"
    "r.date_added,r.created_at "
    "FROM reels r LEFT JOIN merchants m ON m.id = r.merchant_id ";
const char* const kReelDetailCols =
    "SELECT id,COALESCE(product_id::text,'') AS product_id,video_uri,thumbnail_uri,"
    "COALESCE(audio_uri,'') AS audio_uri,COALESCE(description,'') AS description,"
    "COALESCE(title,'') AS title,COALESCE(category,'') AS category,COALESCE(language,'') AS language,"
    "COALESCE(media_type,'') AS media_type,COALESCE(mime_type,'') AS mime_type,"
    "COALESCE(file_size,0) AS file_size,COALESCE(duration_seconds,0) AS duration_seconds,"
    "COALESCE(width,0) AS width,COALESCE(height,0) AS height,"
    "views_count,likes_count,comments_count,merchant_id,merchant_name,"
    "COALESCE(NULLIF(merchant_avatar,''),COALESCE((SELECT avatar_uri FROM merchants WHERE id = reels.merchant_id),'')) AS merchant_avatar,"
    "COALESCE(moderation_status,'approved') AS moderation_status,"
    "date_added,created_at FROM reels ";
void buildReelJson(const drogon::orm::Row& r, Json::Value& j) {
    j["id"] = r["id"].as<std::string>();
    j["video_uri"] = r["video_uri"].isNull() ? "" : r["video_uri"].as<std::string>();
    j["thumbnail_uri"] = r["thumbnail_uri"].isNull() ? "" : r["thumbnail_uri"].as<std::string>();
    j["audio_uri"] = r["audio_uri"].isNull() ? "" : r["audio_uri"].as<std::string>();
    j["description"] = r["description"].isNull() ? "" : r["description"].as<std::string>();
    j["product_id"] = r["product_id"].isNull() ? "" : r["product_id"].as<std::string>();
    if (!r["title"].isNull()) j["title"] = r["title"].as<std::string>();
    if (!r["category"].isNull()) j["category"] = r["category"].as<std::string>();
    if (!r["language"].isNull()) j["language"] = r["language"].as<std::string>();
    j["media_type"] = r["media_type"].isNull() ? "" : r["media_type"].as<std::string>();
    j["mime_type"] = r["mime_type"].isNull() ? "" : r["mime_type"].as<std::string>();
    try { j["file_size"] = Json::Int64(r["file_size"].as<long long>()); } catch (...) { j["file_size"] = Json::Int64(0); }
    try { j["duration_seconds"] = r["duration_seconds"].as<int>(); } catch (...) { j["duration_seconds"] = 0; }
    try { j["width"] = r["width"].as<int>(); } catch (...) { j["width"] = 0; }
    try { j["height"] = r["height"].as<int>(); } catch (...) { j["height"] = 0; }
    j["is_visible"] = true;
    j["moderation_status"] = r["moderation_status"].isNull() ? "approved" : r["moderation_status"].as<std::string>();
    try { j["created_at"] = r["created_at"].isNull() ? "" : r["created_at"].as<std::string>(); } catch (...) { j["created_at"] = ""; }
    if (!r["merchant_id"].isNull()) j["merchant_id"] = r["merchant_id"].as<std::string>();
    if (!r["merchant_name"].isNull()) j["merchant_name"] = r["merchant_name"].as<std::string>();
    j["merchant_avatar"] = r["merchant_avatar"].isNull() ? "" : r["merchant_avatar"].as<std::string>();
    try { j["views_count"] = r["views_count"].as<int>(); } catch (...) { j["views_count"] = 0; }
    try { j["likes_count"] = r["likes_count"].as<int>(); } catch (...) { j["likes_count"] = 0; }
    try { j["comments_count"] = r["comments_count"].as<int>(); } catch (...) { j["comments_count"] = 0; }
    try { j["date_added"] = Json::Int64(r["date_added"].as<long long>()); } catch (...) {}
}
// Direct row -> JSON writer for the reel feed. The detail endpoint keeps
// using the jsoncpp tree (it serves a single object), but a feed page used to
// build a tree of thousands of nodes and then serialise it a second time.
// Writing straight from the row removes the tree and most of the CPU cost of
// a reel page.
void appendReelJson(std::string& out, const drogon::orm::Row& r) {
    ::utils::RowJson j(out);
    j.beginObject();
    j.strField("id", r, "id");
    j.strField("video_uri", r, "video_uri");
    j.strField("thumbnail_uri", r, "thumbnail_uri");
    j.strField("audio_uri", r, "audio_uri");
    j.strField("description", r, "description");
    j.strField("product_id", r, "product_id");
    j.optStrField("title", r, "title");
    j.optStrField("category", r, "category");
    j.optStrField("language", r, "language");
    j.strField("media_type", r, "media_type");
    j.strField("mime_type", r, "mime_type");
    j.i64Field("file_size", r, "file_size", 0);
    j.intField("duration_seconds", r, "duration_seconds", 0);
    j.intField("width", r, "width", 0);
    j.intField("height", r, "height", 0);
    j.boolField("is_visible", true);
    j.strField("moderation_status", r, "moderation_status", "approved");
    j.strField("created_at", r, "created_at");
    j.optStrField("merchant_id", r, "merchant_id");
    j.optStrField("merchant_name", r, "merchant_name");
    j.strField("merchant_avatar", r, "merchant_avatar");
    j.intField("views_count", r, "views_count", 0);
    j.intField("likes_count", r, "likes_count", 0);
    j.intField("comments_count", r, "comments_count", 0);
    j.optI64Field("date_added", r, "date_added");
    j.endObject();
}
bool hostAllowed(const std::string& host) {
    if (host.empty() || host.size() > 253) return false;
    std::string h = host;
    for (auto& c : h) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    const auto colon = h.find(':');
    if (colon != std::string::npos) h = h.substr(0, colon);
    auto endsWith = [&](const std::string& suffix) {
        if (h.size() < suffix.size()) return false;
        if (h.compare(h.size() - suffix.size(), suffix.size(), suffix) != 0) return false;
        return h.size() == suffix.size() || h[h.size() - suffix.size() - 1] == '.';
    };
    if (h == "firebasestorage.googleapis.com") return true;
    if (endsWith("oraclecloud.com")) return true;
    if (endsWith("supabase.co") || endsWith("supabase.in")) return true;
    if (endsWith("r2.cloudflarestorage.com")) return true;
    if (endsWith("cloudinary.com")) return true;
    if (h == "res.cloudinary.com") return true;
    const std::string cdn = ::utils::MediaCleanup::publicBaseUrl();
    if (!cdn.empty()) {
        std::string hh = cdn;
        const auto p = hh.find("://");
        hh = (p == std::string::npos) ? hh : hh.substr(p + 3);
        const auto slash = hh.find('/');
        if (slash != std::string::npos) hh = hh.substr(0, slash);
        const auto cp = hh.find(':');
        if (cp != std::string::npos) hh = hh.substr(0, cp);
        for (auto& c : hh) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        if (!hh.empty() && (h == hh || endsWith("." + hh))) return true;
    }
    if (const char* extra = std::getenv("STORAGE_PUBLIC_HOSTS")) {
        std::string list = extra;
        size_t i = 0;
        while (i < list.size()) {
            size_t j = list.find(',', i);
            std::string one = list.substr(i, j == std::string::npos ? std::string::npos : j - i);
            size_t a = one.find_first_not_of(" \t\r\n");
            size_t b2 = one.find_last_not_of(" \t\r\n");
            if (a != std::string::npos) {
                one = one.substr(a, b2 - a + 1);
                for (auto& c : one) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
                if (!one.empty() && (h == one || endsWith("." + one))) return true;
            }
            if (j == std::string::npos) break;
            i = j + 1;
        }
    }
    return false;
}
bool mediaUrlOk(const std::string& u, bool allowEmpty) {
    if (u.empty()) return allowEmpty;
    if (u.size() > 2048) return false;
    for (char c : u) {
        if (c == ' ' || c == '\r' || c == '\n' || c == '\t') return false;
        if (static_cast<unsigned char>(c) < 0x20) return false;
    }
    // Reel media is public after creation/moderation. Reuse the shared path
    // guard so private routes, temporary files and encoded dot-segments cannot
    // be attached as public video, thumbnail, or audio URLs.
    if (!::utils::MediaCleanup::isSafePublicMediaPath(u)) return false;
    // Local public uploads live below /uploads/products/. Do not accept the
    // broader /uploads/ prefix, which also covers private and temporary files.
    if (u.rfind("/uploads/products/", 0) == 0) return true;
    if (u.rfind("/uploads/", 0) == 0 || u.rfind("/api/v1/media/private/", 0) == 0) return false;
    if (u.rfind("https://", 0) != 0) return false;
    const std::string after = u.substr(8);
    const auto slash = after.find('/');
    std::string host = (slash == std::string::npos) ? after : after.substr(0, slash);
    // Userinfo is never valid for a public media URL and can confuse host
    // allowlisting if a colon is mistaken for the port separator.
    if (host.empty() || host.find('@') != std::string::npos) return false;
    return hostAllowed(host);
}
int readBoundedInt(const Json::Value& j, const char* key, int lo, int hi, int def) {
    if (!j.isMember(key)) return def;
    const Json::Value& v = j[key];
    if (!v.isNumeric()) return def;
    double d = 0;
    try { d = v.asDouble(); } catch (...) { return def; }
    if (!(d == d)) return def;
    const long long asInt = static_cast<long long>(d);
    if (static_cast<double>(asInt) != d) return def;
    if (asInt < lo || asInt > hi) return -1;
    return static_cast<int>(asInt);
}

// ---------------------------------------------------------------------------
// Reel feed query parsing / caching
// ---------------------------------------------------------------------------
struct ReelListQuery {
    int limit = 20;
    std::string merchantId;
    std::string cursor;
    bool hasCursor = false;
    long long cursorDate = 0;
    std::string cursorId;
    const char* errorCode = nullptr;  // set when the request is malformed
};

bool parseReelListQuery(const drogon::HttpRequestPtr& req, ReelListQuery& q) {
    int limit = 20;
    try { if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit")); } catch (...) {}
    q.limit = std::clamp(limit, 1, 40);

    q.merchantId = req->getParameter("merchant_id");
    if (q.merchantId.empty()) q.merchantId = req->getParameter("merchantId");
    if (q.merchantId.empty()) q.merchantId = req->getParameter("user_id");
    if (q.merchantId.size() > 128) q.merchantId.resize(128);

    q.cursor = req->getParameter("cursor");
    if (q.cursor.size() > 512) { q.errorCode = "invalid_cursor"; return false; }
    if (!q.cursor.empty()) {
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(q.cursor);
        const auto sep = decoded.find(':');
        if (sep == std::string::npos) { q.errorCode = "invalid_cursor"; return false; }
        try {
            q.cursorDate = std::stoll(decoded.substr(0, sep));
            q.cursorId = decoded.substr(sep + 1);
            if (q.cursorId.size() > 128) { q.errorCode = "invalid_cursor"; return false; }
            q.hasCursor = !q.cursorId.empty();
        } catch (...) {
            q.errorCode = "invalid_cursor";
            return false;
        }
    }
    return true;
}

std::string reelListCacheKey(const ReelListQuery& q) {
    const std::string rawKey = q.merchantId + ":" + q.cursor + ":" + std::to_string(q.limit);
    return ::utils::LruCache::versionedKey("reels", rawKey);
}

std::string packReelListCache(const std::string& nextCursor, bool hasMore, std::size_t count,
                               const std::string& body) {
    std::string out;
    out.reserve(body.size() + 64);
    out += nextCursor;
    out.push_back('\n');
    out += hasMore ? "1" : "0";
    out.push_back('\n');
    out += std::to_string(count);
    out.push_back('\n');
    out += body;
    return out;
}

HttpResponsePtr reelListResponseFromCache(const std::string& cached, const char* hitVal) {
    std::string cursorOut, bodyOut, hasMoreOut = "false", totalOut;
    if (!cached.empty() && cached[0] != '[') {
        const size_t p1 = cached.find('\n');
        const size_t p2 = p1 == std::string::npos ? std::string::npos : cached.find('\n', p1 + 1);
        const size_t p3 = p2 == std::string::npos ? std::string::npos : cached.find('\n', p2 + 1);
        if (p1 != std::string::npos && p2 != std::string::npos && p3 != std::string::npos) {
            cursorOut = cached.substr(0, p1);
            hasMoreOut = cached.substr(p1 + 1, p2 - p1 - 1) == "1" ? "true" : "false";
            totalOut = cached.substr(p2 + 1, p3 - p2 - 1);
            bodyOut = cached.substr(p3 + 1);
        } else {
            bodyOut = cached;
        }
    } else {
        bodyOut = cached;
    }
    auto r = HttpResponse::newHttpResponse();
    // Move instead of copy: the reel feed payload is tens of kilobytes.
    r->setBody(std::move(bodyOut));
    ::utils::markJson(r);
    r->addHeader("X-Cache", hitVal);
    r->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
    r->addHeader("X-Has-More", hasMoreOut);
    if (!cursorOut.empty()) {
        r->addHeader("X-Next-Cursor", cursorOut);
        r->addHeader("X-Prefetch-Next", cursorOut);
    }
    if (!totalOut.empty()) r->addHeader("X-Total-Count", totalOut);
    return r;
}

// Event-loop fast path: answer from the in-process L1 map without occupying a
// worker thread.
std::optional<HttpResponsePtr> fastReelListResponse(const drogon::HttpRequestPtr& req) {
    ReelListQuery q;
    if (!parseReelListQuery(req, q)) return std::nullopt;
    const std::string cacheKey = reelListCacheKey(q);
    auto cached = ::utils::LruCache::instance().getShared(cacheKey);
    if (!cached) return std::nullopt;
    return reelListResponseFromCache(*cached, "HIT");
}
}
void ReelController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Fast path: a feed page that is already in the in-process L1 map is
    // answered straight from the I/O thread.
    ::utils::serveFastOrOffload(
        [req]() -> std::optional<HttpResponsePtr> { return fastReelListResponse(req); },
        [this, req](std::function<void(const HttpResponsePtr&)>&& inner) {
            ::utils::offloadCallback(::utils::WorkerPools::readPool(),
                [this, req](auto&& workerCb) {
                    this->listBlocking(req, std::move(workerCb));
                },
                std::move(inner));
        },
        std::move(cb));
}
void ReelController::listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ReelListQuery q;
    if (!parseReelListQuery(req, q)) {
        Json::Value e; e["error"] = q.errorCode ? q.errorCode : "invalid_request";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const int limit = q.limit;
    const std::string& merchantId = q.merchantId;
    const bool hasCursor = q.hasCursor;
    const long long cursorDate = q.cursorDate;
    const std::string& cursorId = q.cursorId;
    const int fetchLimit = std::min(limit + 1, 101);
    const std::string cacheKey = reelListCacheKey(q);
    if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
        cb(reelListResponseFromCache(*c, "HIT"));
        return;
    }
    std::string rv;
    if (::utils::RedisCache::instance().get(cacheKey, rv)) {
        // Build the response first, then move the value into the L1 map.
        auto resp = reelListResponseFromCache(rv, "HIT-REDIS");
        ::utils::LruCache::instance().put(cacheKey, std::move(rv), 10);
        cb(resp);
        return;
    }
    // Coalesce identical concurrent work: one query serves every request
    // that asked for the same reel page while it was running.
    auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
    auto isLeader = std::make_shared<std::atomic<bool>>(false);
    auto sink = [cbHolder, isLeader](const std::string& payload, bool ok) {
        if (isLeader->load(std::memory_order_acquire))
            return;  // the leader answers by itself
        HttpResponsePtr resp;
        if (ok && !payload.empty()) {
            resp = reelListResponseFromCache(payload, "HIT-COALESCED");
        } else {
            Json::Value err;
            err["error"] = "internal";
            resp = ::utils::jsonResponse(err);
            resp->setStatusCode(k500InternalServerError);
        }
        (*cbHolder)(resp);
    };
    const auto joined = ::utils::Coalescer::join(cacheKey, sink);
    if (joined.role == ::utils::Coalescer::Role::Ready) {
        auto resp = reelListResponseFromCache(joined.payload, "HIT-COALESCED");
        (*cbHolder)(resp);
        return;
    }
    if (joined.role == ::utils::Coalescer::Role::Rejected) {
        auto resp = ::utils::makeError("overloaded", k503ServiceUnavailable);
        resp->addHeader("Retry-After", "2");
        (*cbHolder)(resp);
        return;
    }
    if (joined.role == ::utils::Coalescer::Role::Follower) {
        return;  // the leader publishes the result through the sink
    }
    isLeader->store(true, std::memory_order_release);
    ::utils::FlightGuard flight(cacheKey, true);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return; }
        drogon::orm::Result res{nullptr};
        if (hasCursor) {
            const std::string boundary = " WHERE r.is_deleted=false AND r.is_visible=true AND COALESCE(r.moderation_status,'approved')='approved' AND (r.date_added < $1 OR (r.date_added = $1 AND r.id < $2))";
            if (!merchantId.empty()) {
                res = db->execSqlSync(
                    std::string(kReelSelect) + boundary + " AND r.merchant_id=$3" +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT " + std::to_string(fetchLimit),
                    cursorDate, cursorId, merchantId);
            } else {
                res = db->execSqlSync(
                    std::string(kReelSelect) + boundary +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT " + std::to_string(fetchLimit),
                    cursorDate, cursorId);
            }
        } else {
            const std::string baseWhere = " WHERE r.is_deleted=false AND r.is_visible=true AND COALESCE(r.moderation_status,'approved')='approved'";
            if (!merchantId.empty()) {
                res = db->execSqlSync(
                    std::string(kReelSelect) + baseWhere + " AND r.merchant_id=$1" +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT " + std::to_string(fetchLimit),
                    merchantId);
            } else {
                res = db->execSqlSync(
                    std::string(kReelSelect) + baseWhere +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT " + std::to_string(fetchLimit));
            }
        }
        const bool hasMore = res.size() > static_cast<std::size_t>(limit);
        // The page is written straight into the output buffer: no jsoncpp
        // tree, no second serialisation pass.
        const std::size_t rowCount = std::min<std::size_t>(res.size(), static_cast<std::size_t>(limit));
        std::string body;
        body.reserve(rowCount * 700 + 64);
        std::size_t emitted = 0;
        body.push_back('[');
        for (std::size_t i = 0; i < rowCount; ++i) {
            const auto &r = res[i];
            if (r["id"].isNull()) continue;
            if (emitted) body.push_back(',');
            appendReelJson(body, r);
            ++emitted;
        }
        body.push_back(']');
        std::string nextCursor;
        if (hasMore && emitted > 0) {
            const auto &last = res[static_cast<std::size_t>(limit - 1)];
            nextCursor = ::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>()) + ":" + last["id"].as<std::string>());
        }
        std::string cacheVal = packReelListCache(nextCursor, hasMore, emitted, body);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(std::move(body));
        ::utils::markJson(resp);
        resp->addHeader("X-Cache", "MISS");
        resp->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
        resp->addHeader("X-Has-More", hasMore ? "true" : "false");
        if (!nextCursor.empty()) {
            resp->addHeader("X-Next-Cursor", nextCursor);
            resp->addHeader("X-Prefetch-Next", nextCursor);
            resp->addHeader("Link", "</api/v1/reels?limit=" + std::to_string(limit) + "&cursor=" + nextCursor + ">; rel=\"next\"");
        }
        resp->addHeader("X-Total-Count", std::to_string(emitted));
        // Wake up the followers that parked on this flight with the very
        // same payload.
        flight.publish(cacheVal);
        ::utils::RedisCache::instance().set(cacheKey, cacheVal, 10);
        ::utils::LruCache::instance().put(cacheKey, std::move(cacheVal), 10);
        (*cbHolder)(resp);
    } catch (const std::exception& e) {
        LOG_ERROR << "reel list failed: " << e.what();
        Json::Value err; err["error"] = "internal";
        auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError);
        (*cbHolder)(r);
    }
}
void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ReelController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    try {
        std::string id = (*j).get("id","").asString();
        if (id.empty()) id = drogon::utils::getUuid();
        if (id.size() > 128) { Json::Value e; e["error"]="invalid id"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string merchant_id = (*j).get("merchant_id","").asString();
        if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
        if (merchant_id.empty()) merchant_id = uid;
        if (merchant_id != uid) { Json::Value e; e["error"]="forbidden: merchant mismatch"; auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        std::string title = (*j).get("title","").asString();
        if (title.size() > 200) title.resize(200);
        std::string desc = (*j).get("description","").asString();
        if (desc.empty()) desc = (*j).get("caption","").asString();
        if (desc.size() > 2000) desc = desc.substr(0,2000);
        std::string cat = (*j).get("category","").asString();
        if (cat.size() > 100) cat.resize(100);
        std::string lang = (*j).get("language","ar").asString();
        if (lang.size() > 16) lang.resize(16);
        std::string merchant_name = (*j).get("merchant_name","").asString();
        if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
        if (merchant_name.size() > 200) merchant_name.resize(200);
        std::string video_uri = (*j).get("video_uri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("videoUri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("video_url","").asString();
        if (!mediaUrlOk(video_uri, false)) { Json::Value e; e["error"]="invalid video"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string thumb = (*j).get("thumbnail_uri","").asString();
        if (thumb.empty()) thumb = (*j).get("thumbnailUri","").asString();
        if (!mediaUrlOk(thumb, true)) { Json::Value e; e["error"]="invalid thumbnail"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string audio = (*j).get("audio_uri","").asString();
        if (audio.empty()) audio = (*j).get("audioUri","").asString();
        if (!mediaUrlOk(audio, true)) { Json::Value e; e["error"]="invalid audio"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string product_id = (*j).get("product_id","").asString();
        if (product_id.empty()) product_id = (*j).get("productId","").asString();
        if (product_id.size() > 128) { Json::Value e; e["error"]="invalid product_id"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        int duration = readBoundedInt(*j, "duration_seconds", 0, 180, 0);
        if (duration < 0) { Json::Value e; e["error"]="invalid duration_seconds"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        int width = readBoundedInt(*j, "width", 0, 8192, 0);
        if (width < 0) { Json::Value e; e["error"]="invalid width"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        int height = readBoundedInt(*j, "height", 0, 8192, 0);
        if (height < 0) { Json::Value e; e["error"]="invalid height"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        const std::string mediaType = (*j).get("media_type","video").asString() == "audio" ? "audio" : "video";
        const std::string mimeType = ::utils::MediaCleanup::mimeForExtension(::utils::MediaCleanup::extensionOf(video_uri));
        const long long fileSize = ::utils::MediaCleanup::fileSizeOf(video_uri);
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto merchant = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri FROM merchants WHERE id=$1", merchant_id);
        if (merchant.empty()) { Json::Value e; e["error"]="merchant not found"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        if (merchant_name.empty()) merchant_name = merchant[0]["name"].as<std::string>();
        if (merchant_name.size() > 200) merchant_name.resize(200);
        const std::string merchant_avatar = merchant[0]["avatar_uri"].as<std::string>();
        // Idempotency: Android retries an outbox item after network loss, so
        // the same owner may POST the same ID after the original insert committed.
        auto respondExisting = [&]() -> bool {
            auto dup = db->execSqlSync(
                "SELECT merchant_id,COALESCE(product_id::text,'') AS product_id,"
                "video_uri,COALESCE(thumbnail_uri,'') AS thumbnail_uri,COALESCE(audio_uri,'') AS audio_uri,"
                "COALESCE(moderation_status,'approved') AS moderation_status,is_visible "
                "FROM reels WHERE id=$1 LIMIT 1", id);
            if (dup.empty()) return false;
            const std::string existingOwner = dup[0]["merchant_id"].isNull()
                ? std::string{} : dup[0]["merchant_id"].as<std::string>();
            if (existingOwner != uid) {
                Json::Value e; e["error"]="reel_exists";
                auto r=::utils::jsonResponse(e); r->setStatusCode(k409Conflict); cb(r);
                return true;
            }
            const std::string existingStatus = dup[0]["moderation_status"].as<std::string>();
            bool dbVisible = false;
            try { dbVisible = !dup[0]["is_visible"].isNull() && dup[0]["is_visible"].as<bool>(); } catch (...) {}
            // Public feeds require both approved moderation and visibility.
            const bool existingVisible = dbVisible && existingStatus == "approved";
            Json::Value out;
            out["id"] = id;
            out["message"] = "already_exists";
            out["status"] = existingVisible ? "published"
                : (existingStatus == "rejected" ? "rejected"
                   : (existingStatus == "approved" ? "hidden" : "pending_moderation"));
            out["moderation_status"] = existingStatus;
            out["is_visible"] = existingVisible;
            out["product_id"] = dup[0]["product_id"].as<std::string>();
            out["video_uri"] = dup[0]["video_uri"].as<std::string>();
            out["thumbnail_uri"] = dup[0]["thumbnail_uri"].as<std::string>();
            out["audio_uri"] = dup[0]["audio_uri"].as<std::string>();
            out["merchant_id"] = existingOwner;
            cb(::utils::jsonResponse(out));
            return true;
        };
        if (respondExisting()) return;
        if (!product_id.empty()) {
            auto prow = db->execSqlSync("SELECT 1 FROM products WHERE id=$1 AND is_deleted=false", product_id);
            if (prow.empty()) {
                Json::Value e; e["error"]="product_not_found";
                auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
            }
        }
        bool isVisible = false;
        std::string publishStatus = "pending_moderation";
        std::string publishMessage = "submitted_for_moderation";
        std::string finalDesc = desc;
        if (g_groq) {
            try {
                services::ModerationResult mod = ::utils::moderateOnPool(title, cat, desc, lang, 6, 8);
                if (mod.providerFailed) {
                    isVisible = false;
                    publishStatus = "pending_moderation";
                    publishMessage = "submitted_for_moderation";
                    LOG_WARN << "reel-moderation: provider unavailable, setting is_visible=false for id=" << id;
                } else if (!mod.isSafe) {
                    Json::Value err;
                    err["error"] = "content_policy_violation";
                    err["reason"] = mod.reason.empty() ? "content violated community safety guidelines" : mod.reason;
                    auto r = ::utils::jsonResponse(err);
                    r->setStatusCode(k422UnprocessableEntity);
                    cb(r);
                    return;
                } else {
                    isVisible = true;
                    publishStatus = "published";
                    publishMessage = "published";
                    if (!mod.generatedDescription.empty() && mod.generatedDescription != desc) {
                        finalDesc = mod.generatedDescription;
                        if (finalDesc.size() > 2000) finalDesc.resize(2000);
                    }
                }
            } catch (const std::exception& e) {
                isVisible = false;
                publishStatus = "pending_moderation";
                publishMessage = "submitted_for_moderation";
                LOG_WARN << "reel-moderation: error during check, keeping is_visible=false for id=" << id << ": " << e.what();
            }
        }
        const std::string sqlWithProduct =
            "INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,audio_uri,description,title,category,language,"
            "media_type,mime_type,file_size,duration_seconds,width,height,merchant_id,merchant_name,merchant_avatar,is_visible,moderation_status) "
            "VALUES ($1,$2::text,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12::bigint,$13,$14,$15,$16,$17,$18,$19::boolean,$20) ON CONFLICT (id) DO NOTHING RETURNING id";
        const std::string sqlWithoutProduct =
            "INSERT INTO reels (id,video_uri,thumbnail_uri,audio_uri,description,title,category,language,"
            "media_type,mime_type,file_size,duration_seconds,width,height,merchant_id,merchant_name,merchant_avatar,is_visible,moderation_status) "
            "VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11::bigint,$12,$13,$14,$15,$16,$17,$18::boolean,$19) ON CONFLICT (id) DO NOTHING RETURNING id";
        auto trx = db->newTransaction();
        if (!trx) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        drogon::orm::Result ins{nullptr};
        const std::string visibleStr = isVisible ? "true" : "false";
        const std::string moderationStatus = isVisible ? "approved" : "pending";
        if (product_id.empty()) {
            ins = trx->execSqlSync(sqlWithoutProduct,
                                   id, video_uri, thumb, audio, finalDesc, title, cat, lang,
                                   mediaType, mimeType, std::to_string(fileSize),
                                   std::to_string(duration), std::to_string(width), std::to_string(height),
                                   merchant_id, merchant_name, merchant_avatar, visibleStr, moderationStatus);
        } else {
            ins = trx->execSqlSync(sqlWithProduct,
                                   id, product_id, video_uri, thumb, audio, finalDesc, title, cat, lang,
                                   mediaType, mimeType, std::to_string(fileSize),
                                   std::to_string(duration), std::to_string(width), std::to_string(height),
                                   merchant_id, merchant_name, merchant_avatar, visibleStr, moderationStatus);
        }
        if (ins.empty()) {
            try { trx->rollback(); } catch (...) {}
            trx.reset();
            if (respondExisting()) return;
            Json::Value e; e["error"]="reel not created";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        const std::string kindRef = "reels";
        {
            // One batched statement pair instead of two per media URL.
            std::vector<std::string> mediaUrls;
            mediaUrls.reserve(3);
            if (!video_uri.empty()) mediaUrls.push_back(video_uri);
            if (!thumb.empty()) mediaUrls.push_back(thumb);
            if (!audio.empty()) mediaUrls.push_back(audio);
            ::utils::MediaCleanup::attachUrls(trx, ::utils::AssetKind::Reel, uid, kindRef, id, mediaUrls);
        }
        trx->setCommitCallback([id](bool ok) {
            if (!ok) {
                LOG_ERROR << "reel create commit FAILED, reel " << id << " was NOT saved";
            }
        });
        trx.reset();
        ::utils::LruCache::incrementReelVersion();
        Json::Value out;
        out["id"] = id;
        out["message"] = publishMessage;
        out["status"] = publishStatus;
        out["moderation_status"] = moderationStatus;
        out["is_visible"] = isVisible;
        out["video_uri"] = video_uri;
        out["thumbnail_uri"] = thumb;
        out["audio_uri"] = audio;
        out["product_id"] = product_id;
        out["merchant_id"] = merchant_id;
        out["merchant_name"] = merchant_name;
        out["merchant_avatar"] = merchant_avatar;
        out["file_size"] = Json::Int64(fileSize);
        out["mime_type"] = mimeType;
        out["media_type"] = mediaType;
        out["duration_seconds"] = duration;
        out["width"] = width;
        out["height"] = height;
        cb(::utils::jsonResponse(out));
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        if (!isVisible && g_groq) {
            const std::string ctitle=title, ccat=cat, cdesc=finalDesc, clang=lang, cid=id;
            drogon::app().getLoop()->runAfter(5.0, [ctitle, ccat, cdesc, clang, cid] {
                const bool queued = ::utils::WorkerPools::aiPool().enqueue([ctitle, ccat, cdesc, clang, cid]{
                    try {
                        if (!g_db || !g_groq) return;
                        services::ModerationResult mod = g_groq->moderate(ctitle, ccat, cdesc, clang);
                        if (!mod.providerFailed) {
                            const char* moderationSql = mod.isSafe
                                ? "UPDATE reels SET is_visible=true, moderation_status='approved' WHERE id=$1 AND is_deleted=false AND moderation_status='pending' RETURNING id"
                                : "UPDATE reels SET is_visible=false, moderation_status='rejected' WHERE id=$1 AND is_deleted=false AND moderation_status='pending' RETURNING id";
                            const auto changed = g_db->execSqlSync(moderationSql, cid);
                            if (!changed.empty()) {
                                // The detail endpoint caches both bodies and 404s.
                                // Evict both tiers when a pending reel transitions so
                                // newly approved media is immediately visible, and a
                                // concurrent admin decision cannot leave stale details.
                                ::utils::LruCache::instance().del("reel:" + cid);
                                ::utils::RedisCache::instance().del("reel:" + cid);
                                ::utils::LruCache::incrementReelVersion();
                                if (mod.isSafe)
                                    LOG_INFO << "reel-moderation: background retry confirmed safe, published id=" << cid;
                                else
                                    LOG_WARN << "reel-moderation: background retry confirmed unsafe, rejected id=" << cid;
                            }
                        }
                    } catch (...) {}
                });
                if (!queued) LOG_ERROR << "reel-moderation: retry dropped (aiPool saturated), reel stays pending for admin review id=" << cid;
            });
        }
        return;
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = "internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req, id](auto&& workerCb) {
            this->getOneBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void ReelController::getOneBlocking(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        const std::string cacheKey = "reel:" + id;
        auto serveDetail = [&](const std::string& body, const char* hitVal) {
            auto r = HttpResponse::newHttpResponse();
            r->setBody(body);
            ::utils::markJson(r);
            r->addHeader("X-Cache", hitVal);
            cb(r);
        };
        auto serve404 = [&]() {
            Json::Value e; e["error"]="not_found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r);
        };
        if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
            if (*c == "__404__") { serve404(); return; }
            serveDetail(*c, "HIT");
            return;
        }
        std::string redisBody;
        if (::utils::RedisCache::instance().get(cacheKey, redisBody)) {
            ::utils::LruCache::instance().put(cacheKey, redisBody, 10);
            if (redisBody == "__404__") { serve404(); return; }
            serveDetail(redisBody, "HIT-REDIS");
            return;
        }
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync(
            std::string(kReelDetailCols) + "WHERE id=$1 AND is_deleted=false AND is_visible=true AND COALESCE(moderation_status,'approved')='approved'", id);
        if (res.empty()) {
            ::utils::LruCache::instance().put(cacheKey, "__404__", 5);
            ::utils::RedisCache::instance().set(cacheKey, "__404__", 5);
            serve404();
            return;
        }
        Json::Value j;
        buildReelJson(res[0], j);
        // utils::jsonString is the same writer the rest of the backend uses;
        // it is several times faster than jsoncpp's own serialiser.
        const std::string body = ::utils::jsonString(j);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        ::utils::markJson(resp);
        resp->addHeader("X-Cache", "MISS");
        ::utils::LruCache::instance().put(cacheKey, body, 10);
        ::utils::RedisCache::instance().set(cacheKey, body, 10);
        cb(resp);
    } catch (...) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->removeBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void ReelController::removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"]="unauthorized";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["merchant_id"].as<std::string>() != uid) {
            Json::Value e; e["error"]="forbidden";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        db->execSqlSync("UPDATE reels SET is_deleted=true WHERE id=$1", id);
        ::utils::MediaCleanup::markDeletedByRef(db, "reels", id);
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        ::utils::LruCache::incrementReelVersion();
        Json::Value out; out["message"]="deleted";
        out["id"]=id;
        out["media_purge"]="scheduled";
        cb(::utils::jsonResponse(out));
    } catch (...) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::update(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->updateBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ReelController::updateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"] = "invalid_id";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto j = req->getJsonObject();
    if (!j) {
        Json::Value e; e["error"] = "invalid json";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync(
            "SELECT merchant_id, COALESCE(moderation_status,'approved') AS moderation_status, "
            "COALESCE(title,'') AS title, COALESCE(category,'') AS category, "
            "COALESCE(description,'') AS description, is_visible "
            "FROM reels WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["merchant_id"].as<std::string>() != uid) {
            Json::Value e; e["error"]="forbidden";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        const std::string oldTitle = chk[0]["title"].as<std::string>();
        const std::string oldCategory = chk[0]["category"].as<std::string>();
        const std::string oldDescription = chk[0]["description"].as<std::string>();
        const std::string oldModerationStatus = chk[0]["moderation_status"].as<std::string>();
        const bool oldIsVisible = !chk[0]["is_visible"].isNull() && chk[0]["is_visible"].as<bool>();
        const bool hasVisibilityField = j->isMember("is_visible") || j->isMember("isVisible");
        const bool requestedVisibility = j->isMember("is_visible")
            ? j->get("is_visible", true).asBool()
            : j->get("isVisible", true).asBool();

        std::string nextTitle = oldTitle;
        std::string nextCategory = oldCategory;
        std::string nextDescription = oldDescription;
        std::vector<std::string> sets;
        std::vector<std::string> vals;
        auto pushSet = [&](const std::string& col, const std::string& v, const char* cast = nullptr) {
            std::string ph = "$" + std::to_string(vals.size() + 1);
            if (cast != nullptr && cast[0] != '\0') ph += cast;
            sets.push_back(col + "=" + ph);
            vals.push_back(v);
        };
        if (j->isMember("description") || j->isMember("caption")) {
            std::string desc = j->get("description","").asString();
            if (desc.empty()) desc = j->get("caption","").asString();
            if (desc.size() > 2000) desc.resize(2000);
            nextDescription = desc;
            pushSet("description", desc);
        }
        if (j->isMember("title")) {
            std::string t = j->get("title","").asString();
            if (t.size() > 200) t.resize(200);
            nextTitle = t;
            pushSet("title", t);
        }
        if (j->isMember("category")) {
            std::string c = j->get("category","").asString();
            if (c.size() > 100) c.resize(100);
            nextCategory = c;
            pushSet("category", c);
        }
        // Any public-content change must pass moderation again. Previously an
        // owner could edit the title, category or caption of an approved reel
        // and retain its approved/visible flags without re-running moderation.
        const bool contentChanged = nextTitle != oldTitle ||
                                    nextCategory != oldCategory ||
                                    nextDescription != oldDescription;
        bool moderationPending = false;
        bool responseVisible = oldIsVisible;
        std::string responseModerationStatus = oldModerationStatus;
        if (contentChanged) {
            bool approved = false;
            if (g_groq) {
                try {
                    const auto mod = ::utils::moderateOnPool(
                        nextTitle, nextCategory, nextDescription, "ar", 6, 8);
                    if (mod.providerFailed) {
                        moderationPending = true;
                    } else if (!mod.isSafe) {
                        Json::Value e; e["error"]="content_policy_violation";
                        e["reason"] = mod.reason.empty()
                            ? "content violated community safety guidelines" : mod.reason;
                        auto r = ::utils::jsonResponse(e);
                        r->setStatusCode(k422UnprocessableEntity);
                        cb(r);
                        return;
                    } else {
                        approved = true;
                    }
                } catch (const std::exception& e) {
                    LOG_WARN << "reel-update moderation unavailable; keeping updated content hidden for id="
                             << id << ": " << e.what();
                    moderationPending = true;
                } catch (...) {
                    moderationPending = true;
                }
            } else {
                moderationPending = true;
            }

            if (moderationPending) {
                // Save the owner's edit but never leave unmoderated text public.
                pushSet("is_visible", "false", "::boolean");
                pushSet("moderation_status", "pending");
                responseVisible = false;
                responseModerationStatus = "pending";
            } else if (approved) {
                responseVisible = hasVisibilityField ? requestedVisibility : oldIsVisible;
                pushSet("is_visible", responseVisible ? "true" : "false", "::boolean");
                pushSet("moderation_status", "approved");
                responseModerationStatus = "approved";
            }
        } else if (hasVisibilityField) {
            if (requestedVisibility && oldModerationStatus != "approved") {
                Json::Value e; e["error"]="reel_not_approved";
                auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
            }
            responseVisible = requestedVisibility;
            pushSet("is_visible", requestedVisibility ? "true" : "false", "::boolean");
        }
        if (sets.empty()) {
            Json::Value out; out["id"]=id; out["message"]="updated";
            cb(::utils::jsonResponse(out));
            return;
        }
        std::string setSql;
        for (std::size_t i = 0; i < sets.size(); ++i) {
            if (i) setSql += ",";
            setSql += sets[i];
        }
        const std::size_t n = vals.size();
        const std::string idPh = "$" + std::to_string(n + 1);
        const std::string uidPh = "$" + std::to_string(n + 2);
        const std::string sql = "UPDATE reels SET " + setSql + " WHERE id=" + idPh + " AND merchant_id=" + uidPh + " AND is_deleted=false RETURNING id";
        drogon::orm::Result upd{nullptr};
        const std::string p0 = vals.size() > 0 ? vals[0] : id;
        const std::string p1 = vals.size() > 1 ? vals[1] : id;
        const std::string p2 = vals.size() > 2 ? vals[2] : id;
        const std::string p3 = vals.size() > 3 ? vals[3] : id;
        const std::string p4 = vals.size() > 4 ? vals[4] : id;
        switch (n) {
            case 1: upd = db->execSqlSync(sql, p0, id, uid); break;
            case 2: upd = db->execSqlSync(sql, p0, p1, id, uid); break;
            case 3: upd = db->execSqlSync(sql, p0, p1, p2, id, uid); break;
            case 4: upd = db->execSqlSync(sql, p0, p1, p2, p3, id, uid); break;
            case 5: upd = db->execSqlSync(sql, p0, p1, p2, p3, p4, id, uid); break;
            default: break;
        }
        if (n > 5) {
            Json::Value e; e["error"]="too many fields";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        if (upd.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        ::utils::LruCache::incrementReelVersion();
        Json::Value out;
        out["id"]=id;
        out["message"]="updated";
        if (contentChanged) {
            out["moderation_status"] = responseModerationStatus;
            out["is_visible"] = responseVisible;
        }
        cb(::utils::jsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::addView(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->addViewBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void ReelController::addViewBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"] = "invalid_id";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        const std::string debounceKey = "view:" + uid + ":" + id;
        bool redisAvailable = false;
        bool deduped = false;
        {
            std::string probe;
            if (::utils::RedisCache::instance().get(debounceKey, probe)) {
                redisAvailable = true;
                deduped = true;
            }
        }
        if (!redisAvailable) {
            long long n = 0;
            if (::utils::RedisCache::instance().incrWithTtl(debounceKey, 86400, n)) {
                redisAvailable = true;
                deduped = (n > 1);
            }
        }
        if (!redisAvailable) deduped = ::utils::LruCache::viewInstance().get(debounceKey).has_value();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        const std::string countKey = "reel:vc:" + id;
        if (deduped) {
            std::string cachedVc;
            if (redisAvailable && ::utils::RedisCache::instance().get(countKey, cachedVc)) {
                try {
                    int c = std::stoi(cachedVc);
                    Json::Value out;
                    out["views_count"] = c;
                    out["deduped"] = true;
                    cb(::utils::jsonResponse(out));
                    return;
                } catch (...) {}
            }
            auto optVc = ::utils::LruCache::viewInstance().get(countKey);
            if (optVc.has_value()) {
                try {
                    int c = std::stoi(*optVc);
                    Json::Value out;
                    out["views_count"] = c;
                    out["deduped"] = true;
                    cb(::utils::jsonResponse(out));
                    return;
                } catch (...) {}
            }
            auto cur = db->execSqlSync("SELECT views_count FROM reels WHERE id=$1 AND is_deleted=false", id);
            int vc = cur.empty() ? 0 : cur[0]["views_count"].as<int>();
            if (redisAvailable) ::utils::RedisCache::instance().set(countKey, std::to_string(vc), 300);
            ::utils::LruCache::viewInstance().put(countKey, std::to_string(vc), 300);
            Json::Value out;
            out["views_count"] = vc;
            out["deduped"] = true;
            cb(::utils::jsonResponse(out));
            return;
        }
        auto res = db->execSqlSync(
            "UPDATE reels SET views_count=views_count+1 WHERE id=$1 AND is_deleted=false RETURNING views_count", id);
        if (res.empty()) {
            if (redisAvailable) ::utils::RedisCache::instance().del(debounceKey);
            Json::Value e; e["error"] = "not_found";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        int newVc = res[0]["views_count"].as<int>();
        ::utils::LruCache::viewInstance().put(debounceKey, "1", 86400);
        if (redisAvailable) ::utils::RedisCache::instance().set(countKey, std::to_string(newVc), 300);
        ::utils::LruCache::viewInstance().put(countKey, std::to_string(newVc), 300);
        Json::Value out;
        out["views_count"] = newVc;
        out["deduped"] = false;
        cb(::utils::jsonResponse(out));
    } catch (...) {
        Json::Value err; err["error"] = "internal";
        auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
