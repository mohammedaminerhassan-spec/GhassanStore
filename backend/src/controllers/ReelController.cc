#include "ReelController.h"
#include <json/json.h>
#include "../services/GeminiService.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"

extern std::shared_ptr<services::GeminiService> g_gemini;
extern std::shared_ptr<drogon::orm::DbClient> g_db;

void ReelController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    if (page < 1) page = 1;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    int off=(page-1)*limit;
    std::string merchantId = req->getParameter("merchant_id");
    if (merchantId.empty()) merchantId = req->getParameter("merchantId");
    if (merchantId.empty()) merchantId = req->getParameter("user_id");
    std::string cacheKey = "reels:"+merchantId+":"+std::to_string(page)+":"+std::to_string(limit);
    if (auto c=::utils::LruCache::instance().get(cacheKey)) { auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; }
    std::string rv; if(::utils::RedisCache::instance().get(cacheKey,rv)){ auto r=HttpResponse::newHttpResponse(); r->setBody(rv); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT-REDIS"); ::utils::LruCache::instance().put(cacheKey,rv,10); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto buildReels = [&](const drogon::orm::Result &res){
            Json::Value arr(Json::arrayValue);
            for (auto &r: res) {
                if (r["id"].isNull()) continue;
                Json::Value j;
                j["id"]=r["id"].as<std::string>();
                j["description"]= r["description"].isNull() ? "" : r["description"].as<std::string>();
                if (!r["video_uri"].isNull()) j["video_uri"]=r["video_uri"].as<std::string>();
                if (!r["thumbnail_uri"].isNull()) j["thumbnail_uri"]=r["thumbnail_uri"].as<std::string>();
                if (!r["merchant_id"].isNull()) j["merchant_id"]=r["merchant_id"].as<std::string>();
                if (!r["merchant_name"].isNull()) j["merchant_name"]=r["merchant_name"].as<std::string>();
                if (!r["merchant_avatar"].isNull()) j["merchant_avatar"]=r["merchant_avatar"].as<std::string>();
                j["views_count"]= r["views_count"].isNull() ? 0 : r["views_count"].as<int>();
                j["likes_count"]= r["likes_count"].isNull() ? 0 : r["likes_count"].as<int>();
                if (!r["date_added"].isNull()) j["date_added"]=Json::Value::Int64(r["date_added"].as<long long>());
                arr.append(std::move(j));
            }
            return arr;
        };
        Json::Value arr(Json::arrayValue);
        if (!merchantId.empty()) {
            auto res = db->execSqlSync("SELECT id,product_id,video_uri,thumbnail_uri,description,views_count,likes_count,merchant_id,merchant_name,merchant_avatar,date_added,created_at FROM reels WHERE is_deleted=false AND is_visible=true AND merchant_id=$1 ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(off), merchantId);
            arr = buildReels(res);
        } else {
            auto res = db->execSqlSync("SELECT id,product_id,video_uri,thumbnail_uri,description,views_count,likes_count,merchant_id,merchant_name,merchant_avatar,date_added,created_at FROM reels WHERE is_deleted=false AND is_visible=true ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(off));
            arr = buildReels(res);
        }

        auto resp = HttpResponse::newHttpJsonResponse(arr);
        resp->addHeader("Cache-Control", "public, max-age=10");
        resp->addHeader("X-Total-Count", std::to_string(arr.size()));
        resp->addHeader("X-Cache","MISS");
        std::string body = Json::writeString(Json::StreamWriterBuilder(), arr);
        ::utils::LruCache::instance().put(cacheKey, body, 10);
        ::utils::RedisCache::instance().set(cacheKey, body, 10);
        cb(resp);
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto resp=HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}

void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P0 Fix: require JWT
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
    // Gemini moderation — fail-closed if enabled and API down, else allow
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    if (!mod.isSafe) {
        Json::Value out; out["error"]="rejected"; out["reason"]=mod.reason;
        auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        std::string id = (*j).get("id","").asString();
        if (id.empty()) id = drogon::utils::getUuid();
        std::string merchant_id = (*j).get("merchant_id","").asString();
        if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
        if (merchant_id.empty()) merchant_id = uid;
        std::string merchant_name = (*j).get("merchant_name","").asString();
        if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
        if (merchant_name.empty()) merchant_name = merchant_id;
        std::string video_uri = (*j).get("video_uri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("videoUri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("video_url","").asString();
        std::string thumb = (*j).get("thumbnail_uri","").asString();
        if (thumb.empty()) thumb = (*j).get("thumbnailUri","").asString();
        std::string product_id = (*j).get("product_id","").asString();
        if (product_id.empty()) product_id = (*j).get("productId","").asString();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        std::string finalDesc = mod.generatedDescription.empty()?desc:mod.generatedDescription;
        // إدخال مع product_id إن وجد
        if (!product_id.empty()) {
            db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,description,merchant_id,merchant_name) VALUES ($1,$2,$3,$4,$5,$6,$7)",
                            id, product_id, video_uri, thumb, finalDesc, merchant_id, merchant_name);
        } else {
            db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,description,merchant_id,merchant_name) VALUES ($1,'',$2,$3,$4,$5,$6)",
                            id, video_uri, thumb, finalDesc, merchant_id, merchant_name);
        }
        Json::Value out; out["id"]=id; out["message"]="created"; out["moderation"]=mod.reason;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ReelController::moderate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string title = j?(*j).get("title","").asString():"";
    std::string cat = j?(*j).get("category","").asString():"";
    std::string desc = j?(*j).get("description","").asString():"";
    if (desc.empty() && j) desc = (*j).get("caption","").asString();
    std::string lang = j?(*j).get("language","ar").asString():"ar";
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    Json::Value out; out["is_safe"]=mod.isSafe; out["reason"]=mod.reason; out["generated_description"]=mod.generatedDescription;
    cb(HttpResponse::newHttpJsonResponse(out));
}