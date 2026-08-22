#include "ReelController.h"
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include "../services/GeminiService.h"

extern std::shared_ptr<services::GeminiService> g_gemini;
extern std::shared_ptr<apputils::JwtUtil> g_jwt;

static std::string extractUserIdReel(const drogon::HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    std::string token = req->getParameter("token");
    if (!token.empty()) return g_jwt->verifyAccessToken(token);
    return "";
}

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
    try {
        auto db = g_db;
        // NOTE: limit/offset inlined as sanitized ints — libpq int params
        // caused "insufficient data left in message" errors.
        std::string q = "SELECT * FROM reels WHERE is_deleted=false AND is_visible=true ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(off);
        auto res = db->execSqlSync(q);
        Json::Value arr(Json::arrayValue);
        for (auto &r: res) {
            Json::Value j;
            try {
                j["id"]=r["id"].as<std::string>();
                j["description"]=r["description"].as<std::string>();
                j["merchant_id"]=r["merchant_id"].as<std::string>();
                try { j["video_uri"]=r["video_uri"].as<std::string>(); } catch (...) {}
                try { j["thumbnail_uri"]=r["thumbnail_uri"].as<std::string>(); } catch (...) {}
                try { j["audio_uri"]=r["audio_uri"].as<std::string>(); } catch (...) {}
                try { j["product_id"]=r["product_id"].as<std::string>(); } catch (...) {}
                try { j["merchant_name"]=r["merchant_name"].as<std::string>(); } catch (...) {}
                try { j["merchant_avatar"]=r["merchant_avatar"].as<std::string>(); } catch (...) {}
                try { j["views_count"]=r["views_count"].as<int>(); } catch (...) {}
                try { j["likes_count"]=r["likes_count"].as<int>(); } catch (...) {}
            } catch (...) { continue; }
            arr.append(j);
        }
        Json::Value out;
        out["reels"] = arr;
        out["page"] = page;
        out["count"] = (int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto resp=HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}

void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Require auth for reel creation
    std::string userId = extractUserIdReel(req);
    if (userId.empty()) {
        Json::Value err; err["error"]="Unauthorized — Bearer token required";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }

    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string title = (*j).get("title","").asString();
    std::string desc = (*j).get("description","").asString();
    std::string cat = (*j).get("category","").asString();
    std::string lang = (*j).get("language","ar").asString();
    std::string video_uri = (*j).get("video_uri","").asString();

    if (video_uri.empty()) {
        Json::Value e; e["error"]="video_uri required"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    // Gemini moderation before insert — if not safe, reject
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    if (!mod.isSafe) {
        Json::Value out; out["error"]="rejected"; out["reason"]=mod.reason;
        auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        std::string id = (*j).get("id", drogon::utils::getUuid()).asString();
        if (id.empty()) id = drogon::utils::getUuid();
        std::string merchant_id = (*j).get("merchant_id","").asString();
        if (merchant_id.empty()) merchant_id = userId;
        std::string product_id = (*j).get("product_id","").asString();
        std::string thumbnail_uri = (*j).get("thumbnail_uri","").asString();
        std::string audio_uri = (*j).get("audio_uri","").asString();
        std::string merchant_name = (*j).get("merchant_name","").asString();
        if (merchant_name.empty()) {
            try {
                auto db0 = g_db;
                auto mres = db0->execSqlSync("SELECT name FROM merchants WHERE id=$1", merchant_id);
                if (!mres.empty()) merchant_name = mres[0]["name"].as<std::string>();
                else merchant_name = merchant_id;
            } catch (...) { merchant_name = merchant_id; }
        }
        std::string merchant_avatar = (*j).get("merchant_avatar","").asString();
        std::string finalDesc = mod.generatedDescription.empty() ? desc : mod.generatedDescription;
        auto db = g_db;
        // product_id='' violates FK (reels_product_id_fkey) — insert NULL instead when unlinked
        if (product_id.empty()) {
            db->execSqlSync("INSERT INTO reels (id,video_uri,thumbnail_uri,audio_uri,description,merchant_id,merchant_name,merchant_avatar,is_visible) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,true)",
                            id, video_uri, thumbnail_uri, audio_uri, finalDesc, merchant_id, merchant_name, merchant_avatar);
        } else {
            db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,audio_uri,description,merchant_id,merchant_name,merchant_avatar,is_visible) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,true)",
                            id, product_id, video_uri, thumbnail_uri, audio_uri, finalDesc, merchant_id, merchant_name, merchant_avatar);
        }
        Json::Value out; out["id"]=id; out["message"]="created"; out["moderation"]=mod.reason;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ReelController::moderate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string title = j?(*j).get("title","").asString():"";
    std::string cat = j?(*j).get("category","").asString():"";
    std::string desc = j?(*j).get("description","").asString():"";
    std::string lang = j?(*j).get("language","ar").asString():"ar";
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    Json::Value out; out["is_safe"]=mod.isSafe; out["reason"]=mod.reason; out["generated_description"]=mod.generatedDescription;
    cb(HttpResponse::newHttpJsonResponse(out));
}
