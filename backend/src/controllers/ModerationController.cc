#include "ModerationController.h"
#include "../services/GeminiService.h"
#include "../services/GroqService.h"
#include <json/json.h>

extern std::shared_ptr<services::GeminiService> g_gemini;
extern std::shared_ptr<services::GroqService> g_groq;

void ModerationController::check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string title = req->getParameter("title");
    std::string cat = req->getParameter("category");
    std::string desc = req->getParameter("description");
    std::string lang = req->getParameter("language");
    if (lang.empty()) lang="ar";
    auto r = g_gemini->moderate(title, cat, desc, lang);
    Json::Value out;
    out["is_safe"]=r.isSafe; out["reason"]=r.reason; out["generated_description"]=r.generatedDescription;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void ModerationController::salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string merchant = j?(*j)["merchant_name"].asString():"";
    int products = j?(*j)["products_count"].asInt():0;
    int reels = j?(*j)["reels_count"].asInt():0;
    std::string msg = j?(*j)["message"].asString():"";
    Json::Value hist = j?(*j)["history"]:Json::Value(Json::arrayValue);
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string histStr = Json::writeString(wb, hist);
    std::string reply = g_gemini->chatSalesCoach(merchant, products, reels, msg, histStr);
    Json::Value out; out["reply"]=reply;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void ModerationController::groqChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    std::string msg = j?(*j)["message"].asString():"";
    std::string storeCtx = j?(*j)["store_context"].asString():"";
    std::string history = j?(*j)["history"].asString():"[]";
    std::string reply = g_groq->chat(msg, history, storeCtx);
    Json::Value out; out["reply"]=reply;
    cb(HttpResponse::newHttpJsonResponse(out));
}
