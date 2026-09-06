#include "ModerationController.h"
#include <drogon/drogon.h>
#include "../services/GeminiService.h"
#include "../services/GroqService.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include <json/json.h>
using namespace drogon;

// P1 FIX: g_gemini/g_groq/g_jwt declared in utils/Globals.h — no per-file re-extern.

namespace {
// AI endpoints talk to paid external providers. Requiring a valid session
// prevents anonymous abuse that would otherwise burn API budget + CPU/RAM.
bool requireAuth(const HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0 || !g_jwt) return false;
    return !g_jwt->verifyAccessToken(auth.substr(7)).empty();
}
}

void ModerationController::check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ checkBlocking(req, std::move(workerCb)); },
        std::move(cb));
}
void ModerationController::checkBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Accept both query params (legacy) and JSON body (compat endpoint forwards here).
    // JSON body takes precedence so POSTed content is actually moderated.
    std::string title = req->getParameter("title");
    std::string cat = req->getParameter("category");
    std::string desc = req->getParameter("description");
    std::string lang = req->getParameter("language");
    if (auto j = req->getJsonObject()) {
        const std::string jt = (*j).get("title", "").asString();
        const std::string jc = (*j).get("category", "").asString();
        const std::string jd = (*j).get("description", (*j).get("caption", "")).asString();
        const std::string jl = (*j).get("language", "").asString();
        if (!jt.empty()) title = jt;
        if (!jc.empty()) cat = jc;
        if (!jd.empty()) desc = jd;
        if (!jl.empty()) lang = jl;
        // Compat endpoint posts {title,category,description,video_url}: also accept video_url as context.
        if (desc.empty()) desc = (*j).get("video_url", "").asString();
    }
    if (lang.empty()) lang="ar";
    // Bound inputs before paid-provider call (DoS/cost guard).
    if (title.size() > 500) title.resize(500);
    if (cat.size() > 200) cat.resize(200);
    if (desc.size() > 4000) desc.resize(4000);
    auto r = g_gemini->moderate(title, cat, desc, lang);
    Json::Value out;
    out["is_safe"]=r.isSafe; out["reason"]=r.reason; out["generated_description"]=r.generatedDescription;
    // Full contract: Android ContentModerationResponseDto requires these fields.
    out["violations"]=Json::Value(Json::arrayValue);
    out["confidence_score"]=r.isSafe ? 0.85 : 0.9;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void ModerationController::salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ salesCoachBlocking(req, std::move(workerCb)); },
        std::move(cb));
}
void ModerationController::salesCoachBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string merchant = j?(*j)["merchant_name"].asString():"";
    int products = j?(*j)["products_count"].asInt():0;
    int reels = j?(*j)["reels_count"].asInt():0;
    std::string msg = j?(*j)["message"].asString():"";
    if (merchant.size() > 200) merchant.resize(200);
    if (msg.size() > 4000) msg.resize(4000);
    // Bound history BEFORE serializing (DoS guard): max 20 turns, 1000 chars each.
    std::string histStr = "[]";
    if (j && (*j).isMember("history") && (*j)["history"].isArray()) {
        Json::Value capped(Json::arrayValue);
        const auto& h = (*j)["history"];
        const size_t start = h.size() > 20 ? h.size() - 20 : 0;
        for (size_t i = start; i < h.size(); ++i) {
            Json::Value turn = h[(Json::ArrayIndex)i];
            std::string s = Json::writeString(Json::StreamWriterBuilder(), turn);
            if (s.size() > 1000) s.resize(1000);
            Json::Value v; v["t"] = s;
            capped.append(v);
        }
        Json::StreamWriterBuilder wb; wb["indentation"]="";
        histStr = Json::writeString(wb, capped);
    }
    std::string reply = g_gemini->chatSalesCoach(merchant, products, reels, msg, histStr);
    Json::Value out; out["reply"]=reply;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void ModerationController::groqChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ groqChatBlocking(req, std::move(workerCb)); },
        std::move(cb));
}
void ModerationController::groqChatBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string msg = j?(*j)["message"].asString():"";
    std::string storeCtx = j?(*j)["store_context"].asString():"";
    std::string history = j?(*j)["history"].asString():"[]";
    std::string reply = g_groq->chat(msg, history, storeCtx);
    Json::Value out; out["reply"]=reply;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void ModerationController::moderateContentCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    check(req, std::move(cb));
}

void ModerationController::analyzeImagesCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(), [req](auto&& done) {
        // P0 FIX: fail-closed — without deep vision we cannot prove safety.
        auto j=req->getJsonObject(); Json::Value out; out["is_safe"]=false; out["reason"]="image vision unavailable; manual review required"; out["violations"]=Json::Value(Json::arrayValue); out["generated_description"]=j?(*j).get("description","").asString():""; out["confidence_score"]=0.5; done(HttpResponse::newHttpJsonResponse(out));
    }, std::move(cb));
}
