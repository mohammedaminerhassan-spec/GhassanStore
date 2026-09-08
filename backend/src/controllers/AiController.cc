#include "AiController.h"
#include "ChatWsController.h"
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <set>
#include <string>
#include <unordered_set>

// P1 FIX: g_jwt/g_db declared in utils/Globals.h — no per-file re-extern.

namespace {
using namespace drogon;
std::string userId(const HttpRequestPtr& req) {
    const auto a=req->getHeader("Authorization");
    if(!g_jwt || a.rfind("Bearer ",0)!=0) return {};
    return g_jwt->verifyAccessToken(a.substr(7));
}
HttpResponsePtr err(HttpStatusCode code,const char* msg){ Json::Value e; e["error"]=msg; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(code); return r; }
long long nowMs(){ return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count(); }
float clamp01(double x){ return static_cast<float>(std::clamp(x,0.0,1.0)); }
    // P1: escape LIKE wildcards so a user query cannot broaden ILIKE into a
// full-table scan. Backslash is the ESCAPE char in the SQL below.
std::string escapeLike(const std::string& s){ std::string o; o.reserve(s.size()); for(char c:s){ if(c=='%'||c=='_'||c=='\\') o.push_back('\\'); o.push_back(c);} return o; }
// P2: سقف صفحات rankedFeed — OFFSET العميق (page*size حتى 5M صف) مسح DoS على
// criticalPool. المسار المرشح (cand) في الذاكرة ≤200 فلا يتأثر.
constexpr int kRankedMaxPage = 200;
}

#define AI_AUTH_OR_RETURN(req, cb) do { if(userId(req).empty()){ (cb)(err(k401Unauthorized,"unauthorized")); return; } } while(false)

void AiController::productAnalyze(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}
    auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    const auto body=*j; const std::string productId=body.get("product_id","").asString();
    const std::string title=body.get("title","").asString(); const std::string desc=body.get("description","").asString();
    const std::string category=body.get("category","").asString(); const double price=body.get("price",0).asDouble();
    // Root-cause fix: an (even empty) JSON array must not count as "has images".
    // Check actual array size instead of key presence.
    bool arrayHasImages = false;
    if (body.isMember("image_uris") && body["image_uris"].isArray())
        arrayHasImages = !body["image_uris"].empty();
    else if (body.isMember("image_uris") && body["image_uris"].isString())
        arrayHasImages = !body["image_uris"].asString().empty();
    if (productId.size()>128 || title.size()>200 || desc.size()>5000 || category.size()>100 || price<0) { cb(err(k400BadRequest,"invalid_product_analysis")); return; }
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
            Json::Value out; out["product_id"]=productId; out["overall_score"]=completeness*100.f; out["confidence_score"]=0.75f;
            out["completeness_score"]=completeness; out["image_score"]=imgScore; out["title_score"]=titleScore; out["description_score"]=descScore; out["category_accuracy"]=category.empty()?0.0:0.8;
            out["is_blurry"]=false; out["appears_fake"]=false; out["is_duplicate"]=false; out["price_is_realistic"]=(price>0 && market>0 && std::abs(price-market)<=market*0.5);
            out["estimated_market_value"]=market; out["suggestions"]=Json::Value(Json::arrayValue); out["warnings"]=Json::Value(Json::arrayValue); out["improvements"]=Json::Value(Json::arrayValue);
            if(title.size()<10) out["suggestions"].append("حسّن عنوان المنتج وأضف معلومات واضحة");
            if(desc.size()<80) out["suggestions"].append("أضف وصفاً أكثر تفصيلاً");
            if(!hasImages) out["suggestions"].append("أضف صورة واضحة للمنتج");
            if(price<=0) out["warnings"].append("السعر غير صالح");
            Json::Value imp; imp["type"]="description"; imp["priority"]="HIGH"; imp["description"]="أكمل البيانات لتحسين قابلية الاكتشاف"; imp["action_label"]="تحسين"; if(title.size()<10 || desc.size()<80 || !hasImages) out["improvements"].append(imp);
            out["ready_to_publish"]=(titleScore>=0.3f && descScore>=0.3f && hasImages && price>0); out["timestamp"]=Json::Int64(nowMs());
            done(HttpResponse::newHttpJsonResponse(out));
        }catch(...){done(err(k503ServiceUnavailable,"ai_analysis_failed"));}
    },std::move(cb));
}

void AiController::productScore(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb,std::string id){
    if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;} if(id.empty()||id.size()>128){cb(err(k400BadRequest,"invalid_id"));return;}
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[id](){ auto db=g_db?g_db:drogon::app().getDbClient(); if(!db) return err(k503ServiceUnavailable,"database_unavailable"); auto r=db->execSqlSync("SELECT title,description,logo_uri,price,category FROM products WHERE id=$1 AND is_deleted=false",id); if(r.empty()) return err(k404NotFound,"not_found"); bool img=!r[0]["logo_uri"].as<std::string>().empty(); double score=(std::min<size_t>(r[0]["title"].as<std::string>().size(),30)/30.0)*30+(std::min<size_t>(r[0]["description"].as<std::string>().size(),200)/200.0)*40+(img?20:0)+(r[0]["price"].as<double>()>0?10:0); Json::Value o;o["score"]=score/100.0f; o["overall_score"]=score; return HttpResponse::newHttpJsonResponse(o);},std::move(cb));
}

void AiController::rankedFeed(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;}
    int page=std::clamp((*j).get("page",0).asInt(),0,100000), size=std::clamp((*j).get("page_size",20).asInt(),1,50);
    // Root-cause fix: requested candidate ids were collected then ignored —
    // the feed never ranked what the client asked about. Honor them (capped).
    std::vector<std::string> cand;
    for (auto &v : (*j).get("product_ids",Json::Value(Json::arrayValue))) {
        std::string s = v.asString();
        // Bound + injection-safe: the 3+ chunk path interpolates into an
        // ANY(string_to_array(...)) literal, so quotes/backslashes are rejected
        // up front (bound placeholders are used for 1-2 id fast paths).
        if (!s.empty() && s.size() <= 128 && s.find('\'') == std::string::npos && s.find('\\') == std::string::npos && cand.size() < 200) cand.push_back(s);
    }
    // P2: ارفض الصفحات العميقة على مسار SQL-OFFSET (مسح حتى 5M صف يشل
    // criticalPool). مسار المرشحين في الذاكرة (≤200) لا OFFSET فيه فيُعفى.
    if (cand.empty() && page > kRankedMaxPage) { cb(err(k400BadRequest, "page_too_deep")); return; }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),[page,size,cand](auto&& done){ try{ auto db=g_db?g_db:drogon::app().getDbClient(); if(!db){done(err(k503ServiceUnavailable,"database_unavailable"));return;} Json::Value out; out["section"]="ranked"; out["page"]=page; out["items"]=Json::Value(Json::arrayValue);
    std::string sql="SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false";
    if (!cand.empty()) {
        sql += " AND id IN (";
        for (size_t i=0;i<cand.size();++i) { if (i) sql += ","; sql += "$" + std::to_string(i+1); }
        sql += ")";
    }
    sql += " ORDER BY likes DESC,rating DESC,date_added DESC LIMIT " + std::to_string(size) + " OFFSET " + std::to_string(page*size);
    drogon::orm::Result rows{nullptr};
    if (cand.empty()) { rows=db->execSqlSync(sql); }
    else if (cand.size()==1) { rows=db->execSqlSync(sql,cand[0]); }
    else if (cand.size()==2) { rows=db->execSqlSync(sql,cand[0],cand[1]); }
            else {
                // P0 FIX (SQL injection hardening): previously interpolated IDs into
                // `ANY(string_to_array('a,b'))` behind only a quote/backslash filter.
                // Now chunk-bind via placeholders ($1..$N) — no string interpolation at all.
                std::vector<drogon::orm::Row> merged;
                for (size_t off=0; off<cand.size(); off+=100) {
                    size_t n=std::min<size_t>(100,cand.size()-off);
                    std::string csql="SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false AND id IN (";
                    for (size_t i=0;i<n;++i){ if(i) csql+=","; csql+="$"+std::to_string(i+1); }
                    csql += ")";
                    // Dispatch by arity — Drogon overloads require compile-time arg counts,
                    // so build the bound call incrementally for small N and fall back to
                    // per-id parameterized selects for large N (still fully parameterized).
                    if (n==1) { auto r=db->execSqlSync(csql,cand[off]); for(auto&x:r) merged.push_back(x); }
                    else if (n==2) { auto r=db->execSqlSync(csql,cand[off],cand[off+1]); for(auto&x:r) merged.push_back(x); }
                    else {
                        for (size_t i=0;i<n;++i) {
                            try { auto r=db->execSqlSync("SELECT id,likes,rating,date_added FROM products WHERE is_deleted=false AND id=$1", cand[off+i]); for(auto&x:r) merged.push_back(x); }
                            catch (...) { /* skip bad id, keep ranking alive */ }
                        }
                    }
                }
        std::sort(merged.begin(),merged.end(),[](const drogon::orm::Row& a,const drogon::orm::Row& b){
            if(a["likes"].as<int>()!=b["likes"].as<int>()) return a["likes"].as<int>()>b["likes"].as<int>();
            return a["date_added"].as<long long>()>b["date_added"].as<long long>();
        });
        size_t start=std::min<size_t>(static_cast<size_t>(page)*static_cast<size_t>(size),merged.size());
        size_t end=std::min(start+static_cast<size_t>(size),merged.size());
        int pos=0; for(size_t i=start;i<end;++i){auto &r=merged[i];Json::Value x; x["product_id"]=r["id"].as<std::string>(); x["rank_position"]=++pos+page*size; float engagement=clamp01(r["likes"].as<int>()/1000.0); float fresh=clamp01((nowMs()-r["date_added"].as<long long>())<7LL*86400000?1:0.4); x["final_score"]=0.6f*engagement+0.4f*fresh; x["image_quality_score"]=0.5f; x["ctr_score"]=0.5f;x["engagement_score"]=engagement;x["freshness_score"]=fresh;x["seller_rep_score"]=clamp01(r["rating"].as<double>()/5.0);x["user_affinity_score"]=0.5f;x["is_promoted"]=false;x["is_flagged"]=false;x["feed_section"]="ranked";out["items"].append(x);}
        out["total"]=static_cast<int>(merged.size());out["has_next_page"]=end<merged.size();done(HttpResponse::newHttpJsonResponse(out));return;
    }
    int pos=0; for(auto &r:rows){Json::Value x; x["product_id"]=r["id"].as<std::string>(); x["rank_position"]=++pos+page*size; float engagement=clamp01(r["likes"].as<int>()/1000.0); float fresh=clamp01((nowMs()-r["date_added"].as<long long>())<7LL*86400000?1:0.4); x["final_score"]=0.6f*engagement+0.4f*fresh; x["image_quality_score"]=0.5f; x["ctr_score"]=0.5f;x["engagement_score"]=engagement;x["freshness_score"]=fresh;x["seller_rep_score"]=clamp01(r["rating"].as<double>()/5.0);x["user_affinity_score"]=0.5f;x["is_promoted"]=false;x["is_flagged"]=false;x["feed_section"]="ranked";out["items"].append(x);} out["total"]=static_cast<int>(rows.size());out["has_next_page"]=rows.size()==static_cast<size_t>(size);done(HttpResponse::newHttpJsonResponse(out));}catch(...){done(err(k503ServiceUnavailable,"ranking_failed"));}},std::move(cb));
}

void AiController::rankingSignal(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    const auto uid=userId(req); if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject(); if(!j){cb(err(k400BadRequest,"invalid_json"));return;} auto ev=*j;
    // Root-cause fix: unbounded strings reached a TEXT event log on every
    // scroll/click (a 10MB signal_type would bloat the table per event).
    if(ev.get("signal_type","").asString().size()>64||ev.get("product_id","").asString().size()>128||ev.get("session_id","").asString().size()>128||ev.get("query","").asString().size()>200){cb(err(k400BadRequest,"signal_too_large"));return;}
    ::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,ev](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,$2,$3,$4,$5,$6,$7,to_timestamp($8))",drogon::utils::getUuid(),ev.get("signal_type","signal").asString(),ev.get("product_id","").asString(),uid,ev.get("query","").asString(),ev.get("results_count",0).asInt(),ev.get("session_id","").asString(),static_cast<double>(ev.get("timestamp",Json::Int64(nowMs())).asInt64())/1000.0);return HttpResponse::newHttpJsonResponse(Json::Value(Json::objectValue));}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));
}

void AiController::search(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){
    if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;} auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;} std::string q=(*j).get("query","").asString(); if(q.size()>200){cb(err(k400BadRequest,"query_too_long"));return;} int page=std::clamp((*j).get("page",0).asInt(),0,10000),size=std::clamp((*j).get("page_size",20).asInt(),1,50);std::string cat=(*j).get("category","").asString();double minp=(*j).get("min_price",-1).asDouble(),maxp=(*j).get("max_price",-1).asDouble();
    // P1: cursor keyset (date_added,id) like ProductController — replaces OFFSET page*size deep scan. `page` kept as a legacy echo only.
    std::string cursor=(*j).get("cursor","").asString(); bool hasCursor=false; long long cursorDate=0; std::string cursorId;
    if(!cursor.empty()){ const std::string dec=::utils::JwtUtil::base64UrlDecode(cursor); const auto sep=dec.find(':'); if(sep==std::string::npos){cb(err(k400BadRequest,"invalid_cursor"));return;} try{cursorDate=std::stoll(dec.substr(0,sep));cursorId=dec.substr(sep+1);hasCursor=!cursorId.empty();}catch(...){cb(err(k400BadRequest,"invalid_cursor"));return;}}
    const int fetch=size+1;
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[q,page,size,cat,minp,maxp,hasCursor,cursorDate,cursorId,fetch](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{std::string pat="%"+escapeLike(q)+"%"; std::string sql="SELECT id,title,description,category,price,currency,logo_uri,merchant_name,date_added FROM products WHERE is_deleted=false AND ($1='' OR title ILIKE $2 ESCAPE '\\' OR description ILIKE $2 ESCAPE '\\' OR category ILIKE $2 ESCAPE '\\') AND ($3='' OR category=$3) AND ($4<0 OR price>=$4) AND ($5<0 OR price<=$5) AND ($6::boolean=false OR date_added < $7 OR (date_added=$7 AND id < $8)) ORDER BY date_added DESC,id DESC LIMIT "+std::to_string(fetch);auto rows=db->execSqlSync(sql,q,pat,cat,minp,maxp,hasCursor,cursorDate,cursorId);const bool hasMore=rows.size()>static_cast<size_t>(size);Json::Value o;o["query"]=q;o["corrected_query"]=q;o["detected_language"]="MIXED";o["page"]=page;o["page_size"]=size;o["has_next_page"]=hasMore;o["results"]=Json::Value(Json::arrayValue);for(size_t i=0;i<rows.size()&&i<static_cast<size_t>(size);++i){auto r=rows[i];Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["description"]=r["description"].as<std::string>();x["category"]=r["category"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();float s=q.empty()?0.1f:(r["title"].as<std::string>().find(q)!=std::string::npos?1.f:0.5f);x["relevance_score"]=s;x["ranking_score"]=s;x["matched_tokens"]=Json::Value(Json::arrayValue);o["results"].append(x);}o["total_results"]=static_cast<int>(o["results"].size());std::string nextCursor; if(hasMore&&!o["results"].empty()){auto last=rows[static_cast<size_t>(size)-1]; nextCursor=::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>())+":"+last["id"].as<std::string>());}o["suggestions"]=Json::Value(Json::arrayValue);o["related_searches"]=Json::Value(Json::arrayValue);o["search_duration_ms"]=0;auto resp=HttpResponse::newHttpJsonResponse(o); if(!nextCursor.empty()) resp->addHeader("X-Next-Cursor",nextCursor); return resp;}catch(...){return err(k503ServiceUnavailable,"search_failed");}},std::move(cb));
}

void AiController::autocomplete(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;}std::string q=req->getParameter("q");int limit=std::clamp(req->getParameter("limit").empty()?5:std::atoi(req->getParameter("limit").c_str()),1,10);::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[q,limit](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT title,COUNT(*) AS c FROM products WHERE is_deleted=false AND title ILIKE $1 ESCAPE '\\' GROUP BY title ORDER BY c DESC LIMIT "+std::to_string(limit),"%"+escapeLike(q)+"%");Json::Value a(Json::arrayValue);for(auto&x:r){Json::Value s;s["text"]=x["title"].as<std::string>();s["type"]="AUTOCOMPLETE";s["score"]=0.8f;s["product_count"]=x["c"].as<int>();a.append(s);}return HttpResponse::newHttpJsonResponse(a);}catch(...){return err(k503ServiceUnavailable,"autocomplete_failed");}},std::move(cb));}

void AiController::trending(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;}int limit=std::clamp(req->getParameter("limit").empty()?10:std::atoi(req->getParameter("limit").c_str()),1,20);::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[limit](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT category,COUNT(*) AS c FROM products WHERE is_deleted=false AND category<>'' GROUP BY category ORDER BY c DESC LIMIT "+std::to_string(limit));Json::Value a(Json::arrayValue);for(auto&x:r)a.append(x["category"].as<std::string>());return HttpResponse::newHttpJsonResponse(a);}catch(...){return err(k503ServiceUnavailable,"trending_failed");}},std::move(cb));}

void AiController::recommendations(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;}int limit=std::clamp((*j).get("limit_per_section",10).asInt(),1,30);std::vector<std::string> interests;for(auto&v:(*j).get("category_interests",Json::Value(Json::arrayValue))){std::string s=v.asString(); if(!s.empty()&&s.size()<=100&&s.find('\'')==std::string::npos&&interests.size()<10) interests.push_back(s);}::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[uid,limit,interests](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
auto fillItems=[](const drogon::orm::Result& rows,int lim,const std::string& code,const std::string& label){Json::Value arr(Json::arrayValue);int added=0;for(auto&r:rows){if(added>=lim)break;Json::Value x;x["product_id"]=r["id"].as<std::string>();x["title"]=r["title"].as<std::string>();x["price"]=r["price"].as<double>();x["currency"]=r["currency"].as<std::string>();x["logo_uri"]=r["logo_uri"].as<std::string>();x["merchant_name"]=r["merchant_name"].as<std::string>();x["category"]=r["category"].as<std::string>();x["confidence_score"]=0.65f;x["reason_code"]=code;x["reason_label"]=label;arr.append(x);++added;}return arr;};
Json::Value out;out["user_id"]=uid;out["generated_at"]=Json::Int64(nowMs());out["sections"]=Json::Value(Json::arrayValue);
// Root-cause fix: category_interests were parsed then dropped. Emit a
// personalized FOR_YOU section first when interests are present.
// P0 FIX: previously interpolated interests into `IN ('a','b')` with only a
// quote filter — now parameterized per-interest (no string interpolation).
if(!interests.empty()){
  Json::Value collected(Json::arrayValue);
  for (auto &cat : interests) {
      try {
          auto r = db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes,date_added FROM products WHERE is_deleted=false AND category=$1 ORDER BY likes DESC,date_added DESC LIMIT 100", cat);
          for (auto &row : r) {
              Json::Value x; x["id"]=row["id"].as<std::string>(); x["title"]=row["title"].as<std::string>();
              x["price"]=row["price"].as<double>(); x["currency"]=row["currency"].as<std::string>();
              x["logo_uri"]=row["logo_uri"].as<std::string>(); x["merchant_name"]=row["merchant_name"].as<std::string>();
              x["category"]=row["category"].as<std::string>(); x["likes"]=row["likes"].as<int>();
              // P2 FIX: القيمة الحقيقية — التصفير القديم كسر حداثة FOR_YOU.
              try { x["date_added"]=Json::Int64(row["date_added"].as<long long>()); } catch (...) { x["date_added"]=Json::Int64(0); }
              collected.append(x);
          }
      } catch (...) { /* skip bad category, keep recommendations alive */ }
      if (collected.size() >= 100) break;
  }
  Json::Value sec(Json::objectValue);sec["type"]="RECOMMENDED_FOR_YOU";sec["title"]="مقترح لك";sec["subtitle"]="حسب اهتماماتك";sec["algorithm"]="CONTENT_BASED";
  // P0 FIX: fill from collected Json rows (parameterized above) — cap to limit.
  Json::Value items(Json::arrayValue); int added=0;
  for (auto &r : collected) { if (added>=limit) break; Json::Value x; x["product_id"]=r["id"].asString(); x["title"]=r["title"].asString(); x["price"]=r["price"].asDouble(); x["currency"]=r["currency"].asString(); x["logo_uri"]=r["logo_uri"].asString(); x["merchant_name"]=r["merchant_name"].asString(); x["category"]=r["category"].asString(); x["confidence_score"]=0.65f; x["reason_code"]="SAME_CATEGORY"; x["reason_label"]="من فئات تهتم بها"; items.append(x); ++added; }
  sec["items"]=items; out["sections"].append(sec);
}
auto rows=db->execSqlSync("SELECT id,title,price,currency,logo_uri,merchant_name,category,likes FROM products WHERE is_deleted=false ORDER BY likes DESC,date_added DESC LIMIT 100");Json::Value sec(Json::objectValue);sec["type"]="TRENDING";sec["title"]="الأكثر رواجاً";sec["subtitle"]="اختيارات حسب التفاعل";sec["algorithm"]="POPULARITY";sec["items"]=fillItems(rows,limit,"TRENDING","منتج رائج");out["sections"].append(sec);return HttpResponse::newHttpJsonResponse(out);}catch(...){return err(k503ServiceUnavailable,"recommendations_failed");}},std::move(cb));}

void AiController::visionAnalyze(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j||(*j).get("image_base64","").asString().empty()){cb(err(k400BadRequest,"image_required"));return;}const auto b64=(*j).get("image_base64","").asString();if(b64.size()>12*1024*1024){cb(err(k413RequestEntityTooLarge,"image_too_large"));return;}::utils::offloadCallback(::utils::WorkerPools::aiPool(),[](auto&& done){Json::Value o;o["image_score"]=0.6f;o["is_blurry"]=false;o["blur_score"]=0.4f;o["lighting_score"]=0.6f;o["background_score"]=0.6f;o["visibility_score"]=0.8f;o["angle_score"]=0.6f;o["is_cropped"]=false;o["appears_fake"]=false;o["fake_confidence"]=0.0f;o["resolution_width"]=0;o["resolution_height"]=0;o["resolution_quality"]="UNKNOWN";o["issues"]=Json::Value(Json::arrayValue);o["model"]="heuristic-stub-v1";o["note"]="vision model unavailable — heuristic placeholder, do not use for moderation decisions";done(HttpResponse::newHttpJsonResponse(o));},std::move(cb));}

void AiController::analyticsReport(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}std::string type=req->getParameter("type");::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,type](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{
auto c=db->execSqlSync("SELECT COUNT(*) AS n,COUNT(*) FILTER (WHERE is_deleted=false) AS active FROM products WHERE merchant_id=$1",uid);
long total=c.empty()?0:c[0]["n"].as<long>(); long active=c.empty()?0:c[0]["active"].as<long>();
// Root-cause fix: views/clicks/favorites were hardcoded 0. Aggregate the
// merchant's own analytics_events (joined via their products).
auto ev=db->execSqlSync("SELECT COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS views,COALESCE(SUM(CASE WHEN e.event_type='click' THEN 1 ELSE 0 END),0) AS clicks,COALESCE(SUM(CASE WHEN e.event_type='favorite' THEN 1 ELSE 0 END),0) AS favs FROM analytics_events e JOIN products p ON p.id=e.product_id WHERE p.merchant_id=$1",uid);
long views=ev.empty()?0:ev[0]["views"].as<long>(); long clicks=ev.empty()?0:ev[0]["clicks"].as<long>(); long favs=ev.empty()?0:ev[0]["favs"].as<long>();
double ctr=views>0?static_cast<double>(clicks)/static_cast<double>(views):0.0;
auto cats=db->execSqlSync("SELECT p.category AS cat,COUNT(DISTINCT p.id) AS n,COALESCE(SUM(CASE WHEN e.event_type='view' THEN 1 ELSE 0 END),0) AS v FROM products p LEFT JOIN analytics_events e ON e.product_id=p.id WHERE p.merchant_id=$1 AND p.is_deleted=false AND p.category<>'' GROUP BY p.category ORDER BY v DESC,n DESC LIMIT 10",uid);
Json::Value best(Json::arrayValue), weak(Json::arrayValue);
// P0 FIX: Android CategoryInsightDto/MarketInsightDto require `trend`/`type`/`impact`.
// Previously omitted → Moshi JsonDataException on EVERY report → permanent offline fallback.
for(auto&r:cats){Json::Value x;x["name"]=r["cat"].as<std::string>();x["product_count"]=r["n"].as<int>();x["total_views"]=Json::Int64(r["v"].as<long long>());x["conversion_rate"]=0.0;x["avg_product_score"]=0.0;x["trend"]=(r["v"].as<long>()>0?"up":"stable");(r["v"].as<long>()>0?best:weak).append(x);}
Json::Value ins(Json::arrayValue);
if(total==0){Json::Value i;i["type"]="EMPTY_CATALOG";i["title"]="ابدأ بإضافة منتجات";i["description"]="لا توجد منتجات بعد — أضف منتجك الأول لبدء البيع";i["impact"]="high";i["action_required"]=true;ins.append(i);}
else if(views==0){Json::Value i;i["type"]="NO_TRAFFIC";i["title"]="منتجات بلا مشاهدات";i["description"]="شارك منتجاتك لجلب أول المشاهدات";i["impact"]="medium";i["action_required"]=true;ins.append(i);}
else if(!best.empty()){Json::Value i;i["type"]="TOP_CATEGORY";i["title"]="أفضل فئة: "+best[0]["name"].asString();i["description"]="ركز على هذه الفئة لزيادة المبيعات";i["impact"]="medium";i["action_required"]=false;ins.append(i);}
// Health is derived from real inventory+engagement, not a constant.
double health=0.0;
if(total>0){ health+=30.0*static_cast<double>(active)/static_cast<double>(total); health+=std::min(40.0,static_cast<double>(views)); if(clicks>0) health+=15.0; if(favs>0) health+=15.0; }
Json::Value o;o["report_type"]=type.empty()?"WEEKLY":type;o["generated_at"]=Json::Int64(nowMs());o["total_products"]=static_cast<int>(total);o["active_products"]=static_cast<int>(active);o["inactive_products"]=static_cast<int>(total-active);o["abandoned_products"]=0;o["total_views"]=Json::Int64(views);o["total_clicks"]=Json::Int64(clicks);o["total_favorites"]=Json::Int64(favs);o["avg_ctr"]=ctr;o["conversion_rate"]=0.0;o["daily_growth_rate"]=0.0;o["weekly_growth_rate"]=0.0;o["monthly_growth_rate"]=0.0;o["best_categories"]=best;o["weak_categories"]=weak;o["insights"]=ins;o["health_score"]=static_cast<float>(std::clamp(health,0.0,100.0));return HttpResponse::newHttpJsonResponse(o);}catch(...){return err(k503ServiceUnavailable,"analytics_failed");}},std::move(cb));}

void AiController::analyticsTrack(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){const auto uid=userId(req);if(uid.empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;}auto e=*j;
if(e.get("event_type","").asString().size()>64||e.get("product_id","").asString().size()>128||e.get("session_id","").asString().size()>128||e.get("query","").asString().size()>200){cb(err(k400BadRequest,"event_too_large"));return;}
::utils::offloadResponse(::utils::WorkerPools::analyticsPool(),[uid,e](){
    auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");
    try{
        db->execSqlSync("INSERT INTO analytics_events(id,event_type,product_id,user_id,query,results_count,session_id,event_at) VALUES($1,$2,$3,$4,$5,$6,$7,to_timestamp($8))",drogon::utils::getUuid(),e.get("event_type","").asString(),e.get("product_id","").asString(),uid,e.get("query","").asString(),e.get("results_count",0).asInt(),e.get("session_id","").asString(),e.get("timestamp",Json::Int64(nowMs())).asInt64()/1000.0);
        // P0 FIX: previously track was write-only — dashboard WS counters stayed zero.
        // Now broadcast LIVE_EVENT to the merchant's own socket so the dashboard ticks live.
        // Best-effort: never fail the track call if WS is down.
        try {
            std::string evt = e.get("event_type","").asString();
            std::string pid = e.get("product_id","").asString();
            // Notify the OWNER merchant of the product (not just the viewer) when resolvable.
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

void AiController::priceRange(const HttpRequestPtr& req,std::function<void(const HttpResponsePtr&)>&& cb){if(userId(req).empty()){cb(err(k401Unauthorized,"unauthorized"));return;}auto j=req->getJsonObject();if(!j){cb(err(k400BadRequest,"invalid_json"));return;}std::string cat=(*j).get("category","").asString();::utils::offloadResponse(::utils::WorkerPools::criticalPool(),[cat](){auto db=g_db?g_db:drogon::app().getDbClient();if(!db)return err(k503ServiceUnavailable,"database_unavailable");try{auto r=db->execSqlSync("SELECT MIN(price) AS min_price,MAX(price) AS max_price,AVG(price) AS avg_price FROM products WHERE is_deleted=false AND category=$1 AND price>0",cat);double mn=0,mx=0,av=0;if(!r.empty()){if(!r[0]["min_price"].isNull())mn=r[0]["min_price"].as<double>();if(!r[0]["max_price"].isNull())mx=r[0]["max_price"].as<double>();if(!r[0]["avg_price"].isNull())av=r[0]["avg_price"].as<double>();}if(av<=0){mn=0;mx=0;av=0;}Json::Value o;o["price_range"]=mn>0?(std::to_string(static_cast<int>(mn))+" - "+std::to_string(static_cast<int>(mx))+" MAD"):"غير متوفر";o["advice"]=av>0?("متوسط السوق حوالي "+std::to_string(static_cast<int>(av))+" MAD"):"أدخل منتجات مشابهة أولاً للحصول على تقدير أدق";return HttpResponse::newHttpJsonResponse(o);}catch(...){return err(k503ServiceUnavailable,"price_range_failed");}},std::move(cb));}
