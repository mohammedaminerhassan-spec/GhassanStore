#include "AnalyticsController.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/Cache.h"
#include <drogon/drogon.h>
#include <algorithm>
#include <chrono>
#include <optional>
#include <string>
#include "../utils/JsonWrite.h"
namespace {
using namespace drogon;
std::string userId(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
HttpResponsePtr err(HttpStatusCode code, const char* msg) {
    auto r = ::utils::jsonError(msg ? msg : "");
    r->setStatusCode(code);
    return r;
}
long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}
struct PeriodCfg {
    const char* unit;
    const char* step;
    const char* fmt;
    const char* since;
    const char* span;
};
const PeriodCfg& cfgFor(const std::string& p) {
    static const PeriodCfg dayCfg {"hour", "1 hour", "HH24:MI", "date_trunc('hour', now()) - interval '23 hours'", "24 hours"};
    static const PeriodCfg weekCfg {"day", "1 day", "MM-DD", "date_trunc('day', now()) - interval '6 days'", "7 days"};
    static const PeriodCfg monthCfg {"day", "1 day", "MM-DD", "date_trunc('day', now()) - interval '29 days'", "30 days"};
    static const PeriodCfg yearCfg {"month", "1 month", "YYYY-MM", "date_trunc('month', now()) - interval '11 months'", "12 months"};
    if (p == "day") return dayCfg;
    if (p == "month") return monthCfg;
    if (p == "year") return yearCfg;
    return weekCfg;
}
// Growth percentage, or nullopt when there is no previous-period baseline:
// reporting 100%/0% for a zero baseline fabricated a metric (a brand-new
// merchant showed "+100% growth"). Callers emit JSON null in that case.
std::optional<double> growthPct(double cur, double prev) {
    if (prev <= 0.0) return std::nullopt;
    return (cur - prev) / prev * 100.0;
}
}
void AnalyticsController::overview(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::analyticsPool(),
        [this, req](auto&& workerCb) {
            this->overviewBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void AnalyticsController::overviewBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = userId(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    bool banKnown = false;
    const bool banned = ::utils::callerBannedState(uid, banKnown);
    // Ban gate BEFORE any cache read: a cached dashboard must never be
    // served to a banned (or ban-indeterminate) account, even for 60s.
    if (!banKnown || banned) { cb(::utils::accountSuspendedResponse()); return; }
    std::string period = req->getParameter("period");
    if (period != "day" && period != "week" && period != "month" && period != "year") period = "week";
    const PeriodCfg& cfg = cfgFor(period);
    const std::string cacheKey = "analytics:overview:" + uid + ":" + period;
    if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
        auto r = HttpResponse::newHttpResponse();
        r->setBody(*c);
        ::utils::markJson(r);
        r->addHeader("X-Cache", "HIT");
        cb(r);
        return;
    }
    {
        std::string rv;
        if (::utils::RedisCache::instance().get(cacheKey, rv) && !rv.empty()) {
            ::utils::LruCache::instance().put(cacheKey, rv, 60);
            auto r = HttpResponse::newHttpResponse();
            r->setBody(rv);
            ::utils::markJson(r);
            r->addHeader("X-Cache", "HIT-REDIS");
            cb(r);
            return;
        }
    }
    try {
        auto db = ::utils::resolveDb();
        if (!db) { cb(err(k503ServiceUnavailable, "database_unavailable")); return; }
        const std::string since = cfg.since;
        const std::string span = cfg.span;
        const std::string seriesSql =
            std::string("WITH b AS (SELECT generate_series((") + since + "), date_trunc('" + cfg.unit + "', now()), interval '" + cfg.step + "') AS bucket), "
            "ev AS (SELECT date_trunc('" + cfg.unit + "', e.event_at) AS bucket, "
                   "count(*) FILTER (WHERE lower(e.event_type)='view') AS views, "
                   "count(*) FILTER (WHERE lower(e.event_type)='click') AS clicks, "
                   "count(*) FILTER (WHERE lower(e.event_type) IN ('favorite','like')) AS favs "
                "FROM analytics_events e JOIN products p ON p.id = e.product_id "
                "WHERE p.merchant_id=$1 AND e.event_at >= (" + since + ") GROUP BY 1), "
            "od AS (SELECT date_trunc('" + cfg.unit + "', o.created_at) AS bucket, count(*) AS orders, "
                   "COALESCE(sum(o.total_price) FILTER (WHERE o.status IN ('confirmed','shipped','delivered')), 0) AS revenue "
                "FROM orders o WHERE o.merchant_id=$1 AND o.created_at >= (" + since + ") GROUP BY 1) "
            "SELECT to_char(b.bucket, '" + cfg.fmt + "') AS label, "
                   "COALESCE(ev.views, 0) AS views, COALESCE(ev.clicks, 0) AS clicks, COALESCE(ev.favs, 0) AS favs, "
                   "COALESCE(od.orders, 0) AS orders, COALESCE(od.revenue, 0) AS revenue "
            "FROM b LEFT JOIN ev ON ev.bucket = b.bucket LEFT JOIN od ON od.bucket = b.bucket "
            "ORDER BY b.bucket";
        auto rows = db->execSqlSync(seriesSql, uid);
        const std::string prevSql =
            std::string("WITH bounds AS (SELECT (" + since + ") AS s), "
            "ev AS (SELECT count(*) FILTER (WHERE lower(e.event_type)='view') AS views, "
                   "count(*) FILTER (WHERE lower(e.event_type)='click') AS clicks, "
                   "count(*) FILTER (WHERE lower(e.event_type) IN ('favorite','like')) AS favs "
                "FROM analytics_events e JOIN products p ON p.id = e.product_id "
                "WHERE p.merchant_id=$1 "
                "AND e.event_at >= (SELECT s FROM bounds) - interval '" + span + "' "
                "AND e.event_at < (SELECT s FROM bounds)) "
            "SELECT ev.views, ev.clicks, ev.favs, "
            "(SELECT count(*) FROM orders o WHERE o.merchant_id=$1 "
              "AND o.created_at >= (SELECT s FROM bounds) - interval '" + span + "' AND o.created_at < (SELECT s FROM bounds)) AS orders, "
            "(SELECT COALESCE(sum(o.total_price) FILTER (WHERE o.status IN ('confirmed','shipped','delivered')), 0) FROM orders o WHERE o.merchant_id=$1 "
              "AND o.created_at >= (SELECT s FROM bounds) - interval '" + span + "' AND o.created_at < (SELECT s FROM bounds)) AS revenue "
            "FROM ev");
        // The previous version ran three independent scans of the very same
        // `analytics_events ⋈ products` range (one per event type) plus two
        // more over `orders`. This is a single aggregate pass instead.
        auto prev = db->execSqlSync(prevSql, uid);
        const std::string topSql =
            std::string("SELECT p.id AS id, p.title AS title, COALESCE(p.logo_uri, '') AS logo_uri, "
                   "count(*) FILTER (WHERE lower(e.event_type)='view') AS views, "
                   "count(*) FILTER (WHERE lower(e.event_type)='click') AS clicks, "
                   "count(*) FILTER (WHERE lower(e.event_type) IN ('favorite','like')) AS favs "
                "FROM products p "
                "LEFT JOIN analytics_events e ON e.product_id = p.id AND e.event_at >= (" + since + ") "
                "WHERE p.merchant_id=$1 AND p.is_deleted = false "
                "GROUP BY p.id, p.title, p.logo_uri "
                "HAVING count(e.id) > 0 "
                "ORDER BY views DESC, clicks DESC, p.title ASC LIMIT 5");
        auto top = db->execSqlSync(topSql, uid);
        const std::string catSql =
            std::string("SELECT count(*) AS total, "
                   "count(*) FILTER (WHERE is_deleted = false) AS active, "
                   "count(*) FILTER (WHERE created_at >= (" + since + ")) AS fresh, "
                   "COALESCE((SELECT currency FROM products WHERE merchant_id=$1 AND currency <> '' GROUP BY currency ORDER BY COUNT(*) DESC, currency ASC LIMIT 1), 'MAD') AS currency "
                "FROM products WHERE merchant_id=$1");
        auto cat = db->execSqlSync(catSql, uid);
        long long curViews = 0, curClicks = 0, curFavs = 0, curOrders = 0;
        double curRevenue = 0.0;
        ::utils::JsonBuilder seriesB;
        seriesB.beginArr();
        for (auto& r : rows) {
            std::string label;
            try { label = r["label"].as<std::string>(); } catch (...) { label = ""; }
            long long v = 0, c = 0, f = 0, o = 0;
            try { v = r["views"].as<long long>(); } catch (...) {}
            try { c = r["clicks"].as<long long>(); } catch (...) {}
            try { f = r["favs"].as<long long>(); } catch (...) {}
            try { o = r["orders"].as<long long>(); } catch (...) {}
            double rev = 0.0;
            try { rev = r["revenue"].as<double>(); } catch (...) { rev = 0.0; }
            curViews += v; curClicks += c; curFavs += f; curOrders += o; curRevenue += rev;
            seriesB.beginObj().strField("date", label).intField("views", v).intField("clicks", c)
                   .intField("favorites", f).intField("orders", o).numField("revenue", rev).endObj();
        }
        seriesB.endArr();
        double pViews = 0, pClicks = 0, pFavs = 0, pOrders = 0, pRevenue = 0;
        if (!prev.empty()) {
            try { pViews = prev[0]["views"].as<double>(); } catch (...) {}
            try { pClicks = prev[0]["clicks"].as<double>(); } catch (...) {}
            try { pFavs = prev[0]["favs"].as<double>(); } catch (...) {}
            try { pOrders = prev[0]["orders"].as<double>(); } catch (...) {}
            try { pRevenue = prev[0]["revenue"].as<double>(); } catch (...) {}
        }
        ::utils::JsonBuilder topB;
        topB.beginArr();
        for (auto& r : top) {
            topB.beginObj();
            try { topB.strField("product_id", r["id"].as<std::string>()); } catch (...) { topB.strField("product_id", ""); }
            try { topB.strField("title", r["title"].as<std::string>()); } catch (...) { topB.strField("title", ""); }
            try { topB.strField("logo_uri", r["logo_uri"].as<std::string>()); } catch (...) { topB.strField("logo_uri", ""); }
            try { topB.intField("views", r["views"].as<long long>()); } catch (...) { topB.intField("views", 0); }
            try { topB.intField("clicks", r["clicks"].as<long long>()); } catch (...) { topB.intField("clicks", 0); }
            try { topB.intField("favorites", r["favs"].as<long long>()); } catch (...) { topB.intField("favorites", 0); }
            topB.endObj();
        }
        topB.endArr();
        long long totalProducts = 0, activeProducts = 0, newProducts = 0;
        std::string currency = "MAD";
        if (!cat.empty()) {
            try { totalProducts = cat[0]["total"].as<long long>(); } catch (...) {}
            try { activeProducts = cat[0]["active"].as<long long>(); } catch (...) {}
            try { newProducts = cat[0]["fresh"].as<long long>(); } catch (...) {}
            try { currency = cat[0]["currency"].as<std::string>(); } catch (...) {}
        }
        ::utils::JsonBuilder out;
        out.beginObj().strField("period", period).intField("generated_at", nowMs())
           .key("totals").beginObj()
           .intField("views", curViews).intField("clicks", curClicks).intField("favorites", curFavs)
           .intField("orders", curOrders).numField("revenue", curRevenue).strField("currency", currency)
           .intField("products", static_cast<int>(totalProducts)).intField("active_products", static_cast<int>(activeProducts))
           .intField("new_products", static_cast<int>(newProducts)).endObj()
           .key("rates").beginObj()
           .numField("ctr", curViews > 0 ? static_cast<double>(curClicks) / static_cast<double>(curViews) : 0.0)
           .numField("conversion", curViews > 0 ? static_cast<double>(curOrders) / static_cast<double>(curViews) : 0.0).endObj()
           .key("growth").beginObj();
        const auto growthField = [&out](const char* key, double cur, double prev) {
            if (const auto g = growthPct(cur, prev)) out.numField(key, *g);
            else out.key(key).nullval();
        };
        growthField("views", static_cast<double>(curViews), pViews);
        growthField("clicks", static_cast<double>(curClicks), pClicks);
        growthField("favorites", static_cast<double>(curFavs), pFavs);
        growthField("orders", static_cast<double>(curOrders), pOrders);
        growthField("revenue", curRevenue, pRevenue);
        out.endObj()
           .rawField("series", seriesB.str()).rawField("top_products", topB.str()).endObj();
        auto resp = ::utils::jsonResponse(std::move(out));
        resp->addHeader("X-Cache", "MISS");
        // The response body is already the serialised payload: reuse it for
        // both cache tiers instead of running a second (jsoncpp) serialiser.
        std::string body(resp->body());
        // Both tiers use the SAME TTL. The L1 entry used to expire after 60 s
        // while the shared entry lived for 300 s, so once L1 expired the
        // handler was served a five-minute-old payload and re-armed it for
        // another 60 s - the effective TTL was 300 s and the dashboard could
        // show revenue that was five minutes stale.
        constexpr int kAnalyticsCacheTtlSec = 60;
        ::utils::RedisCache::instance().set(cacheKey, body, kAnalyticsCacheTtlSec);
        ::utils::LruCache::instance().put(cacheKey, body, kAnalyticsCacheTtlSec);
        cb(resp);
    } catch (const std::exception&) {
        cb(err(k503ServiceUnavailable, "analytics_failed"));
    } catch (...) {
        cb(err(k503ServiceUnavailable, "analytics_failed"));
    }
}
