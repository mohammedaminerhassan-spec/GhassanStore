#include "AiController.h"
#include "ChatWsController.h"
#include "../utils/Cache.h"
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../services/GeminiService.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <mutex>
#include <set>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace {
using namespace drogon;
std::string userId(const HttpRequestPtr& req) {
    const auto a=req->getHeader("Authorization");
    if(!g_jwt || a.rfind("Bearer ",0)!=0) return {};
    const std::string t=a.substr(7);
    if(t.empty()||t.size()>8192) return {};
    return g_jwt->verifyAccessToken(t);
}
HttpResponsePtr err(HttpStatusCode code,const char* msg){ Json::Value e; e["error"]=msg; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(code); return r; }
long long nowMs(){ return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count(); }
float clamp01(double x){ return static_cast<float>(std::clamp(x,0.0,1.0)); }

std::string escapeLike(const std::string& s){ std::string o; o.reserve(s.size()); for(char c:s){ if(c=='%'||c=='_'||c=='\\') o.push_back('\\'); o.push_back(c);} return o; }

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
        if (counts_.size() > 50000) counts_.clear();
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

bool aiQuotaAllow(const std::string& uid, int cap, std::function<void(const HttpResponsePtr&)>& cb) {
    static AiQuota quota;
    if (quota.allow(uid, cap)) return true;
    cb(err(k429TooManyRequests, "ai_quota_exceeded"));
    return false;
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
constexpr int kVisionDailyCap = 20;
}

void AiController::productAnalyze(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}
    auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    const auto body=*j; const std::string productId=body.get("product_id","").asString();
    const std::string title=body.get("title","").asString(); const std::string desc=body.get("description","").asString();
    const std::string category=body.get("category","").asString(); const double price=body.get("price",0).asDouble();

    bool arrayHasImages = false;
    if (body.isMember("image_uris") && body["image_uris"].isArray())
        arrayHasImages = !body["image_uris"].empty();
    else if (body.isMember("image_uris") && body["image_uris"].isString())
        arrayHasImages = !body["image_uris"].asString().empty();
    if (productId.size()>128 || title.size()>200 || desc.size()>5000 || category.size()>100 || price<0) { cb(err(k400BadRequest,"invalid_product_analysis")); return; }
    if (!aiQuotaAllow(uid, kAiDailyCap, cb)) return;
    const bool hasImages = arrayHasImages || body.get("logo_uri","").asString().size()>0;
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(), [productId,title,desc,category,price,hasImages](auto&& done){
        try{
            double market=price;
            auto db=g_db?g_db:drogon::app().getDbClient();
            if(db && !category.empty()){
                auto r=db->execSqlSync("SELECT AVG(price) AS avg_price FROM products WHERE is_deleted=false AND category=$1 AND price>0",category);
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
            Json::Value imp; imp["type"]="description"; imp["priority"]="HIGH"; imp["description"]="أكمل البيانات لتحسين قابلية الاكتشاف"; imp["action_label"]="تحسين"; if(title.size()<10 || desc.size()<80 || !hasImages) out["improvements"].append(imp);
            out["ready_to_publish"]=(titleScore>=0.3f && descScore>=0.3f && hasImages && price>0); out["timestamp"]=Json::Int64(nowMs());
            out["model"]="heuristic-v1"; out["authoritative"]=false; out["availability"]="heuristic";
            done(HttpResponse::newHttpJsonResponse(out));
        }catch(...){done(err(k503ServiceUnavailable,"ai_analysis_failed"));}
    },std::move(cb));
}

void AiController::productScore(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb,std::string id){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(id.empty()||id.size()>128){cb(err(k400BadRequest,"invalid_id"));return;}
    if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return;
    const std::string cacheKey="ai:product_score:"+id;
    if(auto c=::utils::LruCache::instance().getShared(cacheKey)){ auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[id,cacheKey](){ auto db=g_db?g_db:drogon::app().getDbClient(); if(!db) return err(k503ServiceUnavailable,"database_unavailable"); auto r=db->execSqlSync("SELECT title,description,logo_uri,price,category FROM products WHERE id=$1 AND is_deleted=false",id); if(r.empty()) return err(k404NotFound,"not_found"); bool img=!r[0]["logo_uri"].as<std::string>().empty(); double score=(std::min<size_t>(r[0]["title"].as<std::string>().size(),30)/30.0)*30+(std::min<size_t>(r[0]["description"].as<std::string>().size(),200)/200.0)*40+(img?20:0)+(r[0]["price"].as<double>()>0?10:0); Json::Value o;o["score"]=score/100.0f; o["overall_score"]=score; o["model"]="heuristic-v1"; o["authoritative"]=false; auto resp=HttpResponse::newHttpJsonResponse(o); thread_local Json::StreamWriterBuilder wb; wb["indentation"]=""; ::utils::LruCache::instance().put(cacheKey,Json::writeString(wb,o),300); return resp;},std::move(cb));
}

void AiController::rankedFeed(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return;
    int page=std::clamp((*j).get("page",0).asInt(),0,100000), size=std::clamp((*j).get("page_size",20).asInt(),1,50);

    std::vector<std::string> cand;
    for (auto &v : (*j).get("product_ids",Json::Value(Json::arrayValue))) {
        if(!v.isString()) continue;
        const std::string s = v.asString();
        if (validToken(s,128) && cand.size() < 200) cand.push_back(s);
    }

    if (cand.empty() && page > kRankedMaxPage) { cb(err(k400BadRequest, "page_too_deep")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),[page,size,cand](auto&& done){ try{
        auto db=dbClient(); if(!db){done(err(k503ServiceUnavailable,"database_unavailable"));return;}
        Json::Value out; out["section"]="ranked"; out["page"]=page; out["items"]=Json::Value(Json::arrayValue);

        drogon::orm::Result rows{nullptr};
        if (cand.empty()) {
            rows=db->execSqlSync(
                "SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false "
                "ORDER BY likes DESC,rating DESC,date_added DESC LIMIT $1 OFFSET $2",
                static_cast<long long>(size + 1), static_cast<long long>(page) * size);
        } else {
            std::string joined; for(size_t i=0;i<cand.size();++i){ if(i) joined.push_back(','); joined+=cand[i]; }
            rows=db->execSqlSync(
                "SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false "
                "AND id = ANY(string_to_array($1, ',')) "
                "ORDER BY likes DESC,rating DESC,date_added DESC", joined);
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
        done(HttpResponse::newHttpJsonResponse(out));
    }catch(...){done(err(k503ServiceUnavailable,"ranking_failed"));}},std::move(cb));
}

void AiController::rankingSignal(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;} auto ev=*j;

    if(ev.get("signal_type","").asString().size()>64||ev.get("product_id","").asString().size()>128||ev.get("session_id","").asString().size()>128||ev.get("query","").asString().size()>200){cb(err(k400BadRequest,"signal_too_large"));return;}
    if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return;
    ::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,ev](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,to_timestamp($8))",drogon::utils::getUuid(),ev.get("signal_type","signal").asString(),ev.get("product_id","").asString(),uid,ev.get("query","").asString(),ev.get("results_count",0).asInt(),ev.get("session_id","").asString(),static_cast<double>(ev.get("timestamp",Json::Int64(nowMs())).asInt64())/1000.0);return HttpResponse::newHttpJsonResponse(Json::Value(Json::objectValue));}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));
}

void AiController::search(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;} std::string q=(*j).get("query","").asString(); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int page=std::clamp((*j).get("page",0).asInt(),0,10000),size=std::clamp((*j).get("page_size",20).asInt(),1,50);std::string cat=(*j).get("category","").asString();double minp=(*j).get("min_price",-1).asDouble(),maxp=(*j).get("max_price",-1).asDouble();
    if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return;

    std::string cursor=(*j).get("cursor","").asString(); bool hasCursor=false; long long cursorDate=0; std::string cursorId;
    if(!cursor.empty()){ const std::string dec=::utils::JwtUtil::base64UrlDecode(cursor); const auto sep=dec.find(':'); if(sep==std::string::npos){cb(err(k400BadRequest,"invalid_cursor"));return;} try{cursorDate=std::stoll(dec.substr(0,sep));cursorId=dec.substr(sep+1);hasCursor=!cursorId.empty();}catch(...){cb(err(k400BadRequest,"invalid_cursor"));return;}}
    const int fetch=size+1;
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[q,page,size,cat,minp,maxp,hasCursor,cursorDate,cursorId,fetch](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
        std::string sql="SELECT id,title,description,category,price,currency,logo_uri,merchant_name,date_added FROM products WHERE is_deleted=false AND ($1='' OR search_vector @@ plainto_tsquery($1)) AND ($2='' OR category=$2) AND ($3<0 OR price>=$3) AND ($4<0 OR price<=$4) AND ($5::boolean=false OR date_added < $6 OR (date_added=$6 AND id < $7)) ORDER BY date_added DESC,id DESC LIMIT "+std::to_string(fetch);
        auto rows=db->execSqlSync(sql,q,cat,minp,maxp,hasCursor,cursorDate,cursorId);
        const bool hasMore=rows.size()>static_cast<size_t>(size);Json::Value o;o["query"]=q;o["corrected_query"]=q;o["detected_language"]="MIXED";o["page"]=page;o["page_size"]=size;o["has_next_page"]=hasMore;o["results"]=Json::Value(Json::arrayValue);for(size_t i=0;i<rows.size()&&i<static_cast<size_t>(size);++i){auto r=rows[i];Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["description"]=r["description"].as<std::string>();x["category"]=r["category"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();float s=q.empty()?0.1f:(r["title"].as<std::string>().find(q)!=std::string::npos?1.f:0.5f);x["relevance_score"]=s;x["ranking_score"]=s;x["matched_tokens"]=Json::Value(Json::arrayValue);o["results"].append(x);}o["total_results"]=static_cast<int>(o["results"].size());std::string nextCursor; if(hasMore&&!o["results"].empty()){auto last=rows[static_cast<size_t>(size)-1]; nextCursor=::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>())+":"+last["id"].as<std::string>());}o["suggestions"]=Json::Value(Json::arrayValue);o["related_searches"]=Json::Value(Json::arrayValue);o["search_duration_ms"]=0;auto resp=HttpResponse::newHttpJsonResponse(o); if(!nextCursor.empty()) resp->addHeader("X-Next-Cursor",nextCursor); return resp;}catch(...){return err(k503ServiceUnavailable,"search_failed");}},std::move(cb));
}

void AiController::autocomplete(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(!aiQuotaAllow(uid,kCheapDailyCap,cb)) return; std::string q=req->getParameter("q"); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int limit=std::clamp(req->getParameter("limit").empty()?5:std::atoi(req->getParameter("limit").c_str()),1,10);::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[q,limit](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT title,COUNT(*) AS c FROM products WHERE is_deleted=false AND title ILIKE $1 ESCAPE '\\' GROUP BY title ORDER BY c DESC LIMIT $2","%"+escapeLike(q)+"%",static_cast<long long>(limit));Json::Value a(Json::arrayValue);for(auto&x:r){Json::Value s;s["text"]=x["title"].as<std::string>();s["type"]="AUTOCOMPLETE";s["score"]=0.8f;s["product_count"]=x["c"].as<int>();a.append(s);}return HttpResponse::newHttpJsonResponse(a);}catch(...){return err(k503ServiceUnavailable,"autocomplete_failed");}},std::move(cb));}

void AiController::trending(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(!aiQuotaAllow(uid,kCheapDailyCap,cb)) return; int limit=std::clamp(req->getParameter("limit").empty()?10:std::atoi(req->getParameter("limit").c_str()),1,20); const std::string cacheKey="ai:trending:"+std::to_string(limit); if(auto c=::utils::LruCache::instance().getShared(cacheKey)){ auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; } ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[limit,cacheKey](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT category,COUNT(*) AS c FROM products WHERE is_deleted=false AND category<>'' GROUP BY category ORDER BY c DESC LIMIT $1",static_cast<long long>(limit));Json::Value a(Json::arrayValue);for(auto&x:r)a.append(x["category"].as<std::string>());auto resp=HttpResponse::newHttpJsonResponse(a); thread_local Json::StreamWriterBuilder twb; twb["indentation"]=""; ::utils::LruCache::instance().put(cacheKey,Json::writeString(twb,a),300); return resp;}catch(...){return err(k503ServiceUnavailable,"trending_failed");}},std::move(cb));}

void AiController::recommendations(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;} if(!aiQuotaAllow(uid,kAiDailyCap,cb)) return; int limit=std::clamp((*j).get("limit_per_section",10).asInt(),1,30);std::vector<std::string> interests;for(auto&v:(*j).get("category_interests",Json::Value(Json::arrayValue))){std::string s=v.asString(); if(!s.empty()&&s.size()<=100&&s.find('\'')==std::string::npos&&s.find(',')==std::string::npos&&interests.size()<10) interests.push_back(s);}::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[uid,limit,interests](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
auto fillItems=[](const drogon::orm::Result& rows,int lim,const std::string& code,const std::string& label){Json::Value arr(Json::arrayValue);int added=0;for(auto&r:rows){if(added>=lim)break;Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();x["category"]=r["category"].as<std::string>();x["confidence_score"]=0.65f;x["reason_code"]=code;x["reason_label"]=label;arr.append(x);++added;}return arr;};
Json::Value out;out["user_id"]=uid;out["generated_at"]=Json::Int64(nowMs());out["sections"]=Json::Value(Json::arrayValue);

if(!interests.empty()){
  Json::Value collected(Json::arrayValue);
  {
      std::string catsJoined;
      for (auto &c : interests) { if (!catsJoined.empty()) catsJoined.push_back(','); catsJoined += c; }
      try {
          auto r = db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes,date_added FROM products WHERE is_deleted=false AND category = ANY(string_to_array($1, ',')) ORDER BY likes DESC,date_added DESC LIMIT 100", catsJoined);
          for (auto &row : r) {
              Json::Value x; x["id"]=row["id"].as<std::string>(); x["title"]=row["title"].as<std::string>();
              x["price"]=row["price"].as<double>(); x["currency"]=row["currency"].as<std::string>();
              x["logo_uri"]=row["logo_uri"].as<std::string>(); x["merchant_name"]=row["merchant_name"].as<std::string>();
              x["category"]=row["category"].as<std::string>(); x["likes"]=row["likes"].as<int>();

              try { x["date_added"]=Json::Int64(row["date_added"].as<long long>()); } catch (...) { x["date_added"]=Json::Int64(0); }
              collected.append(x);
          }
      } catch (...) {  }
  }
  Json::Value sec(Json::objectValue);sec["type"]="RECOMMENDED_FOR_YOU";sec["title"]="مقترح لك";sec["subtitle"]="حسب اهتماماتك";sec["algorithm"]="CONTENT_BASED";

  Json::Value items(Json::arrayValue); int added=0;
  for (auto &r : collected) { if (added>=limit) break; Json::Value x; x["product_id"]=r["id"].asString(); x["title"]=r["title"].asString(); x["price"]=r["price"].asDouble(); x["currency"]=r["currency"].asString(); x["logo_uri"]=r["logo_uri"].asString(); x["merchant_name"]=r["merchant_name"].asString(); x["category"]=r["category"].asString(); x["confidence_score"]=0.65f; x["reason_code"]="SAME_CATEGORY"; x["reason_label"]="من فئات تهتم بها"; items.append(x); ++added; }
  sec["items"]=items; out["sections"].append(sec);
}
auto rows=db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes FROM products WHERE is_deleted=false ORDER BY likes DESC,date_added DESC LIMIT 100");Json::Value sec(Json::objectValue);sec["type"]="TRENDING";sec["title"]="الأكثر رواجاً";sec["subtitle"]="اختيارات حسب التفاعل";sec["algorithm"]="POPULARITY";sec["items"]=fillItems(rows,limit,"TRENDING","منتج رائج");out["sections"].append(sec);out["model"]="heuristic-v1";out["authoritative"]=false;return HttpResponse::newHttpJsonResponse(out);}catch(...){return err(k503ServiceUnavailable,"recommendations_failed");}},std::move(cb));}

void AiController::visionAnalyze(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(!aiQuotaAllow(uid,kVisionDailyCap,cb)) return; auto j=req->getJsonObject();if(!j||(*j).get("image_base64","").asString().empty()){cb(err(k400BadRequest,"image_required"));return;}const auto b64=(*j).get("image_base64","").asString();if(b64.size()>12*1024*1024){cb(err(k413RequestEntityTooLarge,"image_too_large"));return;}::utils::offloadCallback(::utils::WorkerPools::aiPool(),[](auto&& done){Json::Value o;o["image_score"]=0.6f;o["is_blurry"]=false;o["blur_score"]=0.4f;o["lighting_score"]=0.6f;o["background_score"]=0.6f;o["visibility_score"]=0.8f;o["angle_score"]=0.6f;o["is_cropped"]=false;o["appears_fake"]=false;o["fake_confidence"]=0.0f;o["resolution_width"]=0;o["resolution_height"]=0;o["resolution_quality"]="UNKNOWN";o["issues"]=Json::Value(Json::arrayValue);o["model"]="heuristic-stub-v1";o["note"]="vision model unavailable — heuristic placeholder, do not use for moderation decisions";o["authoritative"]=false;o["availability"]="disabled";done(HttpResponse::newHttpJsonResponse(o));},std::move(cb));}

void AiController::analyticsReport(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return; std::string type=req->getParameter("type");::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,type](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
auto c=db->execSqlSync("SELECT COUNT(*) AS n,COUNT(*) FILTER (WHERE is_deleted=false) AS active FROM products WHERE merchant_id=$1",uid);
long total=c.empty()?0:c[0]["n"].as<long>(); long active=c.empty()?0:c[0]["active"].as<long>();

auto ev=db->execSqlSync("SELECT COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS views,COALESCE(SUM(CASE WHEN e.event_type='click' THEN 1 ELSE 0 END),0) AS clicks,COALESCE(SUM(CASE WHEN e.event_type='favorite' THEN 1 ELSE 0 END),0) AS favs FROM analytics_events e JOIN products p ON p.id=e.product_id WHERE p.merchant_id=$1",uid);
long views=ev.empty()?0:ev[0]["views"].as<long>(); long clicks=ev.empty()?0:ev[0]["clicks"].as<long>(); long favs=ev.empty()?0:ev[0]["favs"].as<long>();
double ctr=views>0?static_cast<double>(clicks)/static_cast<double>(views):0.0;
auto cats=db->execSqlSync("SELECT p.category AS cat,COUNT(DISTINCT p.id) AS n,COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS v FROM products p LEFT JOIN analytics_events e ON e.product_id=p.id WHERE p.merchant_id=$1 AND p.is_deleted=false AND p.category<>'' GROUP BY p.category ORDER BY v DESC,n DESC LIMIT 10",uid);
Json::Value best(Json::arrayValue), weak(Json::arrayValue);

for(auto&r:cats){Json::Value x;x["name"]=r["cat"].as<std::string>();x["product_count"]=r["n"].as<int>();x["total_views"]=Json::Int64(r["v"].as<long long>());x["conversion_rate"]=0.0;x["avg_product_score"]=0.0;x["trend"]=(r["v"].as<long>()>0?"up":"stable");(r["v"].as<long>()>0?best:weak).append(x);}
Json::Value ins(Json::arrayValue);
if(total==0){Json::Value i;i["type"]="EMPTY_CATALOG";i["title"]="ابدأ بإضافة منتجات";i["description"]="لا توجد منتجات بعد — أضف منتجك الأول لبدء البيع";i["impact"]="high";i["action_required"]=true;ins.append(i);}
else if(views==0){Json::Value i;i["type"]="NO_TRAFFIC";i["title"]="منتجات بلا مشاهدات";i["description"]="شارك منتجاتك لجلب أول المشاهدات";i["impact"]="medium";i["action_required"]=true;ins.append(i);}
else if(!best.empty()){Json::Value i;i["type"]="TOP_CATEGORY";i["title"]="أفضل فئة: "+best[0]["name"].asString();i["description"]="ركز على هذه الفئة لزيادة المبيعات";i["impact"]="medium";i["action_required"]=false;ins.append(i);}

double health=0.0;
if(total>0){ health+=30.0*static_cast<double>(active)/static_cast<double>(total); health+=std::min(40.0,static_cast<double>(views)); if(clicks>0) health+=15.0; if(favs>0) health+=15.0; }
Json::Value o;o["report_type"]=type.empty()?"WEEKLY":type;o["generated_at"]=Json::Int64(nowMs());o["total_products"]=static_cast<int>(total);o["active_products"]=static_cast<int>(active);o["inactive_products"]=static_cast<int>(total-active);o["abandoned_products"]=0;o["total_views"]=Json::Int64(views);o["total_clicks"]=Json::Int64(clicks);o["total_favorites"]=Json::Int64(favs);o["avg_ctr"]=ctr;o["conversion_rate"]=0.0;o["daily_growth_rate"]=0.0;o["weekly_growth_rate"]=0.0;o["monthly_growth_rate"]=0.0;o["best_categories"]=best;o["weak_categories"]=weak;o["insights"]=ins;o["health_score"]=static_cast<float>(std::clamp(health,0.0,100.0));return HttpResponse::newHttpJsonResponse(o);}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));}

void AiController::analyticsTrack(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;}auto e=*j;
if(e.get("event_type","").asString().size()>64||e.get("product_id","").asString().size()>128||e.get("session_id","").asString().size()>128||e.get("query","").asString().size()>200){cb(err(k400BadRequest,"event_too_large"));return;}
if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return;
::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,e](){
    auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");
    try{
        db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,lower($2),NULLIF($3,''),$4,$5,$6,$7,to_timestamp($8))",drogon::utils::getUuid(),e.get("event_type","").asString(),e.get("product_id","").asString(),uid,e.get("query","").asString(),e.get("results_count",0).asInt(),e.get("session_id","").asString(),e.get("timestamp",Json::Int64(nowMs())).asInt64()/1000.0);

        try {
            std::string evt = e.get("event_type","").asString();
            std::string pid = e.get("product_id","").asString();

            std::string owner = uid;
            if (!pid.empty()) {
                try { auto r = db->execSqlSync("SELECT merchant_id FROM products WHERE id=$1", pid); if (!r.empty()) owner = r[0]["merchant_id"].as<std::string>(); } catch (...) {}
            }
            Json::Value live; live["type"]="LIVE_EVENT"; live["event"]=evt; live["product_id"]=pid; live["count_increment"]=1;
            ChatWsController::sendToUser(owner, live);
            if (owner != uid) ChatWsController::sendToUser(uid, live);
        } catch (...) {}
        return HttpResponse::newHttpResponse();
    }catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));}

void AiController::priceRange(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(!aiQuotaAllow(uid,kTrackDailyCap,cb)) return; auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;}std::string cat=(*j).get("category","").asString(); if(cat.size()>100){cb(err(k400BadRequest,"invalid_category"));return;} const std::string cacheKey="ai:price_range:"+cat; if(auto c=::utils::LruCache::instance().getShared(cacheKey)){ auto r=HttpResponse::newHttpResponse(); r->setBody(*c); r->addHeader("Content-Type","application/json"); r->addHeader("X-Cache","HIT"); cb(r); return; } ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[cat,cacheKey](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT MIN(price) AS min_price,MAX(price) AS max_price,AVG(price) AS avg_price FROM products WHERE is_deleted=false AND category=$1 AND price>0",cat);double mn=0,mx=0,av=0;if(!r.empty()){if(!r[0]["min_price"].isNull())mn=r[0]["min_price"].as<double>();if(!r[0]["max_price"].isNull())mx=r[0]["max_price"].as<double>();if(!r[0]["avg_price"].isNull())av=r[0]["avg_price"].as<double>();}if(av<=0){mn=0;mx=0;av=0;}Json::Value o;o["price_range"]=mn>0?(std::to_string(static_cast<int>(mn))+" - "+std::to_string(static_cast<int>(mx))+" MAD"):"غير متوفر";o["advice"]=av>0?("متوسط السوق حوالي "+std::to_string(static_cast<int>(av))+" MAD"):"أدخل منتجات مشابهة أولاً للحصول على تقدير أدق";o["model"]="heuristic-v1";o["authoritative"]=false;auto resp=HttpResponse::newHttpJsonResponse(o); thread_local Json::StreamWriterBuilder pwb; pwb["indentation"]=""; ::utils::LruCache::instance().put(cacheKey,Json::writeString(pwb,o),300); return resp;}catch(...){return err(k503ServiceUnavailable,"price_range_failed");}},std::move(cb));}

void AiController::salesCoachChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const auto uid = userId(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    auto j = req->getJsonObject();
    if (!j) { cb(err(k400BadRequest, "invalid_json")); return; }
    const auto body = *j;

    const std::string merchant_name  = body.get("merchant_name", "التاجر").asString();
    const std::string message        = body.get("message", "").asString();
    const int products_count         = std::clamp(body.get("products_count", 0).asInt(), 0, 1000000);
    const int reels_count            = std::clamp(body.get("reels_count", 0).asInt(), 0, 1000000);
    const int followers_count        = std::clamp(body.get("followers_count", 0).asInt(), 0, 100000000);
    const int total_views            = std::clamp(body.get("total_views", 0).asInt(), 0, 2000000000);
    const int total_likes            = std::clamp(body.get("total_likes", 0).asInt(), 0, 2000000000);

    if (message.empty() || message.size() > 2000 || merchant_name.size() > 200) {
        cb(err(k400BadRequest, "message_invalid"));
        return;
    }
    if (!aiQuotaAllow(uid, kAiDailyCap, cb)) return;

    ::utils::offloadCallback(::utils::WorkerPools::aiPool(), [=](auto&& done) {
        try {
            if (g_gemini) {
                const std::string replyText = g_gemini->chatSalesCoach(
                    merchant_name, products_count, reels_count, message, "[]");
                static const std::string kFallbackSentinel = "\u0639\u0630\u0631\u0627\u064b";
                const bool geminiOk = !replyText.empty() &&
                    replyText.find(kFallbackSentinel) == std::string::npos;
                if (geminiOk) {
                    Json::Value out;
                    out["reply"]           = replyText;
                    out["is_business_plan"] = (message.find("\u062e\u0637\u0629") != std::string::npos ||
                                              message.find("plan") != std::string::npos ||
                                              message.find("\u0627\u0633\u062a\u0631\u0627\u062a\u064a\u062c\u064a\u0629") != std::string::npos);
                    done(HttpResponse::newHttpJsonResponse(out));
                    return;
                }
            }

            std::string reply;
            bool is_plan = false;

            const std::string msg_lower = [&]{ std::string s=message; for(auto& c:s) c=tolower(c); return s; }();

            if (msg_lower.find("مبيعات") != std::string::npos || msg_lower.find("بيع") != std::string::npos) {
                reply = "مرحباً " + merchant_name + "! 🎯\n\n**نصائح لزيادة مبيعاتك:**\n\n"
                        "1️⃣ **صور احترافية**: المنتجات ذات الصور العالية الجودة تُباع بنسبة 40% أكثر\n"
                        "2️⃣ **أسعار تنافسية**: قارن بأسعار السوق واعرض عروض ترويجية أسبوعية\n"
                        "3️⃣ **ريلزات جذابة**: " + std::to_string(reels_count) + " ريلز عندك — حاول تنشر 3 في الأسبوع\n"
                        "4️⃣ **وصف تفصيلي**: أضف مواصفات المنتج، الحجم، الألوان المتاحة\n"
                        "5️⃣ **تفاعل مع العملاء**: رد على التعليقات خلال ساعة لبناء الثقة\n\n"
                        "💡 **نصيحة الأسبوع**: استخدم الهاشتاقات المغربية مثل #المغرب #تسوق_اون_لاين";
            } else if (msg_lower.find("ريل") != std::string::npos || msg_lower.find("فيديو") != std::string::npos) {
                reply = "مرحباً " + merchant_name + "! 🎬\n\n**نصائح لريلزات ناجحة:**\n\n"
                        "📌 **المدة المثالية**: 15-30 ثانية = أعلى معدل مشاهدة\n"
                        "🎵 **الموسيقى**: استخدم موسيقى رائجة لتضاعف الانتشار\n"
                        "📝 **الوصف**: أول 3 كلمات مهمة جداً — اجعلها تشد الانتباه\n"
                        "🏷️ **الهاشتاقات**: #GhassanStore #المغرب #منتجات_مغربية\n"
                        "⏰ **أفضل وقت للنشر**: 19:00-22:00 و 12:00-14:00\n\n"
                        "لديك " + std::to_string(total_views) + " مشاهدة — أنت على المسار الصحيح! 🚀";
            } else if (msg_lower.find("خطة") != std::string::npos || msg_lower.find("استراتيجية") != std::string::npos || msg_lower.find("plan") != std::string::npos) {
                is_plan = true;
                reply = "# خطة مبيعات غسان ستور - " + merchant_name + " 📋\n\n"
                        "## 📊 الوضع الحالي\n"
                        "- **المنتجات**: " + std::to_string(products_count) + " منتج\n"
                        "- **الريلزات**: " + std::to_string(reels_count) + " ريلز\n"
                        "- **المتابعين**: " + std::to_string(followers_count) + " متابع\n\n"
                        "## 🎯 الأهداف (30 يوماً)\n"
                        "1. **الأسبوع 1**: أضف 5 منتجات جديدة مع صور احترافية\n"
                        "2. **الأسبوع 2**: انشر 3 ريلزات أسبوعياً في أوقات الذروة\n"
                        "3. **الأسبوع 3**: أطلق عرضاً ترويجياً خاصاً بمناسبة عيد\n"
                        "4. **الأسبوع 4**: حلل الإحصاءات وحسّن المنتجات الأقل مبيعاً\n\n"
                        "## 💡 نصائح سريعة\n"
                        "- رُد على العملاء خلال ساعة لبناء الثقة\n"
                        "- استخدم QR Code لتسهيل الوصول لمنتجاتك\n"
                        "- شارك آراء العملاء الراضين في ريلزاتك";
            } else if (msg_lower.find("منتج") != std::string::npos || msg_lower.find("سعر") != std::string::npos) {
                reply = "مرحباً " + merchant_name + "! 🛍️\n\n"
                        "لتحسين منتجاتك البالغة " + std::to_string(products_count) + " منتج:\n\n"
                        "✅ **تسعير ذكي**: ابحث عن متوسط السوق في نفس الفئة\n"
                        "✅ **صور متعددة**: 3-5 صور من زوايا مختلفة تزيد الثقة\n"
                        "✅ **وصف محسّن للبحث**: أضف كلمات مفتاحية يبحث عنها المستخدمون\n"
                        "✅ **الكميات والمقاسات**: وضح المتوفر لتجنب الشكاوى\n\n"
                        "💬 هل تريد نصيحة لمنتج بعينه؟";
            } else {
                reply = "أهلاً " + merchant_name + "! أنا مساعدك الذكي في GhassanStore 🤖\n\n"
                        "يمكنني مساعدتك في:\n"
                        "📦 **تحسين منتجاتك** (" + std::to_string(products_count) + " منتج حالياً)\n"
                        "🎬 **استراتيجية الريلزات** (" + std::to_string(reels_count) + " ريلز)\n"
                        "💰 **زيادة المبيعات والأرباح**\n"
                        "📈 **بناء خطة تسويقية**\n\n"
                        "ما الذي تريد تحسينه اليوم؟";
            }

            Json::Value out;
            out["reply"]            = reply;
            out["is_business_plan"] = is_plan;
            done(HttpResponse::newHttpJsonResponse(out));
        } catch (...) {
            Json::Value out;
            out["reply"]            = "عذراً، حدث خطأ مؤقت. يرجى المحاولة مرة أخرى.";
            out["is_business_plan"] = false;
            done(HttpResponse::newHttpJsonResponse(out));
        }
    }, std::move(cb));
}

