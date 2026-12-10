#include "AdminController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include "../utils/ApiUtil.h"
#include "../utils/AuthGuard.h"
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <algorithm>
#include <charconv>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
// Strict whole-string integer query param (std::stoi accepts "2abc" -> 2).
bool parseIntParam(const HttpRequestPtr& req, const char* name, int fallback, int& out) {
    const std::string s = req->getParameter(name);
    if (s.empty()) { out = fallback; return true; }
    long long v = 0;
    const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
    if (res.ec != std::errc() || res.ptr != s.data() + s.size()) return false;
    out = static_cast<int>(std::clamp(v, -2147483648LL, 2147483647LL));
    return true;
}
}  // namespace
std::string AdminController::checkAdmin(const HttpRequestPtr& req){
    if (!g_jwt) return "";
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ",0)!=0) return "";
    std::string uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) return "";
    // 60s verdict cache: checkAdmin otherwise costs a DB round-trip on every
    // admin request. Only definitive verdicts are cached (indeterminate
    // parse/DB failures stay uncached and fail closed below). Promotion or
    // ban changes take effect within the TTL; there is currently no
    // in-process ban writer (deleteAccount invalidates via AuthGuard).
    // RUNBOOK: there is no ban/demote endpoint in this backend. Banning or
    // demoting via raw SQL (UPDATE merchants SET is_banned/is_admin ...) does
    // NOT clear this in-process "admin:<uid>" verdict or the "gs_ban:<uid>"
    // ban cache (both tiers) written here/by AuthGuard: the change takes
    // effect within 60s, or immediately on process restart. For an urgent
    // revocation, restart the backend (or accept the <=60s window explicitly).
    if (auto c = ::utils::LruCache::instance().getShared("admin:" + uid)) {
        return *c == "1" ? uid : "";
    }
    try {
        auto db = ::utils::resolveDb();
        if (!db) return "";
        auto r = db->execSqlSync("SELECT is_admin, is_banned FROM merchants WHERE id=$1", uid);
        if (r.empty()) return "";
        // Authorization booleans must be parsed strictly (string-first, see
        // AuthGuard.h). A null or malformed ban state is not evidence that an
        // account is safe to administer.
        auto parsePgBool = [](const drogon::orm::Field& field) -> int {
            bool known = false;
            const bool v = ::utils::parsePgBool(field, known);
            return known ? (v ? 1 : 0) : -1;
        };
        const int banned = parsePgBool(r[0]["is_banned"]);
        if (banned != 0) {
            if (banned == 1) ::utils::LruCache::instance().put("admin:" + uid, "0", 60);
            return "";
        }
        const int isAdmin = parsePgBool(r[0]["is_admin"]);
        if (isAdmin == 1) {
            ::utils::LruCache::instance().put("admin:" + uid, "1", 60);
            return uid;
        }
        if (isAdmin == 0) ::utils::LruCache::instance().put("admin:" + uid, "0", 60);
        return "";
    } catch (...) { return ""; }
}
void AdminController::stats(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req](auto&& workerCb) {
            this->statsBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void AdminController::statsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    std::string period = req->getParameter("period");
    if (period != "day" && period != "week" && period != "month" && period != "year") period = "week";
    std::string cacheKey = "admin:stats:"+period;
    if (auto c=::utils::LruCache::instance().getShared(cacheKey)) { auto r=HttpResponse::newHttpResponse(); r->setBody(*c); ::utils::markJson(r); r->addHeader("X-Cache","HIT"); r->addHeader("Cache-Control","no-store"); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        std::string interval = "7 days";
        if (period=="day") interval="1 day";
        else if (period=="month") interval="30 days";
        else if (period=="year") interval="365 days";
        const std::string q =
            "WITH p AS (SELECT COUNT(*) as c FROM products WHERE is_deleted=false AND created_at > NOW() - $1::interval), "
            "r AS (SELECT COUNT(*) as c FROM reels WHERE is_deleted=false AND created_at > NOW() - $1::interval), "
            "u AS (SELECT COUNT(*) as c FROM merchants WHERE is_banned=false), "
            "m AS (SELECT COUNT(*) as c FROM messages WHERE created_at > NOW() - $1::interval), "
            "rev AS (SELECT COALESCE(SUM(amount),0) as s, COUNT(*) as n FROM payments WHERE status='completed' AND created_at > NOW() - $1::interval) "
            "SELECT p.c as pc, r.c as rc, u.c as uc, m.c as mc, rev.s as rs, rev.n as rn FROM p, r, u, m, rev";
        auto row = db->execSqlSync(q, interval);
        ::utils::JsonBuilder out;
        out.beginObj().strField("period", period);
        const auto countField = [&out](const char* key, const drogon::orm::Row& r, const char* col) {
            long long v = 0;
            try { v = r[col].as<long long>(); } catch (...) { v = 0; }
            out.intField(key, v);
        };
        if (row.empty()) {
            out.intField("products", 0).intField("reels", 0).intField("users", 0).intField("messages", 0);
        } else {
            countField("products", row[0], "pc");
            countField("reels", row[0], "rc");
            countField("users", row[0], "uc");
            countField("messages", row[0], "mc");
        }
        try{ out.numField("revenue", row.empty()?0.0:row[0]["rs"].as<double>()).intField("completed_payments", row.empty()?0:row[0]["rn"].as<int>()); }catch(...){ out.numField("revenue", 0).intField("completed_payments", 0); }
        out.endObj();
        auto resp = ::utils::jsonResponse(std::move(out));
        resp->addHeader("X-Cache","MISS");
        resp->addHeader("Cache-Control","no-store");
        ::utils::LruCache::instance().put(cacheKey, std::string(resp->body()), 60);
        cb(resp);
    } catch(const std::exception& e){
        try { LOG_ERROR << "admin/stats failed: " << e.what(); } catch (...) {}
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void AdminController::users(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req](auto&& workerCb) {
            this->usersBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void AdminController::usersBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        int page = 1;
        if (!parseIntParam(req, "page", 1, page)) {
            auto r = ::utils::jsonError("invalid_page"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        if (page < 1) page = 1;
        if (page > 200) page = 200;
        int limit = 50; long long offset=(static_cast<long long>(page)-1)*limit;
        auto res = db->execSqlSync("SELECT id,name,email,products_count,reels_count,is_verified,has_subscription,is_banned,is_admin FROM merchants ORDER BY created_at DESC LIMIT $1 OFFSET $2", static_cast<long long>(limit), offset);
        ::utils::JsonBuilder out;
        out.beginObj().key("users").beginArr();
        for(auto &r: res){ out.beginObj().strField("id",r["id"].as<std::string>()).strField("name",r["name"].as<std::string>()); try{out.strField("email",r["email"].as<std::string>());}catch(...){} out.intField("products_count",r["products_count"].as<int>()).intField("reels_count",r["reels_count"].as<int>()); { bool k=false; bool v=::utils::parsePgBool(r["is_verified"],k); out.boolField("is_verified", k&&v); } { bool k=false; bool v=::utils::parsePgBool(r["has_subscription"],k); out.boolField("has_subscription", k&&v); } { bool k=false; bool v=::utils::parsePgBool(r["is_banned"],k); out.boolField("is_banned", k&&v); } { bool k=false; bool v=::utils::parsePgBool(r["is_admin"],k); out.boolField("is_admin", k&&v); } out.endObj(); }
        out.endArr().intField("page", page).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch(const std::exception& e){ auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); }
}
void AdminController::revenue(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req](auto&& workerCb) {
            this->revenueBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void AdminController::revenueBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto done = db->execSqlSync("SELECT COALESCE(SUM(amount),0) as s, COUNT(*) as n FROM payments WHERE status='completed'");
        auto pend = db->execSqlSync("SELECT COUNT(*) as n FROM subscriptions WHERE status='pending'");
        auto act = db->execSqlSync("SELECT COUNT(*) as n, COALESCE(plan_id,'') as p FROM subscriptions WHERE status='active' GROUP BY plan_id");
        ::utils::JsonBuilder out;
        out.beginObj();
        try{ out.numField("revenue", done[0]["s"].as<double>()).intField("completed_payments", done[0]["n"].as<int>()); }catch(...){ out.numField("revenue", 0).intField("completed_payments", 0); }
        try{ out.intField("pending_subscriptions", pend[0]["n"].as<int>()); }catch(...){ out.intField("pending_subscriptions", 0); }
        out.key("active_by_plan").beginArr();
        for (auto &r : act) { out.beginObj(); try{ out.strField("plan_id", r["p"].as<std::string>()); }catch(...){ out.strField("plan_id", ""); } try{ out.intField("active", r["n"].as<int>()); }catch(...){ out.intField("active", 0); } out.endObj(); }
        out.endArr().endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch(...){ auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); }
}

void AdminController::pendingProducts(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req](auto&& workerCb) {
            this->pendingProductsBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void AdminController::pendingProductsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    int limit = 50;
    if (!parseIntParam(req, "limit", 50, limit)) {
        auto r = ::utils::jsonError("invalid_limit"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    limit = std::clamp(limit, 1, 100);
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync("SELECT id,title,description,merchant_id,merchant_name,price,currency,created_at,is_visible,moderation_status FROM products WHERE moderation_status<>'approved' AND is_deleted=false ORDER BY created_at DESC LIMIT $1", static_cast<long long>(limit));
        ::utils::JsonBuilder out;
        out.beginObj().key("products").beginArr();
        int prodCount = 0;
        for (auto &r : res) {
            out.beginObj().strField("id", r["id"].as<std::string>())
               .strField("title", r["title"].isNull()?"":r["title"].as<std::string>())
               .strField("description", r["description"].isNull()?"":r["description"].as<std::string>())
               .strField("merchant_id", r["merchant_id"].isNull()?"":r["merchant_id"].as<std::string>())
               .strField("merchant_name", r["merchant_name"].isNull()?"":r["merchant_name"].as<std::string>())
               .numField("price", r["price"].isNull()?0:r["price"].as<double>())
               .strField("currency", r["currency"].isNull()?"MAD":r["currency"].as<std::string>())
               .strField("created_at", r["created_at"].isNull()?"":r["created_at"].as<std::string>())
               .strField("moderation_status", r["moderation_status"].isNull()?"":r["moderation_status"].as<std::string>());
            try { out.boolField("is_visible", r["is_visible"].as<bool>()); } catch (...) { bool v=false; try { v=r["is_visible"].as<std::string>()=="t"; } catch (...) { v=false; } out.boolField("is_visible", v); }
            out.endObj();
            ++prodCount;
        }
        out.endArr().intField("count", prodCount).intField("limit", limit).endObj();
        auto resp = ::utils::jsonResponse(std::move(out));
        resp->addHeader("Cache-Control", "no-store");
        cb(resp);
    } catch(const std::exception& e){ try { LOG_ERROR << "admin/pending-products failed: " << e.what(); } catch (...) {} auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); }
}

void AdminController::approveProduct(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req, id](auto&& workerCb) {
            this->approveProductBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void AdminController::rejectProduct(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req, id](auto&& workerCb) {
            this->rejectProductBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void AdminController::approveProductBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (id.empty() || id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto upd = db->execSqlSync("UPDATE products SET is_visible=true, moderation_status='approved' WHERE id=$1 AND is_deleted=false RETURNING id", id);
        if (upd.empty()) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        LOG_WARN << "admin_audit actor=" << uid << " action=approve_product target=" << id << " outcome=ok";
        ::utils::LruCache::instance().del("product:" + id);
        ::utils::RedisCache::instance().del("product:" + id);
        ::utils::LruCache::instance().del("product_own:" + id);
        ::utils::RedisCache::instance().del("product_own:" + id);
        ::utils::LruCache::incrementProductVersion();
        ::utils::JsonBuilder out;
        out.beginObj().strField("id", id).strField("message", "approved").strField("moderation_status", "approved").boolField("is_visible", true).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch(const std::exception& e){ try { LOG_ERROR << "admin/approve-product failed: " << e.what(); } catch (...) {} auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); }
}

void AdminController::rejectProductBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (id.empty() || id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto upd = db->execSqlSync("UPDATE products SET is_visible=false, moderation_status='rejected' WHERE id=$1 AND is_deleted=false RETURNING id", id);
        if (upd.empty()) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        LOG_WARN << "admin_audit actor=" << uid << " action=reject_product target=" << id << " outcome=ok";
        ::utils::LruCache::instance().del("product:" + id);
        ::utils::RedisCache::instance().del("product:" + id);
        ::utils::LruCache::instance().del("product_own:" + id);
        ::utils::RedisCache::instance().del("product_own:" + id);
        ::utils::LruCache::incrementProductVersion();
        ::utils::JsonBuilder out;
        out.beginObj().strField("id", id).strField("message", "rejected").strField("moderation_status", "rejected").boolField("is_visible", false).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch(const std::exception& e){ try { LOG_ERROR << "admin/reject-product failed: " << e.what(); } catch (...) {} auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r); }
}

void AdminController::pendingReels(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req](auto&& workerCb) { this->pendingReelsBlocking(req, std::move(workerCb)); },
        std::move(cb));
}
void AdminController::approveReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req, id](auto&& workerCb) { this->setReelModerationBlocking(req, std::move(workerCb), id, true); },
        std::move(cb));
}
void AdminController::rejectReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::adminPool(),
        [this, req, id](auto&& workerCb) { this->setReelModerationBlocking(req, std::move(workerCb), id, false); },
        std::move(cb));
}
void AdminController::pendingReelsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    int limit = 50;
    if (!parseIntParam(req, "limit", 50, limit)) {
        auto r = ::utils::jsonError("invalid_limit"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    limit = std::clamp(limit, 1, 100);
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync(
            "SELECT id,title,description,merchant_id,merchant_name,created_at,moderation_status "
            "FROM reels WHERE moderation_status<>'approved' AND is_deleted=false "
            "ORDER BY created_at DESC LIMIT $1", static_cast<long long>(limit));
        ::utils::JsonBuilder out;
        out.beginObj().key("reels").beginArr();
        int reelCount = 0;
        for (auto &r : res) {
            out.beginObj().strField("id", r["id"].as<std::string>())
               .strField("title", r["title"].isNull()?"":r["title"].as<std::string>())
               .strField("description", r["description"].isNull()?"":r["description"].as<std::string>())
               .strField("merchant_id", r["merchant_id"].isNull()?"":r["merchant_id"].as<std::string>())
               .strField("merchant_name", r["merchant_name"].isNull()?"":r["merchant_name"].as<std::string>())
               .strField("created_at", r["created_at"].isNull()?"":r["created_at"].as<std::string>())
               .strField("moderation_status", r["moderation_status"].isNull()?"":r["moderation_status"].as<std::string>())
               .endObj();
            ++reelCount;
        }
        out.endArr().intField("count", reelCount).intField("limit", limit).endObj();
        auto resp = ::utils::jsonResponse(std::move(out));
        resp->addHeader("Cache-Control", "no-store");
        cb(resp);
    } catch (const std::exception& e) {
        try { LOG_ERROR << "admin/pending-reels failed: " << e.what(); } catch (...) {}
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void AdminController::setReelModerationBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id, bool approve) {
    std::string uid = checkAdmin(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (id.empty() || id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto upd = approve
            ? db->execSqlSync("UPDATE reels SET is_visible=true, moderation_status='approved' WHERE id=$1 AND is_deleted=false RETURNING id", id)
            : db->execSqlSync("UPDATE reels SET is_visible=false, moderation_status='rejected' WHERE id=$1 AND is_deleted=false RETURNING id", id);
        if (upd.empty()) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        LOG_WARN << "admin_audit actor=" << uid << " action=" << (approve ? "approve_reel" : "reject_reel") << " target=" << id << " outcome=ok";
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        ::utils::LruCache::incrementReelVersion();
        ::utils::JsonBuilder out;
        out.beginObj().strField("id", id).strField("message", approve?"approved":"rejected")
           .strField("moderation_status", approve?"approved":"rejected").boolField("is_visible", approve).endObj();
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        try { LOG_ERROR << "admin/reel-moderation failed: " << e.what(); } catch (...) {}
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
