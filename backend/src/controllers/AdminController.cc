#include "AdminController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include "../utils/JwtUtil.h"
using namespace drogon;
// P1 FIX: g_jwt declared in utils/Globals.h — no per-file re-extern.

std::string AdminController::checkAdmin(const HttpRequestPtr& req){
    if (!g_jwt) return "";
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ",0)!=0) return "";
    std::string uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) return "";
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto r = db->execSqlSync("SELECT is_admin, is_banned FROM merchants WHERE id=$1", uid);
        if (r.empty()) return "";
        try {
            if (r[0]["is_banned"].as<bool>()) return "";
        } catch (...) {
            try { if (r[0]["is_banned"].as<std::string>()=="t") return ""; } catch (...) {}
        }
        bool isAdmin = false;
        try { isAdmin = r[0]["is_admin"].as<bool>(); } catch (...) {
            try { isAdmin = r[0]["is_admin"].as<std::string>()=="t" || r[0]["is_admin"].as<std::string>()=="1"; } catch (...) { isAdmin=false; }
        }
        if (isAdmin) return uid;
        return "";
    } catch (...) { return ""; }
}

void AdminController::stats(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->statsBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void AdminController::statsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    std::string period = req->getParameter("period");
    // P1: normalize before building the cache key — raw values ("Week", "7d",
    // "week ") each minted a distinct entry that all rendered the same week view.
    if (period != "day" && period != "week" && period != "month" && period != "year") period = "week";
    std::string cacheKey = "admin:stats:"+period;
    if (auto c=::utils::LruCache::instance().get(cacheKey)) { auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        std::string interval = "7 days";
        if (period=="day") interval="1 day";
        else if (period=="month") interval="30 days";
        else if (period=="year") interval="365 days";
        // single CTE query — 5 roundtrips reduced to 1
        Json::Value out;
        std::string q =
            "WITH p AS (SELECT COUNT(*) as c FROM products WHERE is_deleted=false AND created_at > NOW() - INTERVAL '" + interval + "'), "
            "r AS (SELECT COUNT(*) as c FROM reels WHERE is_deleted=false AND created_at > NOW() - INTERVAL '" + interval + "'), "
            "u AS (SELECT COUNT(*) as c FROM merchants WHERE is_banned=false), "
            "m AS (SELECT COUNT(*) as c FROM messages WHERE created_at > NOW() - INTERVAL '" + interval + "'), "
            "rev AS (SELECT COALESCE(SUM(amount),0) as s, COUNT(*) as n FROM payments WHERE status='completed') "
            "SELECT p.c as pc, r.c as rc, u.c as uc, m.c as mc, rev.s as rs, rev.n as rn FROM p, r, u, m, rev";
        auto row = db->execSqlSync(q);
        out["period"]=period;
        out["products"]= row.empty()?0:row[0]["pc"].as<int>();
        out["reels"]= row.empty()?0:row[0]["rc"].as<int>();
        out["users"]= row.empty()?0:row[0]["uc"].as<int>();
        out["messages"]= row.empty()?0:row[0]["mc"].as<int>();
        try{ out["revenue"]=row[0]["rs"].as<double>(); out["completed_payments"]=row[0]["rn"].as<int>(); }catch(...){ out["revenue"]=0; out["completed_payments"]=0; }
        auto resp = HttpResponse::newHttpJsonResponse(out);
        resp->addHeader("X-Cache","MISS");
        std::string body = Json::writeString(Json::StreamWriterBuilder(), out);
        ::utils::LruCache::instance().put(cacheKey, body, 60);
        cb(resp);
    } catch(const std::exception& e){
        Json::Value err; err["error"]="internal"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void AdminController::users(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->usersBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void AdminController::usersBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // Root-cause fix: garbage ?page=abc threw std::stoi → 500; huge pages
        // overflowed (page-1)*limit as int and scanned deep offsets.
        int page = 1;
        if (!req->getParameter("page").empty()) {
            try { page = std::stoi(req->getParameter("page")); }
            catch (...) { Json::Value e; e["error"]="invalid_page"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        }
        if (page < 1) page = 1;
        if (page > 10000) page = 10000;
        int limit = 50; long long offset=(static_cast<long long>(page)-1)*limit;
        auto res = db->execSqlSync("SELECT id,name,email,products_count,reels_count,is_verified,has_subscription,is_banned,is_admin FROM merchants ORDER BY created_at DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset));
        Json::Value arr(Json::arrayValue);
        // P1 FIX: الأدمن يرى is_banned/is_admin (إضافية فقط — لا حذف لحقول العقد).
        for(auto &r: res){ Json::Value u; u["id"]=r["id"].as<std::string>(); u["name"]=r["name"].as<std::string>(); try{u["email"]=r["email"].as<std::string>();}catch(...){} u["products_count"]=r["products_count"].as<int>(); u["reels_count"]=r["reels_count"].as<int>(); try{u["is_banned"]=r["is_banned"].as<bool>();}catch(...){ try{u["is_banned"]=r["is_banned"].as<std::string>()=="t";}catch(...){ u["is_banned"]=false; } } try{u["is_admin"]=r["is_admin"].as<bool>();}catch(...){ try{u["is_admin"]=r["is_admin"].as<std::string>()=="t"||r["is_admin"].as<std::string>()=="1";}catch(...){ u["is_admin"]=false; } } arr.append(u); }
        Json::Value out; out["users"]=arr; out["page"]=page;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch(const std::exception& e){ Json::Value err; err["error"]="internal"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r); }
}
void AdminController::revenue(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->revenueBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void AdminController::revenueBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    // Dedicated revenue endpoint (was an alias of stats): collected vs pending
    // breakdown from the authoritative payments ledger.
    std::string uid = checkAdmin(req);
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        Json::Value out;
        auto done = db->execSqlSync("SELECT COALESCE(SUM(amount),0) as s, COUNT(*) as n FROM payments WHERE status='completed'");
        auto pend = db->execSqlSync("SELECT COUNT(*) as n FROM subscriptions WHERE status='pending'");
        auto act = db->execSqlSync("SELECT COUNT(*) as n, COALESCE(plan_id,'') as p FROM subscriptions WHERE status='active' GROUP BY plan_id");
        try{ out["revenue"]=done[0]["s"].as<double>(); out["completed_payments"]=done[0]["n"].as<int>(); }catch(...){ out["revenue"]=0; out["completed_payments"]=0; }
        try{ out["pending_subscriptions"]=pend[0]["n"].as<int>(); }catch(...){ out["pending_subscriptions"]=0; }
        Json::Value plans(Json::arrayValue);
        for (auto &r : act) { Json::Value e; try{ e["plan_id"]=r["p"].as<std::string>(); }catch(...){ e["plan_id"]=""; } try{ e["active"]=r["n"].as<int>(); }catch(...){ e["active"]=0; } plans.append(e); }
        out["active_by_plan"]=plans;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch(...){ Json::Value err; err["error"]="internal"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r); }
}