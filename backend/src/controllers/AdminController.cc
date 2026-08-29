#include "AdminController.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include "../utils/JwtUtil.h"
extern std::shared_ptr<::utils::JwtUtil> g_jwt;

std::string AdminController::checkAdmin(const HttpRequestPtr& req){
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ",0)!=0) return "";
    std::string uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) return "";
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto r = db->execSqlSync("SELECT is_admin, is_verified, email FROM merchants WHERE id=$1", uid);
        if (r.empty()) return "";
        // Prefer is_admin=true; fallback to allowlist if column missing
        bool isAdmin = false;
        try { isAdmin = r[0]["is_admin"].as<bool>(); } catch (...) {
            try { isAdmin = r[0]["is_admin"].as<std::string>()=="t"; } catch (...) { isAdmin=false; }
        }
        if (isAdmin) return uid;
        // Fallback: strict allowlist required if not admin
        if (const char* allow = std::getenv("ADMIN_EMAILS")) {
            std::string email; try { email = r[0]["email"].as<std::string>(); } catch (...) {}
            std::string allowStr(allow);
            if (!allowStr.empty() && allowStr.find(email)!=std::string::npos) {
                // also require verified
                bool isVerified=false;
                try { isVerified = r[0]["is_verified"].as<bool>(); } catch (...) {
                    try { isVerified = r[0]["is_verified"].as<std::string>()=="t"; } catch (...) {}
                }
                if (isVerified) return uid;
            }
            return "";
        }
        return ""; // deny by default if no allowlist and not admin
    } catch (...) { return ""; }
}

void AdminController::stats(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    std::string period = req->getParameter("period");
    if (period.empty()) period="week";
    std::string cacheKey = "admin:stats:"+period;
    if (auto c=::utils::LruCache::instance().get(cacheKey)) { auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        std::string interval = "7 days";
        if (period=="day") interval="1 day";
        else if (period=="month") interval="30 days";
        else if (period=="year") interval="365 days";
        // single query using UNION to reduce roundtrips (lightest)
        Json::Value out;
        // Parameterized interval — يخلي prepared statement cache يخدم و يخفف CPU
        auto pc = db->execSqlSync("SELECT COUNT(*) as c FROM products WHERE is_deleted=false AND created_at > NOW() - $1::interval", interval);
        auto rc = db->execSqlSync("SELECT COUNT(*) as c FROM reels WHERE is_deleted=false AND created_at > NOW() - $1::interval", interval);
        auto uc = db->execSqlSync("SELECT COUNT(*) as c FROM merchants WHERE is_banned=false");
        auto mc = db->execSqlSync("SELECT COUNT(*) as c FROM messages WHERE created_at > NOW() - $1::interval", interval);
        out["period"]=period;
        out["products"]= pc.empty()?0:pc[0]["c"].as<int>();
        out["reels"]= rc.empty()?0:rc[0]["c"].as<int>();
        out["users"]= uc.empty()?0:uc[0]["c"].as<int>();
        out["messages"]= mc.empty()?0:mc[0]["c"].as<int>();
        auto rev = db->execSqlSync("SELECT COALESCE(SUM(price*quantity),0) as s FROM products WHERE is_deleted=false");
        try{ out["revenue"]=rev[0]["s"].as<double>(); }catch(...){ out["revenue"]=0; }
        auto resp = HttpResponse::newHttpJsonResponse(out);
        resp->addHeader("X-Cache","MISS");
        std::string body = Json::writeString(Json::StreamWriterBuilder(), out);
        ::utils::LruCache::instance().put(cacheKey, body, 60);
        cb(resp);
    } catch(const std::exception& e){
        Json::Value err; err["error"]="internal"; auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void AdminController::users(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        int page = req->getParameter("page").empty()?1:std::stoi(req->getParameter("page"));
        int limit = 50; int offset=(page-1)*limit;
        auto res = db->execSqlSync("SELECT id,name,email,products_count,reels_count,is_verified,has_subscription FROM merchants ORDER BY created_at DESC LIMIT $1 OFFSET $2", limit, offset);
        Json::Value arr(Json::arrayValue);
        for(auto &r: res){ Json::Value u; u["id"]=r["id"].as<std::string>(); u["name"]=r["name"].as<std::string>(); try{u["email"]=r["email"].as<std::string>();}catch(...){} u["products_count"]=r["products_count"].as<int>(); u["reels_count"]=r["reels_count"].as<int>(); arr.append(u); }
        Json::Value out; out["users"]=arr; out["page"]=page;
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch(const std::exception& e){ Json::Value err; err["error"]=e.what(); auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r); }
}
void AdminController::revenue(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    stats(req, std::move(cb));
}