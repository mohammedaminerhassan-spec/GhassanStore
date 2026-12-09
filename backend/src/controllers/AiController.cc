#include "AiController.h"
#include "../utils/Cache.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/JsonIn.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <mutex>
#include <set>
#include <iterator>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#include "../utils/JsonWrite.h"
#include "../utils/FastJson.h"
namespace {
using namespace drogon;
std::string userId(const HttpRequestPtr& req) {
    const auto a=req->getHeader("Authorization");
    if(!g_jwt || a.rfind("Bearer ",0)!=0) return {};
    const std::string t=a.substr(7);
    if(t.empty()||t.size()>8192) return {};
    return g_jwt->verifyAccessToken(t);
}
HttpResponsePtr err(HttpStatusCode code,const char* msg){ Json::Value e; e["error"]=msg; auto r=::utils::jsonResponse(e); r->setStatusCode(code); return r; }
long long nowMs(){ return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count(); }
float clamp01(double x){ return static_cast<float>(std::clamp(x,0.0,1.0)); }
std::string escapeLike(const std::string& s){ return ::utils::escapeLike(s); }
drogon::orm::DbClientPtr dbClient(){
    if(g_db) return g_db;
    try{ return drogon::app().getDbClient(); }catch(...){ return nullptr; }
}
class AiQuota {
public:
    bool allow(const std::string& userId, int cap) {
        if (userId.empty()) return false;
        const long day = std::chrono::duration_cast<std::chrono::hours>(
            std::chrono::system_clock::now().time_since_epoch()).count() / 24;
        std::lock_guard<std::mutex> lk(mtx_);
        if (counts_.size() >= 50000) {
            for (auto it = counts_.begin(); it != counts_.end();) {
                if (it->second.day != day) it = counts_.erase(it);
                else ++it;
            }
            if (counts_.size() >= 50000)
                counts_.erase(counts_.begin(),
                              std::next(counts_.begin(),
                                        static_cast<long>(counts_.size() / 4)));
        }
        auto& e = counts_[userId];
        if (e.day != day) { e.day = day; e.n = 0; }
        if (e.n >= cap) return false;
        ++e.n;
        return true;
    }
private:
    std::mutex mtx_;
    struct Entry { long day{-1}; int n{0}; };
    std::unordered_map<std::string, Entry> counts_;
};
// Result of a quota probe. The check itself performs a blocking Redis
// round-trip, so it must never run on a Drogon I/O thread.
enum class QuotaResult { Allowed, Exceeded, NoUser, Suspended };
QuotaResult aiQuotaCheck(const std::string& uid, int cap) {
    if (uid.empty()) return QuotaResult::NoUser;
    if (!::utils::callerActive(uid)) return QuotaResult::Suspended;
    if (::utils::RedisCache::instance().isAvailable()) {
        const long day = std::chrono::duration_cast<std::chrono::hours>(
            std::chrono::system_clock::now().time_since_epoch()).count() / 24;
        const std::string rkey = "ai:quota:" + std::to_string(day) + ":" + uid;
        long long current = 0;
        if (::utils::RedisCache::instance().incrWithTtl(rkey, 86400, current)) {
            return current > cap ? QuotaResult::Exceeded : QuotaResult::Allowed;
        }
    }
    static AiQuota quota;
    return quota.allow(uid, cap) ? QuotaResult::Allowed : QuotaResult::Exceeded;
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
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}
    auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    const auto body=*j; const std::string productId=body.get("product_id","").asString();
    const std::string title=body.get("title","").asString(); const std::string desc=body.get("description","").asString();
    const std::string category=body.get("category","").asString(); const double price=body.get("price",0).asDouble();
    bool arrayHasImages = false;
    if (body.isMember("image_uris") && body["image_uris"].isArray())
        arrayHasImages = !body["image_uris"].empty();
    else if (body.isMember("image_uris") && body["image_uris"].isString())
        arrayHasImages = !body["image_uris"].asString().empty();
    if (productId.size()>128 || title.size()>200 || desc.size()>5000 || category.size()>100 || price<0) { cb(err(k400BadRequest,"invalid_product_analysis")); return; }
    const bool hasImages = arrayHasImages || body.get("logo_uri","").asString().size()>0;
    // The quota probe talks to Redis, which is a blocking network round-trip:
    // it must run on a worker thread, never on a Drogon I/O thread.
    ::utils::offloadCallback(::utils::WorkerPools::readPool(), [uid,productId,title,desc,category,price,hasImages](auto&& done){
        try{
            const auto quota = aiQuotaCheck(uid, kAiDailyCap);
            if (quota == QuotaResult::Suspended) { done(::utils::accountSuspendedResponse()); return; }
            if (quota == QuotaResult::Exceeded) {
                done(err(k429TooManyRequests,"ai_quota_exceeded")); return;
            }
            double market=price;
            auto db=g_db?g_db:drogon::app().getDbClient();
            if(db && !category.empty()){
                auto r=db->execSqlSync("SELECT AVG(price) AS avg_price FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category=$1 AND price>0",category);
                if(!r.empty()&&!r[0]["avg_price"].isNull()) market=r[0]["avg_price"].as<double>();
            }
            const float titleScore=clamp01(static_cast<double>(title.size())/30.0);
            const float descScore=clamp01(static_cast<double>(desc.size())/200.0);
            const float imgScore=hasImages?0.8f:0.0f;
            const float completeness=(titleScore+descScore+imgScore)/3.0f;
            Json::Value out; out["product_id"]=productId; out["overall_score"]=completeness*100.f; out["confidence_score"]=completeness;
            out["completeness_score"]=completeness; out["image_score"]=imgScore; out["title_score"]=titleScore; out["description_score"]=descScore; out["category_accuracy"]=category.empty()?0.0:0.8;
            out["is_blurry"]=false; out["appears_fake"]=false; out["is_duplicate"]=false; out["price_is_realistic"]=(price>0 && market>0 && std::abs(price-market)<=market*0.5);
            out["estimated_market_value"]=market; out["suggestions"]=Json::Value(Json::arrayValue); out["warnings"]=Json::Value(Json::arrayValue); out["improvements"]=Json::Value(Json::arrayValue);
            if(title.size()<10) out["suggestions"].append("حسّن عنوان المنتج وأضف معلومات واضحة");
            if(desc.size()<80) out["suggestions"].append("أضف وصفاً أكثر تفصيلاً");
            if(!hasImages) out["suggestions"].append("أضف صورة واضحة للمنتج");
            if(price<=0) out["warnings"].append("السعر غير صالح");
            out["ready_to_publish"]=(titleScore>=0.3f && descScore>=0.3f && hasImages && price>0); out["timestamp"]=Json::Int64(nowMs());
            out["model"]="heuristic-v1"; out["authoritative"]=false; out["availability"]="heuristic";
            done(::utils::jsonResponse(out));
        }catch(...){done(err(k503ServiceUnavailable,"ai_analysis_failed"));}
    },std::move(cb));
}
void AiController::productScore(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb,std::string id){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(id.empty()||id.size()>128){cb(err(k400BadRequest,"invalid_id"));return;}
    const std::string cacheKey="ai:product_score:"+id;
    ::utils::offloadResponse(::utils::WorkerPools::readPool(),[id,uid,cacheKey](){
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        auto db=g_db?g_db:drogon::app().getDbClient();
        if(!db) return err(k503ServiceUnavailable,"database_unavailable");
        // GSA-013 FIX: authorisation must be decided BEFORE the cache is read.
        // A cheap 3-column PK lookup keeps the cache useful without leaking a
        // hidden/pending product's score to non-owners for the whole TTL.
        auto auth=db->execSqlSync("SELECT merchant_id,is_visible,moderation_status FROM products WHERE id=$1 AND is_deleted=false",id);
        if(auth.empty()) return err(k404NotFound,"not_found");
        const bool isOwner = (auth[0]["merchant_id"].as<std::string>() == uid);
        const bool isVisible = !auth[0]["is_visible"].isNull() && auth[0]["is_visible"].as<bool>();
        const std::string modStatus = auth[0]["moderation_status"].as<std::string>();
        if (!isOwner && (!isVisible || modStatus != "approved")) {
            return err(k403Forbidden, "forbidden");
        }
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){ auto r=HttpResponse::newHttpResponse(); r->setBody(*c); ::utils::markJson(r); r->addHeader("X-Cache","HIT"); return r; }
        auto r=db->execSqlSync("SELECT title,description,logo_uri,price,category,merchant_id,is_visible,moderation_status FROM products WHERE id=$1 AND is_deleted=false",id);
        if(r.empty()) return err(k404NotFound,"not_found");
        bool img=!r[0]["logo_uri"].as<std::string>().empty();
        double score=(std::min<size_t>(r[0]["title"].as<std::string>().size(),30)/30.0)*30+(std::min<size_t>(r[0]["description"].as<std::string>().size(),200)/200.0)*40+(img?20:0)+(r[0]["price"].as<double>()>0?10:0);
        Json::Value o;o["score"]=score/100.0f; o["overall_score"]=score; o["model"]="heuristic-v1"; o["authoritative"]=false;
        auto resp=::utils::jsonResponse(o);
        if (isOwner || (isVisible && modStatus == "approved")) {
            ::utils::LruCache::instance().put(cacheKey, std::string(resp->body()), 300);
        }
        return resp;
    },std::move(cb));
}
void AiController::rankedFeed(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    int page=::utils::asIntClamped((*j).get("page",Json::Value()),0,0,100000), size=::utils::asIntClamped((*j).get("page_size",Json::Value()),20,1,50);
    std::vector<std::string> cand;
    for (auto &v : (*j).get("product_ids",Json::Value(Json::arrayValue))) {
        if(!v.isString()) continue;
        const std::string s = v.asString();
        if (validToken(s,128) && cand.size() < 200) cand.push_back(s);
    }
    // Page cap applies to BOTH branches: with candidate ids the OFFSET
    // reached page*size up to 5,000,000 (expensive deep-offset scan).
    if (page > kRankedMaxPage) { cb(err(k400BadRequest, "page_too_deep")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),[uid,page,size,cand](auto&& done){ try{
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) { done(::utils::accountSuspendedResponse()); return; }
        if (quota == QuotaResult::Exceeded) { done(err(k429TooManyRequests,"ai_quota_exceeded")); return; }
        auto db=dbClient(); if(!db){done(err(k503ServiceUnavailable,"database_unavailable"));return;}
        Json::Value out; out["section"]="ranked"; out["page"]=page; out["items"]=Json::Value(Json::arrayValue);
        drogon::orm::Result rows{nullptr};
        if (cand.empty()) {
            rows=db->execSqlSync(
                "SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) "
                "ORDER BY likes DESC,rating DESC,date_added DESC LIMIT $1 OFFSET $2",
                static_cast<long long>(size + 1), static_cast<long long>(page) * size);
        } else {
            std::string joined; for(size_t i=0;i<cand.size();++i){ if(i) joined.push_back(','); joined+=cand[i]; }
            rows=db->execSqlSync(
                "SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) "
                "AND id = ANY(string_to_array($1, ',')) "
                "ORDER BY likes DESC,rating DESC,date_added DESC LIMIT $2 OFFSET $3", joined,
                static_cast<long long>(size + 1), static_cast<long long>(page) * size);
        }
        const bool hasMore = rows.size() > static_cast<size_t>(size);
        const size_t n = std::min<size_t>(rows.size(), static_cast<size_t>(size));
        int pos=0;
        for(size_t i=0;i<n;++i){
            auto r=rows[i]; Json::Value x;
            x["product_id"]=r["id"].as<std::string>();
            x["rank_position"]=++pos+page*size;
            const float engagement=clamp01(r["likes"].as<int>()/1000.0);
            const float fresh=clamp01((nowMs()-r["date_added"].as<long long>())<7LL*86400000?1:0.4);
            x["final_score"]=0.6f*engagement+0.4f*fresh;
            x["image_quality_score"]=0.5f; x["ctr_score"]=0.5f; x["engagement_score"]=engagement;
            x["freshness_score"]=fresh; x["seller_rep_score"]=clamp01(r["rating"].as<double>()/5.0);
            x["user_affinity_score"]=0.5f; x["is_promoted"]=false; x["is_flagged"]=false; x["feed_section"]="ranked";
            out["items"].append(x);
        }
        out["total"]=static_cast<int>(rows.size());
        out["has_next_page"]=hasMore;
        out["model"]="heuristic-v1"; out["authoritative"]=false;
        done(::utils::jsonResponse(out));
    }catch(...){done(err(k503ServiceUnavailable,"ranking_failed"));}},std::move(cb));
}
void AiController::rankingSignal(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req); if(!j){cb(err(k400BadRequest,"invalid_json"));return;} auto ev=*j;
    if(ev.get("signal_type","").asString().size()>64||ev.get("product_id","").asString().size()>128||ev.get("session_id","").asString().size()>128||ev.get("query","").asString().size()>200){cb(err(k400BadRequest,"signal_too_large"));return;}
    ::utils::offloadResponse(::utils::WorkerPools::metricsPool(),[uid,ev](){
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,NOW())",drogon::utils::getUuid(),ev.get("signal_type","signal").asString(),ev.get("product_id","").asString(),uid,ev.get("query","").asString(),::utils::asIntClamped(ev.get("results_count",Json::Value()),0,0,1000000),ev.get("session_id","").asString());return ::utils::jsonResponse(Json::Value(Json::objectValue));}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));
}
void AiController::search(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;} std::string q=(*j).get("query","").asString(); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int page=::utils::asIntClamped((*j).get("page",Json::Value()),0,0,10000),size=::utils::asIntClamped((*j).get("page_size",Json::Value()),20,1,50);std::string cat=(*j).get("category","").asString();double minp=(*j).get("min_price",-1).asDouble(),maxp=(*j).get("max_price",-1).asDouble();
    std::string cursor=(*j).get("cursor","").asString(); bool hasCursor=false; long long cursorDate=0; std::string cursorId;
    if(!cursor.empty()){ const std::string dec=::utils::JwtUtil::base64UrlDecode(cursor); const auto sep=dec.find(':'); if(sep==std::string::npos){cb(err(k400BadRequest,"invalid_cursor"));return;} try{cursorDate=std::stoll(dec.substr(0,sep));cursorId=dec.substr(sep+1);hasCursor=!cursorId.empty();}catch(...){cb(err(k400BadRequest,"invalid_cursor"));return;}}
    const int fetch=size+1;
    ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,q,page,size,cat,minp,maxp,hasCursor,cursorDate,cursorId,fetch](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
        const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        std::string sql="SELECT id,title,description,category,price,currency,logo_uri,merchant_name,date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND ($1='' OR search_vector @@ plainto_tsquery('simple', $1)) AND ($2='' OR category=$2) AND ($3<0 OR price>=$3) AND ($4<0 OR price<=$4) AND ($5::boolean=false OR date_added < $6 OR (date_added=$6 AND id < $7)) ORDER BY date_added DESC,id DESC LIMIT "+std::to_string(fetch);
        auto rows=db->execSqlSync(sql,q,cat,minp,maxp,hasCursor,cursorDate,cursorId);
        const bool hasMore=rows.size()>static_cast<size_t>(size);Json::Value o;o["query"]=q;o["corrected_query"]=q;o["detected_language"]="MIXED";o["page"]=page;o["page_size"]=size;o["has_next_page"]=hasMore;o["results"]=Json::Value(Json::arrayValue);for(size_t i=0;i<rows.size()&&i<static_cast<size_t>(size);++i){auto r=rows[i];Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["description"]=r["description"].as<std::string>();x["category"]=r["category"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();float s=q.empty()?0.1f:(r["title"].as<std::string>().find(q)!=std::string::npos?1.f:0.5f);x["relevance_score"]=s;x["ranking_score"]=s;x["matched_tokens"]=Json::Value(Json::arrayValue);o["results"].append(x);}o["total_results"]=static_cast<int>(o["results"].size());std::string nextCursor; if(hasMore&&!o["results"].empty()){auto last=rows[static_cast<size_t>(size)-1]; nextCursor=::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>())+":"+last["id"].as<std::string>());}o["suggestions"]=Json::Value(Json::arrayValue);o["related_searches"]=Json::Value(Json::arrayValue);o["search_duration_ms"]=0;auto resp=::utils::jsonResponse(o); if(!nextCursor.empty()) resp->addHeader("X-Next-Cursor",nextCursor); return resp;}catch(...){return err(k503ServiceUnavailable,"search_failed");}},std::move(cb));
}
void AiController::autocomplete(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} std::string q=req->getParameter("q"); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int limit=std::clamp(req->getParameter("limit").empty()?5:std::atoi(req->getParameter("limit").c_str()),1,10);::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,q,limit](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kCheapDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        auto r=db->execSqlSync("SELECT title,COUNT(*) AS c FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND title ILIKE $1 ESCAPE '!' GROUP BY title ORDER BY c DESC LIMIT $2","%"+escapeLike(q)+"%",static_cast<long long>(limit));Json::Value a(Json::arrayValue);for(auto&x:r){Json::Value s;s["text"]=x["title"].as<std::string>();s["type"]="AUTOCOMPLETE";s["score"]=0.8f;s["product_count"]=x["c"].as<int>();a.append(s);}return ::utils::jsonResponse(a);}catch(...){return err(k503ServiceUnavailable,"autocomplete_failed");}},std::move(cb));}
void AiController::trending(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} int limit=std::clamp(req->getParameter("limit").empty()?10:std::atoi(req->getParameter("limit").c_str()),1,20); const std::string cacheKey="ai:trending:"+std::to_string(limit); ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,limit,cacheKey](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kCheapDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){auto hr=HttpResponse::newHttpResponse();hr->setBody(*c);::utils::markJson(hr);hr->addHeader("X-Cache","HIT");return hr;}auto r=db->execSqlSync("SELECT category,COUNT(*) AS c FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category<>'' GROUP BY category ORDER BY c DESC LIMIT $1",static_cast<long long>(limit));Json::Value a(Json::arrayValue);for(auto&x:r)a.append(x["category"].as<std::string>());auto resp=::utils::jsonResponse(a); ::utils::LruCache::instance().put(cacheKey,std::string(resp->body()),300); return resp;}catch(...){return err(k503ServiceUnavailable,"trending_failed");}},std::move(cb));}
void AiController::recommendations(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;} int limit=::utils::asIntClamped((*j).get("limit_per_section",Json::Value()),10,1,30);std::vector<std::string> interests;for(auto&v:(*j).get("category_interests",Json::Value(Json::arrayValue))){std::string s=v.asString(); if(!s.empty()&&s.size()<=100&&s.find('\'')==std::string::npos&&s.find(',')==std::string::npos&&interests.size()<10) interests.push_back(s);}::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,limit,interests](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
const auto quota = aiQuotaCheck(uid, kAiDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
auto fillItems=[](const drogon::orm::Result& rows,int lim,const std::string& code,const std::string& label){Json::Value arr(Json::arrayValue);int added=0;for(auto&r:rows){if(added>=lim)break;Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();x["category"]=r["category"].as<std::string>();x["confidence_score"]=0.65f;x["reason_code"]=code;x["reason_label"]=label;arr.append(x);++added;}return arr;};
Json::Value out;out["user_id"]=uid;out["generated_at"]=Json::Int64(nowMs());out["sections"]=Json::Value(Json::arrayValue);
if(!interests.empty()){
  Json::Value collected(Json::arrayValue);
  {
      std::string catsJoined;
      for (auto &c : interests) { if (!catsJoined.empty()) catsJoined.push_back(','); catsJoined += c; }
      try {
          auto r = db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes,date_added FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category = ANY(string_to_array($1, ',')) ORDER BY likes DESC,date_added DESC LIMIT 100", catsJoined);
          for (auto &row : r) {
              Json::Value x; x["id"]=row["id"].as<std::string>(); x["title"]=row["title"].as<std::string>();
              x["price"]=row["price"].as<double>(); x["currency"]=row["currency"].as<std::string>();
              x["logo_uri"]=row["logo_uri"].as<std::string>(); x["merchant_name"]=row["merchant_name"].as<std::string>();
              x["category"]=row["category"].as<std::string>(); x["likes"]=row["likes"].as<int>();
              try { x["date_added"]=Json::Int64(row["date_added"].as<long long>()); } catch (...) { x["date_added"]=Json::Int64(0); }
              collected.append(x);
          }
      } catch (...) { }
  }
  Json::Value sec(Json::objectValue);sec["type"]="RECOMMENDED_FOR_YOU";sec["title"]="مقترح لك";sec["subtitle"]="حسب اهتماماتك وتفاعلك الأخير";sec["items"]=Json::Value(Json::arrayValue);
  Json::Value items(Json::arrayValue); int added=0;
  for (auto &r : collected) { if (added>=limit) break; Json::Value x; x["product_id"]=r["id"].asString(); x["title"]=r["title"].asString(); x["price"]=r["price"].asDouble(); x["currency"]=r["currency"].asString(); x["logo_uri"]=r["logo_uri"].asString(); x["merchant_name"]=r["merchant_name"].asString(); x["category"]=r["category"].asString(); x["confidence_score"]=0.65f; x["reason_code"]="SAME_CATEGORY"; x["reason_label"]="من فئات تهتم بها"; items.append(x); ++added; }
  sec["items"]=items; out["sections"].append(sec);
}
const std::string trendingKey=::utils::LruCache::versionedKey("ai","rec_trending:"+std::to_string(limit));
Json::Value trendingItems(Json::arrayValue);
bool trendingCached=false;
if(auto cached=::utils::LruCache::instance().getShared(trendingKey)){
    Json::Value parsed;
    if(::utils::parseFast(*cached,parsed)&&parsed.isArray()){trendingItems=std::move(parsed);trendingCached=true;}
}
if(!trendingCached){
    auto rows=db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) ORDER BY likes DESC,date_added DESC LIMIT $1",static_cast<long long>(limit));
    trendingItems=fillItems(rows,limit,"TRENDING","منتج رائج");
    ::utils::LruCache::instance().put(trendingKey,::utils::jsonString(trendingItems),120);
}
Json::Value sec(Json::objectValue);sec["type"]="TRENDING";sec["title"]="الأكثر رواجاً";sec["subtitle"]="اختيارات حسب التفاعل";sec["algorithm"]="POPULARITY";sec["items"]=std::move(trendingItems);out["sections"].append(sec);out["model"]="heuristic-v1";out["authoritative"]=false;return ::utils::jsonResponse(out);}catch(...){return err(k503ServiceUnavailable,"recommendations_failed");}},std::move(cb));}
void AiController::visionAnalyze(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} // The endpoint is disabled on this build: reject before parsing the body so a multi-megabyte base64 payload is never materialised.
if(req->body().size()>12u*1024u*1024u){cb(err(k413RequestEntityTooLarge,"image_too_large"));return;} if(req->body().find("image_base64")==std::string::npos){cb(err(k400BadRequest,"image_required"));return;} Json::Value vo;vo["error"]="vision_unavailable";vo["availability"]="disabled";vo["authoritative"]=false;vo["model"]="none";vo["message"]="vision analysis is not available on this server";auto vr=::utils::jsonResponse(vo);vr->setStatusCode(k503ServiceUnavailable);vr->addHeader("Retry-After","300");cb(vr);}
void AiController::analyticsReport(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} std::string type=req->getParameter("type");std::string window="30 days";if(type=="DAILY"||type=="daily")window="1 day";else if(type=="WEEKLY"||type=="weekly")window="7 days";else if(type=="MONTHLY"||type=="monthly")window="30 days";::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,type,window](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
auto c=db->execSqlSync("SELECT COUNT(*) AS n,COUNT(*) FILTER (WHERE is_deleted=false) AS active FROM products WHERE merchant_id=$1",uid);
long total=c.empty()?0:c[0]["n"].as<long>(); long active=c.empty()?0:c[0]["active"].as<long>();
auto ev=db->execSqlSync("SELECT COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS views,COALESCE(SUM(CASE WHEN e.event_type='click' THEN 1 ELSE 0 END),0) AS clicks,COALESCE(SUM(CASE WHEN e.event_type='favorite' THEN 1 ELSE 0 END),0) AS favs FROM analytics_events e JOIN products p ON p.id=e.product_id WHERE p.merchant_id=$1 AND e.event_at >= NOW() - $2::interval",uid,window);
long views=ev.empty()?0:ev[0]["views"].as<long>(); long clicks=ev.empty()?0:ev[0]["clicks"].as<long>(); long favs=ev.empty()?0:ev[0]["favs"].as<long>();
double ctr=views>0?static_cast<double>(clicks)/static_cast<double>(views):0.0;
auto cats=db->execSqlSync("SELECT p.category AS cat,COUNT(DISTINCT p.id) AS n,COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS v FROM products p LEFT JOIN analytics_events e ON e.product_id=p.id AND e.event_at >= NOW() - $2::interval WHERE p.merchant_id=$1 AND p.is_deleted=false AND p.category<>'' GROUP BY p.category ORDER BY v DESC,n DESC LIMIT 10",uid,window);
Json::Value best(Json::arrayValue), weak(Json::arrayValue);
for(auto&r:cats){Json::Value x;x["name"]=r["cat"].as<std::string>();x["product_count"]=r["n"].as<int>();x["total_views"]=Json::Int64(r["v"].as<long long>());x["conversion_rate"]=0.0;x["avg_product_score"]=0.0;x["trend"]=(r["v"].as<long>()>0?"up":"stable");(r["v"].as<long>()>0?best:weak).append(x);}
Json::Value ins(Json::arrayValue);
if(total==0){Json::Value i;i["type"]="EMPTY_CATALOG";i["title"]="ابدأ بإضافة منتجات";i["description"]="لا توجد منتجات بعد — أضف منتجك الأول لبدء البيع";i["impact"]="high";i["action_required"]=true;ins.append(i);}
else if(views==0){Json::Value i;i["type"]="NO_TRAFFIC";i["title"]="منتجات بلا مشاهدات";i["description"]="شارك منتجاتك لجلب أول المشاهدات";i["impact"]="medium";i["action_required"]=true;ins.append(i);}
else if(!best.empty()){Json::Value i;i["type"]="TOP_CATEGORY";i["title"]="أفضل فئة: "+best[0]["name"].asString();i["description"]="ركز على هذه الفئة لزيادة المبيعات";i["impact"]="medium";i["action_required"]=false;ins.append(i);}
double health=0.0;
if(total>0){ health+=30.0*static_cast<double>(active)/static_cast<double>(total); health+=std::min(40.0,static_cast<double>(views)); if(clicks>0) health+=15.0; if(favs>0) health+=15.0; }
Json::Value o;o["report_type"]=type.empty()?"WEEKLY":type;o["report_window"]=window;o["generated_at"]=Json::Int64(nowMs());o["total_products"]=static_cast<int>(total);o["active_products"]=static_cast<int>(active);o["inactive_products"]=static_cast<int>(total-active);o["abandoned_products"]=0;o["total_views"]=Json::Int64(views);o["total_clicks"]=Json::Int64(clicks);o["total_favorites"]=Json::Int64(favs);o["avg_ctr"]=ctr;o["conversion_rate"]=0.0;o["daily_growth_rate"]=0.0;o["weekly_growth_rate"]=0.0;o["monthly_growth_rate"]=0.0;o["best_categories"]=best;o["weak_categories"]=weak;o["insights"]=ins;o["health_score"]=static_cast<float>(std::clamp(health,0.0,100.0));return ::utils::jsonResponse(o);}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));}
void AiController::analyticsTrack(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;}auto e=*j;
if(e.get("event_type","").asString().size()>64||e.get("product_id","").asString().size()>128||e.get("session_id","").asString().size()>128||e.get("query","").asString().size()>200){cb(err(k400BadRequest,"event_too_large"));return;}
::utils::offloadResponse(::utils::WorkerPools::metricsPool(),[uid,e](){
    const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
    auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");
    try{
        std::string evt = e.get("event_type","").asString();
        std::string pid = e.get("product_id","").asString();
        if (evt.empty() || evt.size() > 64) return ::utils::jsonResponse(Json::Value(Json::objectValue));
        if (!pid.empty()) {
            auto visible = db->execSqlSync(
                "SELECT 1 FROM products WHERE id=$1 AND is_deleted=false "
                "AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)", pid);
            if (visible.empty()) return ::utils::jsonResponse(Json::Value(Json::objectValue));
        }
        db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,NOW())",drogon::utils::getUuid(),evt,pid,uid,e.get("query","").asString(),::utils::asIntClamped(e.get("results_count",Json::Value()),0,0,1000000),e.get("session_id","").asString());
        return ::utils::jsonResponse(Json::Value(Json::objectValue));
    }catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));}
void AiController::priceRange(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=::utils::JsonIn::parseBody(req);if(!j){cb(err(k400BadRequest,"invalid_json"));return;}std::string cat=(*j).get("category","").asString(); if(cat.size()>100){cb(err(k400BadRequest,"invalid_category"));return;} const std::string cacheKey="ai:price_range:"+cat; ::utils::offloadResponse(::utils::WorkerPools::readPool(),[uid,cat,cacheKey](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{const auto quota = aiQuotaCheck(uid, kTrackDailyCap);
        if (quota == QuotaResult::Suspended) return ::utils::accountSuspendedResponse();
        if (quota == QuotaResult::Exceeded) return err(k429TooManyRequests,"ai_quota_exceeded");
        if(auto c=::utils::LruCache::instance().getShared(cacheKey)){auto hr=HttpResponse::newHttpResponse();hr->setBody(*c);::utils::markJson(hr);hr->addHeader("X-Cache","HIT");return hr;}auto r=db->execSqlSync("SELECT MIN(price) AS min_price,MAX(price) AS max_price,AVG(price) AS avg_price FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) AND category=$1 AND price>0",cat);double mn=0,mx=0,av=0;if(!r.empty()){if(!r[0]["min_price"].isNull())mn=r[0]["min_price"].as<double>();if(!r[0]["max_price"].isNull())mx=r[0]["max_price"].as<double>();if(!r[0]["avg_price"].isNull())av=r[0]["avg_price"].as<double>();}if(av<=0){mn=0;mx=0;av=0;}Json::Value o;o["price_range"]=mn>0?(std::to_string(static_cast<int>(mn))+" - "+std::to_string(static_cast<int>(mx))+" MAD"):"غير متوفر";o["advice"]=av>0?("متوسط السوق حوالي "+std::to_string(static_cast<int>(av))+" MAD"):"أدخل منتجات مشابهة أولاً للحصول على تقدير أدق";o["model"]="heuristic-v1";o["authoritative"]=false;auto resp=::utils::jsonResponse(o); if(av>0){::utils::LruCache::instance().put(cacheKey,std::string(resp->body()),300);} return resp;}catch(...){return err(k503ServiceUnavailable,"price_range_failed");}},std::move(cb));}
