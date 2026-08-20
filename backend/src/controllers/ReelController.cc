#include "ReelController.h"
#include <json/json.h>
#include "../services/GeminiService.h"

extern std::shared_ptr<services::GeminiService> g_gemini;

void ReelController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = req->getParameter("page").empty()?1:std::stoi(req->getParameter("page"));
    int limit = req->getParameter("limit").empty()?50:std::stoi(req->getParameter("limit"));
    int off=(page-1)*limit;
    try {
        auto db = drogon::app().getDbClient();
        auto res = db->execSqlSync("SELECT * FROM reels WHERE is_deleted=false AND is_visible=true ORDER BY date_added DESC LIMIT $1 OFFSET $2", limit, off);
        Json::Value arr(Json::arrayValue);
        for (auto &r: res) {
            Json::Value j; j["id"]=r["id"].as<std::string>(); j["description"]=r["description"].as<std::string>();
            j["merchant_id"]=r["merchant_id"].as<std::string>();
            arr.append(j);
        }
        cb(HttpResponse::newHttpJsonResponse(arr));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto resp=HttpResponse::newHttpJsonResponse(err); resp->setStatusCode(k500InternalServerError); cb(resp);
    }
}

void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string title = (*j).get("title","").asString();
    std::string desc = (*j).get("description","").asString();
    std::string cat = (*j).get("category","").asString();
    std::string lang = (*j).get("language","ar").asString();
    // Gemini moderation before insert — if not safe, reject
    auto mod = g_gemini->moderate(title, cat, desc, lang);
    if (!mod.isSafe) {
        Json::Value out; out["error"]="rejected"; out["reason"]=mod.reason;
        auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        std::string id = (*j).get("id", std::to_string(rand())).asString();
        std::string merchant_id = (*j).get("merchant_id","").asString();
        std::string merchant_name = (*j).get("merchant_name","").asString();
        std::string video_uri = (*j).get("video_uri","").asString();
        auto db = drogon::app().getDbClient();
        db->execSqlSync("INSERT INTO reels (id,product_id,video_uri,description,merchant_id,merchant_name) VALUES ($1,'',$2,$3,$4,$5)",
                        id, video_uri, mod.generatedDescription.empty()?desc:mod.generatedDescription, merchant_id, merchant_name);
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
