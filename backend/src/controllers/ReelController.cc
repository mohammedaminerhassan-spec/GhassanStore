#include "ReelController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <algorithm>
#include <cctype>
#include <cstdlib>
#include "../services/GeminiService.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/AsyncWorker.h"
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
using namespace drogon;

void ReelController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req](auto&& workerCb) {
            this->listBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void ReelController::listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int limit = 50;
    try { if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit")); } catch (...) {}
    limit = std::clamp(limit, 1, 100);

    std::string merchantId = req->getParameter("merchant_id");
    if (merchantId.empty()) merchantId = req->getParameter("merchantId");
    if (merchantId.empty()) merchantId = req->getParameter("user_id");
    if (merchantId.size() > 128) merchantId.resize(128);

    const std::string cursor = req->getParameter("cursor");
    bool hasCursor = false;
    long long cursorDate = 0;
    std::string cursorId;

    if (cursor.size() > 512) {
        Json::Value e; e["error"] = "invalid_cursor";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!cursor.empty()) {
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(cursor);
        const auto sep = decoded.find(':');
        if (sep == std::string::npos) {
            Json::Value e; e["error"] = "invalid_cursor";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        try { cursorDate = std::stoll(decoded.substr(0, sep)); cursorId = decoded.substr(sep + 1); hasCursor = !cursorId.empty(); }
        catch (...) { Json::Value e; e["error"] = "invalid_cursor"; auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    }

    const int fetchLimit = std::min(limit + 1, 101);
    const std::string rawKey = merchantId + ":" + cursor + ":" + std::to_string(limit);
    const std::string cacheKey = ::utils::LruCache::versionedKey("reels", rawKey);

    auto serveCached = [&](const std::string& cached, const char* hitVal) {
        std::string cursorOut, bodyOut, hasMoreOut = "false", totalOut;
        if (!cached.empty() && cached[0] != '[') {
            size_t p1 = cached.find('\n');
            size_t p2 = p1 == std::string::npos ? std::string::npos : cached.find('\n', p1 + 1);
            size_t p3 = p2 == std::string::npos ? std::string::npos : cached.find('\n', p2 + 1);
            if (p1 != std::string::npos && p2 != std::string::npos && p3 != std::string::npos) {
                cursorOut = cached.substr(0, p1);
                hasMoreOut = cached.substr(p1 + 1, p2 - p1 - 1) == "1" ? "true" : "false";
                totalOut = cached.substr(p2 + 1, p3 - p2 - 1);
                bodyOut = cached.substr(p3 + 1);
            } else { bodyOut = cached; }
        } else { bodyOut = cached; }
        auto r = HttpResponse::newHttpResponse(); r->setBody(bodyOut); r->addHeader("Content-Type", "application/json"); r->addHeader("X-Cache", hitVal);
        r->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
        r->addHeader("X-Has-More", hasMoreOut);
        if (!cursorOut.empty()) {
            r->addHeader("X-Next-Cursor", cursorOut);
            r->addHeader("X-Prefetch-Next", cursorOut);
        }
        if (!totalOut.empty()) r->addHeader("X-Total-Count", totalOut);
        cb(r);
    };
    if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
        serveCached(*c, "HIT"); return;
    }
    std::string rv;
    if (::utils::RedisCache::instance().get(cacheKey, rv)) {
        ::utils::LruCache::instance().put(cacheKey, rv, 10); serveCached(rv, "HIT-REDIS"); return;
    }

    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto buildReels = [&](const drogon::orm::Result &res) {
            Json::Value arr(Json::arrayValue);
            const std::size_t count = std::min<std::size_t>(res.size(), static_cast<std::size_t>(limit));
            for (std::size_t i = 0; i < count; ++i) {
                auto r = res[i];
                if (r["id"].isNull()) continue;
                Json::Value j;
                j["id"] = r["id"].as<std::string>();
                j["description"] = r["description"].isNull() ? "" : r["description"].as<std::string>();
                if (!r["video_uri"].isNull()) j["video_uri"] = r["video_uri"].as<std::string>();
                if (!r["thumbnail_uri"].isNull()) j["thumbnail_uri"] = r["thumbnail_uri"].as<std::string>();

                if (!r["product_id"].isNull()) j["product_id"] = r["product_id"].as<std::string>(); else j["product_id"] = "";
                j["audio_uri"] = "";
                j["is_visible"] = true;
                if (!r["created_at"].isNull()) { try { j["created_at"] = r["created_at"].as<std::string>(); } catch (...) { j["created_at"] = ""; } } else j["created_at"] = "";
                if (!r["merchant_id"].isNull()) j["merchant_id"] = r["merchant_id"].as<std::string>();
                if (!r["merchant_name"].isNull()) j["merchant_name"] = r["merchant_name"].as<std::string>();
                if (!r["merchant_avatar"].isNull()) j["merchant_avatar"] = r["merchant_avatar"].as<std::string>();
                j["views_count"] = r["views_count"].isNull() ? 0 : r["views_count"].as<int>();
                j["likes_count"] = r["likes_count"].isNull() ? 0 : r["likes_count"].as<int>();
                try { j["comments_count"] = r["comments_count"].isNull() ? 0 : r["comments_count"].as<int>(); } catch (...) { j["comments_count"] = 0; }
                if (!r["date_added"].isNull()) j["date_added"] = Json::Int64(r["date_added"].as<long long>());
                arr.append(std::move(j));
            }
            return arr;
        };

        const std::string boundary = " AND ($1::boolean = false OR date_added < $2 OR (date_added = $2 AND id < $3))";
        drogon::orm::Result res{nullptr};
        if (!merchantId.empty()) {
            res = db->execSqlSync(
                "SELECT id,product_id,video_uri,thumbnail_uri,description,views_count,likes_count,comments_count,merchant_id,merchant_name,merchant_avatar,date_added,created_at "
                "FROM reels WHERE is_deleted=false AND is_visible=true AND merchant_id=$4" + boundary +
                " ORDER BY date_added DESC,id DESC LIMIT " + std::to_string(fetchLimit),
                hasCursor, cursorDate, cursorId, merchantId);
        } else {
            res = db->execSqlSync(
                "SELECT id,product_id,video_uri,thumbnail_uri,description,views_count,likes_count,comments_count,merchant_id,merchant_name,merchant_avatar,date_added,created_at "
                "FROM reels WHERE is_deleted=false AND is_visible=true" + boundary +
                " ORDER BY date_added DESC,id DESC LIMIT " + std::to_string(fetchLimit),
                hasCursor, cursorDate, cursorId);
        }

        const bool hasMore = res.size() > static_cast<std::size_t>(limit);
        Json::Value arr = buildReels(res);
        std::string nextCursor;
        if (hasMore && !arr.empty()) {
            auto last = res[static_cast<std::size_t>(limit - 1)];
            nextCursor = ::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>()) + ":" + last["id"].as<std::string>());
        }

        thread_local Json::StreamWriterBuilder wb;
        wb["indentation"] = ""; wb["emitUTF8"] = true;
        const std::string body = Json::writeString(wb, arr);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        resp->addHeader("Content-Type", "application/json");
        resp->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
        resp->addHeader("X-Total-Count", std::to_string(arr.size()));
        resp->addHeader("X-Cache", "MISS");
        resp->addHeader("X-Has-More", hasMore ? "true" : "false");
        if (!nextCursor.empty()) {
            resp->addHeader("X-Next-Cursor", nextCursor);
            resp->addHeader("X-Prefetch-Next", nextCursor);
            resp->addHeader("Link", "</api/v1/reels?limit=" + std::to_string(limit) + "&cursor=" + nextCursor + ">; rel=\"next\"");
        }
        const std::string cacheVal = nextCursor + "\n" + (hasMore ? "1" : "0") + "\n" + std::to_string(arr.size()) + "\n" + body;
        ::utils::LruCache::instance().put(cacheKey, cacheVal, 10);
        ::utils::RedisCache::instance().set(cacheKey, cacheVal, 10);
        cb(resp);
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = "internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void ReelController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    auto hostAllowed = [](const std::string& host) -> bool {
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
        const char* cdn = std::getenv("CDN_BASE_URL");
        if (cdn && *cdn) {
            std::string b = cdn;
            const auto p = b.find("://");
            std::string hh = (p == std::string::npos) ? b : b.substr(p + 3);
            const auto slash = hh.find('/');
            if (slash != std::string::npos) hh = hh.substr(0, slash);
            const auto cp = hh.find(':');
            if (cp != std::string::npos) hh = hh.substr(0, cp);
            for (auto& c : hh) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
            if (!hh.empty() && (h == hh || endsWith("." + hh) || hh == h)) return true;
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
    };
    auto mediaUrlOk = [&](const std::string& u, bool allowEmpty) -> bool {
        if (u.empty()) return allowEmpty;
        if (u.size() > 2048) return false;
        for (char c : u) {
            if (c == ' ' || c == '\r' || c == '\n' || c == '\t') return false;
            if (static_cast<unsigned char>(c) < 0x20) return false;
        }
        if (u.rfind("/uploads/", 0) == 0) return true;
        if (u.rfind("/api/v1/media/private/", 0) == 0) return true;
        if (u.rfind("https://", 0) != 0) return false;
        const std::string after = u.substr(8);
        const auto slash = after.find('/');
        std::string host = (slash == std::string::npos) ? after : after.substr(0, slash);
        if (host.empty()) return false;
        return hostAllowed(host);
    };

    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) { extern std::shared_ptr<::utils::JwtUtil> g_jwt; uid = g_jwt->verifyAccessToken(auth.substr(7)); }
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string merchant_id_tmp = (*j).get("merchant_id","").asString();
    if (merchant_id_tmp.empty()) merchant_id_tmp = (*j).get("merchantId","").asString();
    if (!merchant_id_tmp.empty() && merchant_id_tmp != uid) { Json::Value e; e["error"]="forbidden: merchant mismatch"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
    std::string title = (*j).get("title","").asString();
    std::string desc = (*j).get("description","").asString();
    if (desc.empty()) desc = (*j).get("caption","").asString();
    if (desc.size() > 2000) desc = desc.substr(0,2000);
    std::string cat = (*j).get("category","").asString();
    std::string lang = (*j).get("language","ar").asString();

    try {
        std::string id = (*j).get("id","").asString();
        if (id.empty()) id = drogon::utils::getUuid();

        if (id.size() > 128) { Json::Value e; e["error"]="invalid id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string merchant_id = (*j).get("merchant_id","").asString();
        if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
        if (merchant_id.empty()) merchant_id = uid;
        std::string merchant_name = (*j).get("merchant_name","").asString();
        if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
        if (merchant_name.empty()) merchant_name = merchant_id;
        if (merchant_name.size() > 200) merchant_name.resize(200);
        std::string video_uri = (*j).get("video_uri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("videoUri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("video_url","").asString();
        if (!mediaUrlOk(video_uri, false)) { Json::Value e; e["error"]="invalid video"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string thumb = (*j).get("thumbnail_uri","").asString();
        if (thumb.empty()) thumb = (*j).get("thumbnailUri","").asString();
        if (!mediaUrlOk(thumb, true)) { Json::Value e; e["error"]="invalid thumbnail"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string product_id = (*j).get("product_id","").asString();
        if (product_id.empty()) product_id = (*j).get("productId","").asString();
        auto db = g_db ? g_db : drogon::app().getDbClient();

        try {
            auto dup = db->execSqlSync("SELECT id FROM reels WHERE id=$1", id);
            if (!dup.empty()) { Json::Value e; e["error"]="reel_exists"; e["id"]=id; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }
        } catch (const drogon::orm::DrogonDbException&) { throw; } catch (...) {  }

        if (!product_id.empty()) {
            auto prow = db->execSqlSync("SELECT 1 FROM products WHERE id=$1", product_id);
            if (prow.empty()) { Json::Value e; e["error"]="product_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
            try {
                db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,description,merchant_id,merchant_name,is_visible) VALUES ($1,$2,$3,$4,$5,$6,$7,true)",
                                id, product_id, video_uri, thumb, desc, merchant_id, merchant_name);
            } catch (...) {
                try {
                    auto recheck = db->execSqlSync("SELECT 1 FROM products WHERE id=$1", product_id);
                    if (recheck.empty()) { Json::Value e; e["error"]="product_not_found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
                } catch (...) {}
                throw;
            }
        } else {
            db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,description,merchant_id,merchant_name,is_visible) VALUES ($1,NULL,$2,$3,$4,$5,$6,true)",
                            id, video_uri, thumb, desc, merchant_id, merchant_name);
        }
        ::utils::LruCache::incrementReelVersion();
        Json::Value out; out["id"]=id; out["message"]="published"; out["status"]="published"; out["is_visible"]=true;
        cb(HttpResponse::newHttpJsonResponse(out));

        std::string ctitle=title, ccat=cat, cdesc=desc, clang=lang, cid=id;
        ::utils::WorkerPools::aiPool().enqueue([ctitle, ccat, cdesc, clang, cid]{
            try {
                if (!g_gemini) return;
                auto mod = g_gemini->moderate(ctitle, ccat, cdesc, clang);
                if (!mod.isSafe && mod.reason != "moderation service unavailable — try later" && mod.reason != "moderation unavailable — manual review required") {
                    try { g_db->execSqlSync("UPDATE reels SET is_visible=false WHERE id=$1", cid); } catch(...){}
                    ::utils::LruCache::incrementReelVersion();
                    return;
                }
                if (!mod.generatedDescription.empty() && mod.generatedDescription != cdesc) {
                    std::string finalDesc = mod.generatedDescription;
                    if (finalDesc.size() > 2000) finalDesc.resize(2000);
                    try { g_db->execSqlSync("UPDATE reels SET description=$1 WHERE id=$2", finalDesc, cid); } catch(...){}
                    ::utils::LruCache::incrementReelVersion();
                }
            } catch (...) { ::utils::LruCache::incrementReelVersion(); }
        });
        return;
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ReelController::moderate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    {
        std::string auth = req->getHeader("Authorization");
        extern std::shared_ptr<::utils::JwtUtil> g_jwt;
        std::string uid;
        if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
        if (uid.empty()) {
            Json::Value e; e["error"] = "unauthorized";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
        }
    }

    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [this, req](auto&& workerCb) {
            this->moderateBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void ReelController::moderateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string title = j?(*j).get("title","").asString():"";
    std::string cat = j?(*j).get("category","").asString():"";
    std::string desc = j?(*j).get("description","").asString():"";
    if (desc.empty() && j) desc = (*j).get("caption","").asString();
    std::string lang = j?(*j).get("language","ar").asString():"ar";
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    Json::Value out; out["is_safe"]=mod.isSafe; out["reason"]=mod.reason; out["generated_description"]=mod.generatedDescription;
    out["violations"]=Json::Value(Json::arrayValue);
    out["confidence_score"]=mod.isSafe ? 0.85 : 0.9;
    cb(HttpResponse::newHttpJsonResponse(out));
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
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {

        std::string cacheKey = "reel:" + id;
        auto serveDetail = [&](const std::string& body, const char* hitVal) {
            auto r = HttpResponse::newHttpResponse();
            r->setBody(body);
            r->addHeader("Content-Type", "application/json");
            r->addHeader("X-Cache", hitVal);
            cb(r);
        };
        if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
            if (*c == "__404__") {
                Json::Value e; e["error"]="not_found";
                auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
            }
            serveDetail(*c, "HIT");
            return;
        }
        std::string redisBody;
        if (::utils::RedisCache::instance().get(cacheKey, redisBody)) {
            ::utils::LruCache::instance().put(cacheKey, redisBody, 10);
            serveDetail(redisBody, "HIT-REDIS");
            return;
        }
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto res = db->execSqlSync(
            "SELECT id,product_id,video_uri,thumbnail_uri,description,views_count,likes_count,comments_count,merchant_id,merchant_name,merchant_avatar,date_added,created_at "
            "FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true", id);
        if (res.empty()) {
            ::utils::LruCache::instance().put(cacheKey, "__404__", 5);
            Json::Value e; e["error"]="not_found";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        auto r0 = res[0];
        Json::Value j;
        j["id"]=r0["id"].as<std::string>();
        if (!r0["description"].isNull()) j["description"]=r0["description"].as<std::string>();
        if (!r0["video_uri"].isNull()) j["video_uri"]=r0["video_uri"].as<std::string>();
        if (!r0["thumbnail_uri"].isNull()) j["thumbnail_uri"]=r0["thumbnail_uri"].as<std::string>();

        try { if (!r0["product_id"].isNull()) j["product_id"]=r0["product_id"].as<std::string>(); else j["product_id"]=""; } catch (...) { j["product_id"]=""; }
        j["audio_uri"]="";
        j["is_visible"]=true;
        try { if (!r0["created_at"].isNull()) j["created_at"]=r0["created_at"].as<std::string>(); else j["created_at"]=""; } catch (...) { j["created_at"]=""; }
        if (!r0["merchant_id"].isNull()) j["merchant_id"]=r0["merchant_id"].as<std::string>();
        if (!r0["merchant_name"].isNull()) j["merchant_name"]=r0["merchant_name"].as<std::string>();
        if (!r0["merchant_avatar"].isNull()) j["merchant_avatar"]=r0["merchant_avatar"].as<std::string>();
        j["views_count"]=r0["views_count"].isNull()?0:r0["views_count"].as<int>();
        j["likes_count"]=r0["likes_count"].isNull()?0:r0["likes_count"].as<int>();
        try { j["comments_count"]=r0["comments_count"].isNull()?0:r0["comments_count"].as<int>(); } catch (...) { j["comments_count"]=0; }
        if (!r0["date_added"].isNull()) j["date_added"]=Json::Int64(r0["date_added"].as<long long>());
        thread_local Json::StreamWriterBuilder wbOnce;
        wbOnce["indentation"] = "";
        const std::string body = Json::writeString(wbOnce, j);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        resp->setContentTypeCode(drogon::CT_APPLICATION_JSON);
        resp->addHeader("X-Cache", "MISS");
        ::utils::LruCache::instance().put(cacheKey, body, 10);
        ::utils::RedisCache::instance().set(cacheKey, body, 10);
        cb(resp);
    } catch (...) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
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
    extern std::shared_ptr<::utils::JwtUtil> g_jwt;
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"]="invalid_id";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto chk = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) {
            Json::Value e; e["error"]="not_found";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["merchant_id"].as<std::string>() != uid) {
            Json::Value e; e["error"]="forbidden";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        db->execSqlSync("UPDATE reels SET is_deleted=true WHERE id=$1", id);

        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        ::utils::LruCache::incrementReelVersion();
        Json::Value out; out["message"]="deleted";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (...) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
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
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (id.empty() || id.size() > 128) {
        Json::Value e; e["error"] = "invalid_id";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {

        const std::string debounceKey = "view:" + uid + ":" + id;
        if (::utils::LruCache::viewInstance().get(debounceKey)) {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            auto cur = db->execSqlSync("SELECT views_count FROM reels WHERE id=$1 AND is_deleted=false", id);
            Json::Value out;
            out["views_count"] = cur.empty() ? 0 : cur[0]["views_count"].as<int>();
            out["deduped"] = true;
            cb(HttpResponse::newHttpJsonResponse(out));
            return;
        }
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto res = db->execSqlSync(
            "UPDATE reels SET views_count=views_count+1 WHERE id=$1 AND is_deleted=false RETURNING views_count", id);
        if (res.empty()) {
            Json::Value e; e["error"] = "not_found";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        ::utils::LruCache::viewInstance().put(debounceKey, "1", 86400);
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        Json::Value out;
        out["views_count"] = res[0]["views_count"].as<int>();
        out["deduped"] = false;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (...) {
        Json::Value err; err["error"] = "internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
