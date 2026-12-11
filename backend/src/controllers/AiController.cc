#include "AiController.h"
#include "../utils/Cache.h"
#include "../utils/Globals.h"
#include "../utils/AiQuota.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/JsonIn.h"
#include <drogon/drogon.h>
#include <algorithm>
#include <cctype>
#include <charconv>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#include "../utils/JsonWrite.h"
namespace {
using namespace drogon;
std::string userId(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
HttpResponsePtr err(HttpStatusCode code,const char* msg){ auto r=::utils::jsonError(msg); r->setStatusCode(code); return r; }
// Pre-admission at handler entry (before token verify / body parse on the
// I/O thread); the ticket is moved into the offload call.
bool tryAdmit(std::function<void(const HttpResponsePtr&)>& cb, ::utils::Governor::Ticket& ticket) {
    if (ticket.admitted()) return true;
    auto r = err(k503ServiceUnavailable, "overloaded");
    r->addHeader("Retry-After", ::utils::retryAfterFor(ticket.cls()));
    cb(r);
    return false;
}
int parseLimitParam(const HttpRequestPtr& req, int fallback, int lo, int hi) {
    const std::string s = req->getParameter("limit");
    if (s.empty()) return fallback;
    long long v = 0;
    const auto res = std::from_chars(s.data(), s.data() + s.size(), v);
    if (res.ec != std::errc() || res.ptr != s.data() + s.size()) return fallback;
    return static_cast<int>(std::clamp(v, static_cast<long long>(lo), static_cast<long long>(hi)));
}
long long nowMs(){ return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count(); }
float clamp01(double x){ return static_cast<float>(std::clamp(x,0.0,1.0)); }
std::string escapeLike(const std::string& s){ return ::utils::escapeLike(s); }
drogon::orm::DbClientPtr dbClient(){
    if(g_db) return g_db;
    try{ return drogon::app().getDbClient(); }catch(...){ return nullptr; }
}
// Unified quota service lives in utils/AiQuota.h (shared with
// ModerationController); alias + wrapper keep call sites unchanged.
using QuotaResult = ::utils::AiQuotaResult;
QuotaResult aiQuotaCheck(const std::string& uid, int cap, const char* quotaClass) {
    return ::utils::aiQuotaCheck(uid, cap, quotaClass, 1);
}
bool validToken(const std::string& s, size_t maxLen) {
    if (s.empty() || s.size() > maxLen) return false;
    for (char c : s) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '-' || c == '_';
        if (!ok) return false;
    }
    return true;
}
constexpr int kRankedMaxPage = 200;
constexpr int kAiDailyCap = 60;
constexpr int kTrackDailyCap = 600;
constexpr int kCheapDailyCap = 2000;
}
void AiController::productAnalyze(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}
    auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    const auto body=*j; const std::string productId=body.get("product_id","").asStringSafe();
    const std::string title=body.get("title","").asStringSafe(); const std::string desc=body.get("description","").asStringSafe();
    const std::string category=body.get("category","").asStringSafe(); const double price=body.get("price",0).isNumeric()?body.get("price",0).asDouble():0;
    bool arrayHasImages = false;
    if (body.isMember("image_uris") && body["image_uris"].isArray())
        arrayHasImages = !body["image_uris"].empty();
    else if (body.isMember("image_uris") && body["image_uris"].isString())
        arrayHasImages = !body["image_uris"].asStringSafe().empty();
    if (productId.size()>128 || title.size()>200 || desc.size()>5000 || category.size()>100 || price<0) { cb(err(k400BadRequest,"invalid_product_analysis")); return; }
    const bool hasImages = arrayHasImages || body.get("logo_uri","").asStringSafe().size()>0;
    // The quota probe talks to Redis, which is a blocking network round-trip:
    // it must run on a worker thread, never on a Drogon I/O thread.
    ::utils::offloadCallback(::utils::WorkerPools::readPool(), [uid,productId,title,desc,category,price,hasImages](auto&& done){
        try{
            const auto quota = aiQuotaCheck(uid, kAiDailyCap, "ai");
            if (quota == QuotaResult::Suspended) { done(::utils::accountSuspendedResponse()); return; }
            if (quota == QuotaResult::Exceeded) {
                done(err(k429TooManyRequests,"ai_quota_exceeded")); return;
            }
            double market=price;
            auto db=dbClient();
            if(db && !category.empty()){
                auto r=db->execSqlSync("SELECT AVG(price) AS avg_price FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category=$1 AND price>0",category);
                if(!r.empty()&&!r[0]["avg_price"].isNull()) market=r[0]["avg_price"].as<double>();
            }
            const float titleScore=clamp01(static_cast<double>(title.size())/30.0);
            const float descScore=clamp01(static_cast<double>(desc.size())/200.0);
            const float imgScore=hasImages?0.8f:0.0f;
            const float completeness=(titleScore+descScore+imgScore)/3.0f;
            std::vector<std::string> suggestions;
            if(title.size()<10) suggestions.emplace_back("Ø­Ø³Ù‘Ù† Ø¹Ù†ÙˆØ§Ù† Ø§Ù„Ù…Ù†ØªØ¬ ÙˆØ£Ø¶Ù Ù…Ø¹Ù„ÙˆÙ…Ø§Øª ÙˆØ§Ø¶Ø­Ø©");
            if(desc.size()<80) suggestions.emplace_back("Ø£Ø¶Ù ÙˆØµÙØ§Ù‹ Ø£ÙƒØ«Ø± ØªÙØµÙŠÙ„Ø§Ù‹");
            if(!hasImages) suggestions.emplace_back("Ø£Ø¶Ù ØµÙˆØ±Ø© ÙˆØ§Ø¶Ø­Ø© Ù„Ù„Ù…Ù†ØªØ¬");
            std::vector<std::string> warnings;
            if(price<=0) warnings.emplace_back("Ø§Ù„Ø³Ø¹Ø± ØºÙŠØ± ØµØ§Ù„Ø­");
            ::utils::JsonBuilder out;
            out.beginObj().strField("product_id", productId).numField("overall_score", completeness*100.f).numField("confidence_score", completeness)
               .numField("completeness_score", completeness).numField("image_score", imgScore).numField("title_score", titleScore).numField("description_score", descScore).numField("category_accuracy", category.empty()?0.0:0.8)
               .boolField("is_blurry", false).boolField("appears_fake", false).boolField("is_duplicate", false).boolField("price_is_realistic", (price>0 && market>0 && std::abs(price-market)<=market*0.5))
               .numField("estimated_market_value", market)
               .key("suggestions").beginArr();
            for (const auto& s : suggestions) out.str(s);
            out.endArr().key("warnings").beginArr();
            for (const auto& s : warnings) out.str(s);
            out.endArr().key("improvements").beginArr().endArr()
               .boolField("ready_to_publish", (titleScore>=0.3f && descScore>=0.3f && hasImages && price>0)).intField("timestamp", nowMs())
               .strField("model", "heuristic-v1").boolField("authoritative", false).strField("availability", "heuristic").endObj();
            done(::utils::jsonResponse(std::move(out)));
        }catch(...){done(err(k503ServiceUnavailable,"ai_analysis_failed"));}
    },std::move(cb), std::move(admission));
}
void AiController::productScore(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb,std::string id){
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(id.empty()||id.size()>128){cb(err(k400BadRequest,"invalid_id"));return;}
    const std::string cacheKey="ai:product_score:"+id;
    ::utils::offloadResponse(::utils::WorkerPools::readPool(),[id,uid,cacheKey](){
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        auto db=dbClient();
        if(!db) return err(k503ServiceUnavailable,"database_unavailable");
        // GSA-013 FIX: authorisation must be decided BEFORE the cache is read.
        // A cheap 3-column PK lookup keeps the cache useful without leaking a
        // hidden/pending product's score to non-owners for the whole TTL.
        auto auth=db->execSqlSync("SELECT COALESCE(merchant_id::text,'') AS merchant_id,COALESCE(is_visible,false) AS is_visible,COALESCE(moderation_status,'') AS moderation_status FROM products WHERE id=$1 AND is_deleted=false",id);
        if(auth.empty()) return err(k404NotFound,"not_found");
        const bool isOwner = (auth[0]["merchant_id"].as<std::string>() == uid);
        const bool isVisible = [] (const drogon::orm::Field& f) { bool k=false; bool v=::utils::parsePgBool(f,k); return k && v; }(auth[0]["is_visible"]);
        const std::string modStatus = auth[0]["moderation_status"].isNull() ? std::string{} : auth[0]["moderation_status"].as<std::string>();
        if (!isOwner && (!isVisible || modStatus != "approved")) {
            return err(k403Forbidden, "forbidden");
        }
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){ auto r=HttpResponse::newHttpResponse(); r->setBody(*c); ::utils::markJson(r); r->addHeader("X-Cache","HIT"); return r; }
        auto r=db->execSqlSync("SELECT COALESCE(title,'') AS title,COALESCE(description,'') AS description,COALESCE(logo_uri,'') AS logo_uri,COALESCE(price,0) AS price,category,merchant_id,is_visible,moderation_status FROM products WHERE id=$1 AND is_deleted=false",id);
        if(r.empty()) return err(k404NotFound,"not_found");
        bool img=false;
        double score=0;
        try {
            img=!r[0]["logo_uri"].as<std::string>().empty();
            score=(std::min<size_t>(r[0]["title"].as<std::string>().size(),30)/30.0)*30+(std::min<size_t>(r[0]["description"].as<std::string>().size(),200)/200.0)*40+(img?20:0)+(r[0]["price"].as<double>()>0?10:0);
        } catch (...) { return err(k503ServiceUnavailable,"database_unavailable"); }
        ::utils::JsonBuilder ob;
        ob.beginObj().numField("score", score/100.0f).numField("overall_score", score).strField("model", "heuristic-v1").boolField("authoritative", false).endObj();
        auto resp=::utils::jsonResponse(std::move(ob));
        if (isOwner || (isVisible && modStatus == "approved")) {
            ::utils::LruCache::instance().put(cacheKey, std::string(resp->body()), 300);
        }
        return resp;
    },std::move(cb), std::move(admission));
}
void AiController::rankedFeed(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    int page=::utils::asIntClamped((*j).get("page",0),0,0,100000), size=::utils::asIntClamped((*j).get("page_size",20),20,1,50);
    std::vector<std::string> cand;
    if (const auto ids = (*j).get("product_ids"); ids.isArray()) {
        for (const auto &v : ids) {
            if (cand.size() >= 200) break;
            if(!v.isString()) continue;
            const std::string s = v.asString();
            if (validToken(s,128)) cand.push_back(s);
        }
    }
    // Page cap applies to BOTH branches: with candidate ids the OFFSET
    // reached page*size up to 5,000,000 (expensive deep-offset scan).
    if (page > kRankedMaxPage) { cb(err(k400BadRequest, "page_too_deep")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),[uid,page,size,cand](auto&& done){ try{
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) { done(::utils::accountSuspendedResponse()); return; }
        if (quota == QuotaResult::Exceeded) { done(err(k429TooManyRequests,"ai_quota_exceeded")); return; }
        auto db=dbClient(); if(!db){done(err(k503ServiceUnavailable,"database_unavailable"));return;}
        drogon::orm::Result rows{nullptr};
        long long totalCount = 0;
        if (cand.empty()) {
            auto cnt=db->execSqlSync("SELECT COUNT(*) AS n FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)");
            if(!cnt.empty()) totalCount=cnt[0]["n"].as<long long>();
            rows=db->execSqlSync(
                "SELECT id,COALESCE(likes,0) AS likes,COALESCE(rating,0) AS rating,COALESCE(date_added,0) AS date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) "
                "ORDER BY date_added DESC,id DESC LIMIT $1 OFFSET $2",
                static_cast<long long>(size + 1), static_cast<long long>(page) * size);
        } else {
            std::string joined; for(size_t i=0;i<cand.size();++i){ if(i) joined.push_back(','); joined+=cand[i]; }
            auto cnt=db->execSqlSync("SELECT COUNT(*) AS n FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND id = ANY(string_to_array($1, ','))", joined);
            if(!cnt.empty()) totalCount=cnt[0]["n"].as<long long>();
            rows=db->execSqlSync(
                "SELECT id,COALESCE(likes,0) AS likes,COALESCE(rating,0) AS rating,COALESCE(date_added,0) AS date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) "
                "AND id = ANY(string_to_array($1, ',')) "
                "ORDER BY date_added DESC,id DESC LIMIT $2 OFFSET $3", joined,
                static_cast<long long>(size + 1), static_cast<long long>(page) * size);
        }
        const bool hasMore = rows.size() > static_cast<size_t>(size);
        const size_t n = std::min<size_t>(rows.size(), static_cast<size_t>(size));
        ::utils::JsonBuilder out;
        out.beginObj().strField("section", "ranked").intField("page", page).key("items").beginArr();
        int pos=0;
        for(size_t i=0;i<n;++i){
            auto r=rows[i];
            const float engagement=clamp01(r["likes"].as<int>()/1000.0);
            const float fresh=clamp01((nowMs()-r["date_added"].as<long long>())<7LL*86400000?1:0.4);
            out.beginObj().strField("product_id", r["id"].as<std::string>())
               .intField("rank_position", ++pos+page*size)
               .numField("final_score", 0.6f*engagement+0.4f*fresh)
               .numField("image_quality_score", 0.5f).numField("ctr_score", 0.5f).numField("engagement_score", engagement)
               .numField("freshness_score", fresh).numField("seller_rep_score", clamp01(r["rating"].as<double>()/5.0))
               .numField("user_affinity_score", 0.5f).boolField("is_promoted", false).boolField("is_flagged", false).strField("feed_section", "ranked").endObj();
        }
        out.endArr().intField("total", totalCount).boolField("has_next_page", hasMore)
           .strField("model", "heuristic-v1").boolField("authoritative", false).endObj();
        done(::utils::jsonResponse(std::move(out)));
    }catch(...){done(err(k503ServiceUnavailable,"ranking_failed"));}},std::move(cb), std::move(admission));
}
void AiController::rankingSignal(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;} auto ev=*j;
    if(ev.get("signal_type","").asStringSafe().size()>64||ev.get("product_id","").asStringSafe().size()>128||ev.get("session_id","").asStringSafe().size()>128||ev.get("query","").asStringSafe().size()>200){cb(err(k400BadRequest,"signal_too_large"));return;}
    ::utils::offloadResponse(::utils::WorkerPools::metricsPool(),[uid,ev](){
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{std::string pidEff=ev.get("product_id","").asString();if(!pidEff.empty()){auto vis=db->execSqlSync("SELECT COALESCE(merchant_id::text,'') AS merchant_id FROM products WHERE id=$1 AND is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)",pidEff);if(vis.empty())pidEff.clear();else{std::string sigLower=ev.get("signal_type","signal").asString();for(auto&c:sigLower)c=static_cast<char>(std::tolower(static_cast<unsigned char>(c)));if(sigLower=="view"&&vis[0]["merchant_id"].as<std::string>()==uid)return ::utils::jsonResponseStr("{}");const std::string dedupeKey="analytics:dedupe:"+uid+":"+pidEff+":"+sigLower;long long dc=0;const bool counted=::utils::RedisCache::instance().incrWithTtl(dedupeKey,3600,dc)||::utils::RedisCache::instance().incrLocalWithTtl(dedupeKey,3600,dc);if(counted&&dc>1)return ::utils::jsonResponseStr("{}");}}db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,NOW())",drogon::utils::getUuid(),ev.get("signal_type","signal").asString(),pidEff,uid,ev.get("query","").asString(),::utils::asIntClamped(ev.get("results_count",0),0,0,1000000),ev.get("session_id","").asString());return ::utils::jsonResponseStr("{}");}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb), std::move(admission));
}
void AiController::search(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;} std::string q=(*j).get("query","").asStringSafe(); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int page=::utils::asIntClamped((*j).get("page",0),0,0,10000),size=::utils::asIntClamped((*j).get("page_size",20),20,1,50);std::string cat=(*j).get("category","").asStringSafe();double minp=(*j).get("min_price",-1).isNumeric()?(*j).get("min_price",-1).asDouble():-1,maxp=(*j).get("max_price",-1).isNumeric()?(*j).get("max_price",-1).asDouble():-1;
    std::string cursor=(*j).get("cursor","").asStringSafe(); bool hasCursor=false; long long cursorDate=0; std::string cursorId;
    if(!cursor.empty()){ const std::string dec=::utils::JwtUtil::base64UrlDecode(cursor); const auto sep=dec.find(':'); if(sep==std::string::npos){cb(err(k400BadRequest,"invalid_cursor"));return;} try{cursorDate=std::stoll(dec.substr(0,sep));cursorId=dec.substr(sep+1);hasCursor=!cursorId.empty();}catch(...){cb(err(k400BadRequest,"invalid_cursor"));return;}}
    const int fetch=size+1;
    ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,q,page,size,cat,minp,maxp,hasCursor,cursorDate,cursorId,fetch](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        std::string sql="SELECT id,COALESCE(title,'') AS title,COALESCE(description,'') AS description,COALESCE(category,'') AS category,COALESCE(price,0) AS price,COALESCE(currency,'MAD') AS currency,COALESCE(logo_uri,'') AS logo_uri,COALESCE(merchant_name,'') AS merchant_name,COALESCE(date_added,0) AS date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND ($1='' OR search_vector @@ plainto_tsquery('simple', $1)) AND ($2='' OR category=$2) AND ($3<0 OR price>=$3) AND ($4<0 OR price<=$4) AND ($5::boolean=false OR date_added < $6 OR (date_added=$6 AND id < $7)) ORDER BY date_added DESC,id DESC LIMIT $8";
        long long totalResults = -1;
        try { auto cnt=db->execSqlSync("SELECT COUNT(*) AS n FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND ($1='' OR search_vector @@ plainto_tsquery('simple', $1)) AND ($2='' OR category=$2) AND ($3<0 OR price>=$3) AND ($4<0 OR price<=$4)",q,cat,minp,maxp); if(!cnt.empty()) totalResults=cnt[0]["n"].as<long long>(); } catch (...) { totalResults = -1; }
        auto rows=db->execSqlSync(sql,q,cat,minp,maxp,hasCursor,cursorDate,cursorId,fetch);
        const bool hasMore=rows.size()>static_cast<size_t>(size);
        const size_t appended = std::min(rows.size(), static_cast<size_t>(size));
        if (totalResults < 0) totalResults = static_cast<long long>(appended);
        std::string nextCursor;
        if(hasMore && appended > 0){ try{ auto last=rows[static_cast<size_t>(size)-1]; nextCursor=::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>())+":"+last["id"].as<std::string>()); }catch(...){ nextCursor.clear(); } }
        ::utils::JsonBuilder ob;
        ob.beginObj().strField("query", q).strField("corrected_query", q).strField("detected_language", "MIXED")
          .intField("page", page).intField("page_size", size).boolField("has_next_page", hasMore)
          .key("results").beginArr();
        for(size_t i=0;i<appended;++i){auto r=rows[i];float s=q.empty()?0.1f:(r["title"].as<std::string>().find(q)!=std::string::npos?1.f:0.5f);
          ob.beginObj().strField("product_id", r["id"].as<std::string>()).strField("title", r["title"].as<std::string>()).strField("description", r["description"].as<std::string>()).strField("category", r["category"].as<std::string>()).numField("price", r["price"].as<double>()).strField("currency", r["currency"].as<std::string>()).strField("logo_uri", r["logo_uri"].as<std::string>()).strField("merchant_name", r["merchant_name"].as<std::string>()).numField("relevance_score", s).numField("ranking_score", s).key("matched_tokens").beginArr().endArr().endObj();}
        ob.endArr().intField("total_results", totalResults)
          .key("suggestions").beginArr().endArr().key("related_searches").beginArr().endArr().intField("search_duration_ms", 0).endObj();
        auto resp=::utils::jsonResponse(std::move(ob)); if(!nextCursor.empty()) resp->addHeader("X-Next-Cursor",nextCursor); return resp;}catch(...){return err(k503ServiceUnavailable,"search_failed");}},std::move(cb), std::move(admission));
}
void AiController::autocomplete(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} std::string q=req->getParameter("q"); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int limit=parseLimitParam(req,5,1,10);::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,q,limit](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kCheapDailyCap, "cheap");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        const std::string cacheKey="ai:autocomplete:"+q+":"+std::to_string(limit);
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){auto hr=HttpResponse::newHttpResponse();hr->setBody(*c);::utils::markJson(hr);hr->addHeader("X-Cache","HIT");return hr;}
        auto r=db->execSqlSync("SELECT title,COUNT(*) AS c FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND title ILIKE $1 ESCAPE '!' GROUP BY title ORDER BY c DESC LIMIT $2","%"+escapeLike(q)+"%",static_cast<long long>(limit));::utils::JsonBuilder ab;ab.beginArr();for(auto&x:r){ab.beginObj().strField("text", x["title"].as<std::string>()).strField("type", "AUTOCOMPLETE").numField("score", 0.8f).intField("product_count", x["c"].as<int>()).endObj();}ab.endArr();auto resp=::utils::jsonResponse(std::move(ab));::utils::LruCache::instance().put(cacheKey,std::string(resp->body()),60);return resp;}catch(...){return err(k503ServiceUnavailable,"autocomplete_failed");}},std::move(cb), std::move(admission));}
void AiController::trending(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} int limit=parseLimitParam(req,10,1,20); const std::string cacheKey="ai:trending:"+std::to_string(limit); ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,limit,cacheKey](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kCheapDailyCap, "cheap");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){auto hr=HttpResponse::newHttpResponse();hr->setBody(*c);::utils::markJson(hr);hr->addHeader("X-Cache","HIT");return hr;}auto r=db->execSqlSync("SELECT p.category,COUNT(*) AS c FROM products p LEFT JOIN analytics_events e ON e.product_id=p.id AND e.event_at >= NOW() - interval '7 days' WHERE p.is_deleted=false AND p.is_visible=true AND p.moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=p.merchant_id AND m.is_banned) AND p.category<>'' GROUP BY p.category ORDER BY COUNT(e.id) DESC,c DESC,p.category ASC LIMIT $1",static_cast<long long>(limit));::utils::JsonBuilder ab;ab.beginArr();for(auto&x:r)ab.str(x["category"].as<std::string>());ab.endArr();auto resp=::utils::jsonResponse(std::move(ab)); ::utils::LruCache::instance().put(cacheKey,std::string(resp->body()),300); return resp;}catch(...){return err(k503ServiceUnavailable,"trending_failed");}},std::move(cb), std::move(admission));}
void AiController::recommendations(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;} int limit=::utils::asIntClamped((*j).get("limit_per_section",10),10,1,30);std::vector<std::string> interests;if(const auto cats=(*j).get("category_interests");cats.isArray()){for(const auto&v:cats){if(interests.size()>=10)break;std::string s=v.asStringSafe(); if(!s.empty()&&s.size()<=100&&s.find('\'')==std::string::npos&&s.find(',')==std::string::npos) interests.push_back(s);}}::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,limit,interests](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
const auto quota = aiQuotaCheck(uid, kAiDailyCap, "ai");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
auto fillItems=[](const drogon::orm::Result& rows,int lim,const std::string& code,const std::string& label){::utils::JsonBuilder arr;arr.beginArr();int added=0;for(auto&r:rows){if(added>=lim)break;arr.beginObj().strField("product_id",r["id"].as<std::string>()).strField("title",r["title"].as<std::string>()).numField("price",r["price"].as<double>()).strField("currency",r["currency"].as<std::string>()).strField("logo_uri",r["logo_uri"].as<std::string>()).strField("merchant_name",r["merchant_name"].as<std::string>()).strField("category",r["category"].as<std::string>()).numField("confidence_score",0.65f).strField("reason_code",code).strField("reason_label",label).endObj();++added;}arr.endArr();return arr.take();};
::utils::JsonBuilder out;
out.beginObj().strField("user_id",uid).intField("generated_at",nowMs()).key("sections").beginArr();
if(!interests.empty()){
  struct RecRow { std::string id,title,currency,logo,merchant,category; double price; };
  std::vector<RecRow> collected;
  {
      std::string catsJoined;
      for (auto &c : interests) { if (!catsJoined.empty()) catsJoined.push_back(','); catsJoined += c; }
      try {
          auto r = db->execSqlSync("SELECT id,COALESCE(title,'') AS title,COALESCE(price,0) AS price,COALESCE(currency,'MAD') AS currency,COALESCE(logo_uri,'') AS logo_uri,COALESCE(merchant_name,'') AS merchant_name,COALESCE(category,'') AS category,likes,date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category = ANY(string_to_array($1, ',')) ORDER BY date_added DESC,id DESC LIMIT $2", catsJoined, static_cast<long long>(limit));
          for (auto &row : r) {
              collected.push_back(RecRow{row["id"].as<std::string>(), row["title"].as<std::string>(),
                  row["currency"].as<std::string>(), row["logo_uri"].as<std::string>(),
                  row["merchant_name"].as<std::string>(), row["category"].as<std::string>(),
                  row["price"].as<double>()});
          }
      } catch (const std::exception& e) { LOG_WARN << "recommendations interests query failed: " << e.what(); }
  }
  out.beginObj().strField("type","RECOMMENDED_FOR_YOU").strField("title","Ù…Ù‚ØªØ±Ø­ Ù„Ùƒ").strField("subtitle","Ø­Ø³Ø¨ Ø§Ù‡ØªÙ…Ø§Ù…Ø§ØªÙƒ ÙˆØªÙØ§Ø¹Ù„Ùƒ Ø§Ù„Ø£Ø®ÙŠØ±").key("items").beginArr();
  int added=0;
  for (auto &r : collected) { if (added>=limit) break; out.beginObj().strField("product_id",r.id).strField("title",r.title).numField("price",r.price).strField("currency",r.currency).strField("logo_uri",r.logo).strField("merchant_name",r.merchant).strField("category",r.category).numField("confidence_score",0.65f).strField("reason_code","SAME_CATEGORY").strField("reason_label","Ù…Ù† ÙØ¦Ø§Øª ØªÙ‡ØªÙ… Ø¨Ù‡Ø§").endObj(); ++added; }
  out.endArr().endObj();
}
const std::string trendingKey=::utils::LruCache::versionedKey("ai","rec_trending:"+std::to_string(limit));
std::string trendingItemsJson;
bool trendingCached=false;
if(auto cached=::utils::LruCache::instance().getShared(trendingKey)){
    if(const auto parsed=::utils::JsonIn::parse(*cached); parsed && parsed->isArray()){trendingItemsJson=*cached;trendingCached=true;}
}
if(!trendingCached){
    auto rows=db->execSqlSync("SELECT id,COALESCE(title,'') AS title,COALESCE(price,0) AS price,COALESCE(currency,'MAD') AS currency,COALESCE(logo_uri,'') AS logo_uri,COALESCE(merchant_name,'') AS merchant_name,COALESCE(category,'') AS category,likes FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) ORDER BY date_added DESC,id DESC LIMIT $1",static_cast<long long>(limit));
    trendingItemsJson=fillItems(rows,limit,"TRENDING","Ù…Ù†ØªØ¬ Ø±Ø§Ø¦Ø¬");
    ::utils::LruCache::instance().put(trendingKey,trendingItemsJson,120);
}
out.beginObj().strField("type","TRENDING").strField("title","Ø§Ù„Ø£ÙƒØ«Ø± Ø±ÙˆØ§Ø¬Ø§Ù‹").strField("subtitle","Ø§Ø®ØªÙŠØ§Ø±Ø§Øª Ø­Ø³Ø¨ Ø§Ù„ØªÙØ§Ø¹Ù„").strField("algorithm","POPULARITY").key("items").valueless(trendingItemsJson).endObj();
out.endArr().strField("model","heuristic-v1").boolField("authoritative",false).endObj();
return ::utils::jsonResponse(std::move(out));}catch(...){return err(k503ServiceUnavailable,"recommendations_failed");}},std::move(cb), std::move(admission));}
void AiController::analyticsReport(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} std::string type=req->getParameter("type");std::string window="30 days";std::string reportType="WEEKLY";if(type=="DAILY"||type=="daily"){window="1 day";reportType="DAILY";}else if(type=="WEEKLY"||type=="weekly"){window="7 days";reportType="WEEKLY";}else if(type=="MONTHLY"||type=="monthly"){window="30 days";reportType="MONTHLY";}::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,reportType,window](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
auto c=db->execSqlSync("SELECT COUNT(*) AS n,COUNT(*) FILTER (WHERE is_deleted=false) AS active FROM products WHERE merchant_id=$1",uid);
long total=c.empty()?0:c[0]["n"].as<long>(); long active=c.empty()?0:c[0]["active"].as<long>();
auto ev=db->execSqlSync("SELECT COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS views,COALESCE(SUM(CASE WHEN e.event_type='click' THEN 1 ELSE 0 END),0) AS clicks,COALESCE(SUM(CASE WHEN e.event_type='favorite' THEN 1 ELSE 0 END),0) AS favs FROM analytics_events e JOIN products p ON p.id=e.product_id WHERE p.merchant_id=$1 AND e.event_at >= NOW() - $2::interval",uid,window);
long views=ev.empty()?0:ev[0]["views"].as<long>(); long clicks=ev.empty()?0:ev[0]["clicks"].as<long>(); long favs=ev.empty()?0:ev[0]["favs"].as<long>();
double ctr=views>0?static_cast<double>(clicks)/static_cast<double>(views):0.0;
auto cats=db->execSqlSync("SELECT p.category AS cat,COUNT(DISTINCT p.id) AS n,COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS v FROM products p LEFT JOIN analytics_events e ON e.product_id=p.id AND e.event_at >= NOW() - $2::interval WHERE p.merchant_id=$1 AND p.is_deleted=false AND p.category<>'' GROUP BY p.category ORDER BY v DESC,n DESC LIMIT 10",uid,window);
::utils::JsonBuilder bestB, weakB;
bestB.beginArr(); weakB.beginArr();
std::string firstBestName; bool hasBest=false;
for(auto&r:cats){const bool isBest = r["v"].as<long>()>0; auto& dst = isBest?bestB:weakB;
  if(isBest && !hasBest){ firstBestName = r["cat"].as<std::string>(); hasBest=true; }
  dst.beginObj().strField("name",r["cat"].as<std::string>()).intField("product_count",r["n"].as<int>()).intField("total_views",r["v"].as<long long>()).numField("conversion_rate",0.0).numField("avg_product_score",0.0).strField("trend",(r["v"].as<long>()>0?"up":"stable")).endObj();}
bestB.endArr(); weakB.endArr();
::utils::JsonBuilder insB;
insB.beginArr();
if(total==0){insB.beginObj().strField("type","EMPTY_CATALOG").strField("title","Ø§Ø¨Ø¯Ø£ Ø¨Ø¥Ø¶Ø§ÙØ© Ù…Ù†ØªØ¬Ø§Øª").strField("description","Ù„Ø§ ØªÙˆØ¬Ø¯ Ù…Ù†ØªØ¬Ø§Øª Ø¨Ø¹Ø¯ â€” Ø£Ø¶Ù Ù…Ù†ØªØ¬Ùƒ Ø§Ù„Ø£ÙˆÙ„ Ù„Ø¨Ø¯Ø¡ Ø§Ù„Ø¨ÙŠØ¹").strField("impact","high").boolField("action_required",true).endObj();}
else if(views==0){insB.beginObj().strField("type","NO_TRAFFIC").strField("title","Ù…Ù†ØªØ¬Ø§Øª Ø¨Ù„Ø§ Ù…Ø´Ø§Ù‡Ø¯Ø§Øª").strField("description","Ø´Ø§Ø±Ùƒ Ù…Ù†ØªØ¬Ø§ØªÙƒ Ù„Ø¬Ù„Ø¨ Ø£ÙˆÙ„ Ø§Ù„Ù…Ø´Ø§Ù‡Ø¯Ø§Øª").strField("impact","medium").boolField("action_required",true).endObj();}
else if(hasBest){insB.beginObj().strField("type","TOP_CATEGORY").strField("title","Ø£ÙØ¶Ù„ ÙØ¦Ø©: "+firstBestName).strField("description","Ø±ÙƒØ² Ø¹Ù„Ù‰ Ù‡Ø°Ù‡ Ø§Ù„ÙØ¦Ø© Ù„Ø²ÙŠØ§Ø¯Ø© Ø§Ù„Ù…Ø¨ÙŠØ¹Ø§Øª").strField("impact","medium").boolField("action_required",false).endObj();}
insB.endArr();
double health=0.0;
if(total>0){ health+=30.0*static_cast<double>(active)/static_cast<double>(total); health+=std::min(40.0,static_cast<double>(views)); if(clicks>0) health+=15.0; if(favs>0) health+=15.0; }
::utils::JsonBuilder o;
o.beginObj().strField("report_type",reportType).strField("report_window",window).intField("generated_at",nowMs())
 .intField("total_products",static_cast<int>(total)).intField("active_products",static_cast<int>(active)).intField("inactive_products",static_cast<int>(total-active)).intField("abandoned_products",0)
 .intField("total_views",static_cast<long long>(views)).intField("total_clicks",static_cast<long long>(clicks)).intField("total_favorites",static_cast<long long>(favs))
 .numField("avg_ctr",ctr).numField("conversion_rate",0.0).numField("daily_growth_rate",0.0).numField("weekly_growth_rate",0.0).numField("monthly_growth_rate",0.0)
 .rawField("best_categories",bestB.str()).rawField("weak_categories",weakB.str()).rawField("insights",insB.str())
 .numField("health_score",static_cast<float>(std::clamp(health,0.0,100.0))).endObj();
return ::utils::jsonResponse(std::move(o));}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb), std::move(admission));}
void AiController::analyticsTrack(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;}auto e=*j;
if(e.get("event_type","").asStringSafe().size()>64||e.get("product_id","").asStringSafe().size()>128||e.get("session_id","").asStringSafe().size()>128||e.get("query","").asStringSafe().size()>200){cb(err(k400BadRequest,"event_too_large"));return;}
::utils::offloadResponse(::utils::WorkerPools::metricsPool(),[uid,e](){
    const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
    auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");
    try{
        std::string evt = e.get("event_type","").asString();
        std::string pid = e.get("product_id","").asString();
        if (evt.empty() || evt.size() > 64) return ::utils::jsonResponseStr("{}");
        if (!pid.empty()) {
            auto visible = db->execSqlSync(
                "SELECT COALESCE(merchant_id::text,'') AS merchant_id FROM products WHERE id=$1 AND is_deleted=false "
                "AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)", pid);
            if (visible.empty()) return ::utils::jsonResponseStr("{}");
            std::string evtLower = evt;
            for (auto& c : evtLower) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
            // Self-view inflates the merchant's own funnel: never record it.
            if (evtLower == "view" && visible[0]["merchant_id"].as<std::string>() == uid)
                return ::utils::jsonResponseStr("{}");
            // Dedupe (user, product, type) within a 1h window: feed refreshes
            // and client retries re-emit the same view/click many times.
            const std::string dedupeKey = "analytics:dedupe:" + uid + ":" + pid + ":" + evtLower;
            long long dc = 0;
            const bool counted = ::utils::RedisCache::instance().incrWithTtl(dedupeKey, 3600, dc)
                              || ::utils::RedisCache::instance().incrLocalWithTtl(dedupeKey, 3600, dc);
            if (counted && dc > 1) return ::utils::jsonResponseStr("{}");
        }
        db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,NOW())",drogon::utils::getUuid(),evt,pid,uid,e.get("query","").asString(),::utils::asIntClamped(e.get("results_count",0),0,0,1000000),e.get("session_id","").asString());
        return ::utils::jsonResponseStr("{}");
    }catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb), std::move(admission));}
void AiController::priceRange(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy}; if(!tryAdmit(cb, admission)) return; const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;}std::string cat=(*j).get("category","").asStringSafe(); if(cat.size()>100){cb(err(k400BadRequest,"invalid_category"));return;} const std::string cacheKey="ai:price_range:"+cat; ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,cat,cacheKey](){auto db=dbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kTrackDailyCap, "track");
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){auto hr=HttpResponse::newHttpResponse();hr->setBody(*c);::utils::markJson(hr);hr->addHeader("X-Cache","HIT");return hr;}auto r=db->execSqlSync("SELECT MIN(price) AS min_price,MAX(price) AS max_price,AVG(price) AS avg_price FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category=$1 AND price>0",cat);double mn=0,mx=0,av=0;if(!r.empty()){if(!r[0]["min_price"].isNull())mn=r[0]["min_price"].as<double>();if(!r[0]["max_price"].isNull())mx=r[0]["max_price"].as<double>();if(!r[0]["avg_price"].isNull())av=r[0]["avg_price"].as<double>();}if(av<=0){mn=0;mx=0;av=0;}::utils::JsonBuilder ob;ob.beginObj().strField("price_range",mn>0?(std::to_string(static_cast<int>(mn))+" - "+std::to_string(static_cast<int>(mx))+" MAD"):"ØºÙŠØ± Ù…ØªÙˆÙØ±").strField("advice",av>0?("Ù…ØªÙˆØ³Ø· Ø§Ù„Ø³ÙˆÙ‚ Ø­ÙˆØ§Ù„ÙŠ "+std::to_string(static_cast<int>(av))+" MAD"):"Ø£Ø¯Ø®Ù„ Ù…Ù†ØªØ¬Ø§Øª Ù…Ø´Ø§Ø¨Ù‡Ø© Ø£ÙˆÙ„Ø§Ù‹ Ù„Ù„Ø­ØµÙˆÙ„ Ø¹Ù„Ù‰ ØªÙ‚Ø¯ÙŠØ± Ø£Ø¯Ù‚").strField("model","heuristic-v1").boolField("authoritative",false).endObj();auto resp=::utils::jsonResponse(std::move(ob)); if(av>0){::utils::LruCache::instance().put(cacheKey,std::string(resp->body()),300);} return resp;}catch(...){return err(k503ServiceUnavailable,"price_range_failed");}},std::move(cb), std::move(admission));}
