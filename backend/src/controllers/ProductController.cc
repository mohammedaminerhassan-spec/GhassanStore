#include "ProductController.h"
#include <json/json.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"

extern std::shared_ptr<drogon::orm::DbClient> g_db;

void ProductController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    if (page < 1) page = 1;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    int offset = (page-1)*limit;
    std::string merchantId = req->getParameter("merchant_id");
    if (merchantId.empty()) merchantId = req->getParameter("merchantId");
    std::string category = req->getParameter("category");
    std::string search = req->getParameter("search");
    // LRU cache key — خفيف، يخفف DB 80% عند 100K
    std::string cacheKey = "products:"+merchantId+":"+category+":"+search+":"+std::to_string(page)+":"+std::to_string(limit);
    if (auto cached = ::utils::LruCache::instance().get(cacheKey)) {
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(*cached);
        resp->addHeader("Content-Type","application/json");
        resp->addHeader("X-Cache","HIT");
        resp->addHeader("Cache-Control","public, max-age=10");
        cb(resp); return;
    }
    // Try Redis L2
    std::string redisVal;
    if (::utils::RedisCache::instance().get(cacheKey, redisVal)) {
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(redisVal);
        resp->addHeader("Content-Type","application/json");
        resp->addHeader("X-Cache","HIT-REDIS");
        ::utils::LruCache::instance().put(cacheKey, redisVal, 10);
        cb(resp); return;
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto buildArr = [&](const drogon::orm::Result &res) {
            Json::Value arr(Json::arrayValue);
            for (auto &row : res) {
                if (row["id"].isNull()) continue;
                Json::Value pp;
                pp["id"]=row["id"].as<std::string>();
                pp["title"]= row["title"].isNull() ? "" : row["title"].as<std::string>();
                if (!row["description"].isNull()) pp["description"]=row["description"].as<std::string>();
                pp["price"]= row["price"].isNull() ? 0 : row["price"].as<double>();
                pp["currency"]= row["currency"].isNull() ? "MAD" : row["currency"].as<std::string>();
                if (!row["category"].isNull()) pp["category"]=row["category"].as<std::string>();
                if (!row["merchant_id"].isNull()) pp["merchant_id"]=row["merchant_id"].as<std::string>();
                if (!row["merchant_name"].isNull()) pp["merchant_name"]=row["merchant_name"].as<std::string>();
                pp["quantity"]= row["quantity"].isNull() ? 0 : row["quantity"].as<int>();
                pp["likes"]= row["likes"].isNull() ? 0 : row["likes"].as<int>();
                pp["rating"]= row["rating"].isNull() ? 4.8 : row["rating"].as<double>();
                if (!row["logo_uri"].isNull()) pp["logo_uri"]=row["logo_uri"].as<std::string>();
                if (!row["images_uris"].isNull()) pp["images_uris"]=row["images_uris"].as<std::string>();
                if (!row["date_added"].isNull()) pp["date_added"]=Json::Value::Int64(row["date_added"].as<long long>());
                if (!row["latitude"].isNull()) pp["latitude"]=row["latitude"].as<double>();
                if (!row["longitude"].isNull()) pp["longitude"]=row["longitude"].as<double>();
                arr.append(std::move(pp));
            }
            return arr;
        };
        Json::Value arr(Json::arrayValue);
        if (!merchantId.empty()) {
            auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added,latitude,longitude FROM products WHERE is_deleted=false AND merchant_id=$1 ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset), merchantId);
            arr = buildArr(res);
        } else if (!category.empty()) {
            auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added,latitude,longitude FROM products WHERE is_deleted=false AND category=$1 ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset), category);
            arr = buildArr(res);
        } else if (!search.empty()) {
            std::string pat = "%" + search + "%";
            auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added,latitude,longitude FROM products WHERE is_deleted=false AND (title ILIKE $1 OR description ILIKE $1) ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset), pat);
            arr = buildArr(res);
        } else {
            auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added,latitude,longitude FROM products WHERE is_deleted=false ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset));
            arr = buildArr(res);
        }

        // للتوافق مع Android الحالي نرجع array مباشرة (List<ProductSyncDto>).
        auto resp = HttpResponse::newHttpJsonResponse(arr);
        resp->addHeader("Cache-Control", "public, max-age=10");
        resp->addHeader("X-Total-Count", std::to_string(arr.size()));
        resp->addHeader("X-Page", std::to_string(page));
        resp->addHeader("X-Cache","MISS");
        // store in cache
        std::string body = Json::writeString(Json::StreamWriterBuilder(), arr);
        // Json::writeString with builder gives compact if builder indentation empty — use cached body
        ::utils::LruCache::instance().put(cacheKey, body, 10);
        ::utils::RedisCache::instance().set(cacheKey, body, 10);
        cb(resp);
    } catch (const std::exception& e) {
        LOG_ERROR << "Product list error: " << e.what();
        Json::Value err; err["error"]="internal"; err["detail"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P0 Fix: require JWT + enforce ownership
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) { extern std::shared_ptr<::utils::JwtUtil> g_jwt; uid = g_jwt->verifyAccessToken(auth.substr(7)); }
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string id = (*j).get("id","").asString();
    if (id.empty()) id = drogon::utils::getUuid();
    std::string title = (*j).get("title","").asString();
    if (title.empty() || title.size() > 200) { Json::Value e; e["error"]="invalid title"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string category = (*j).get("category","").asString();
    double price = (*j).get("price",0).asDouble();
    if (price < 0 || price > 1000000) price = 0;
    std::string merchant_id = (*j).get("merchant_id","").asString();
    if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
    // enforce ownership: merchant_id must match token uid (or allow if empty then set to uid)
    if (merchant_id.empty()) merchant_id = uid;
    if (merchant_id != uid) { Json::Value e; e["error"]="forbidden: merchant mismatch"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
    std::string merchant_name = (*j).get("merchant_name","").asString();
    if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
    if (merchant_name.empty()) merchant_name = merchant_id;
    std::string description = (*j).get("description","").asString();
    if (description.size() > 5000) description = description.substr(0,5000);
    std::string logo_uri = (*j).get("logo_uri","").asString();
    if (logo_uri.empty()) logo_uri = (*j).get("logoUri","").asString();
    std::string images_uris = (*j).get("images_uris","").asString();
    if (images_uris.empty()) images_uris = (*j).get("imagesUris","").asString();
    int quantity = (*j).get("quantity",0).asInt();
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto chk = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1", merchant_id);
        if (chk.empty()) { Json::Value e; e["error"]="merchant not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        db->execSqlSync("INSERT INTO products (id,title,description,category,price,merchant_id,merchant_name,quantity,currency,logo_uri,images_uris) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,'MAD',$9,$10) ON CONFLICT (id) DO NOTHING",
                        id, title, description, category, price, merchant_id, merchant_name, quantity, logo_uri, images_uris);
        Json::Value out; out["id"]=id; out["message"]="created";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::getOne(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added FROM products WHERE id=$1", id);
        if (res.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        auto row = res[0];
        Json::Value p;
        p["id"]=row["id"].as<std::string>();
        if (!row["title"].isNull()) p["title"]=row["title"].as<std::string>();
        if (!row["description"].isNull()) p["description"]=row["description"].as<std::string>();
        if (!row["category"].isNull()) p["category"]=row["category"].as<std::string>();
        if (!row["price"].isNull()) p["price"]=row["price"].as<double>();
        if (!row["merchant_id"].isNull()) p["merchant_id"]=row["merchant_id"].as<std::string>();
        if (!row["merchant_name"].isNull()) p["merchant_name"]=row["merchant_name"].as<std::string>();
        cb(HttpResponse::newHttpJsonResponse(p));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) { extern std::shared_ptr<::utils::JwtUtil> g_jwt; uid = g_jwt->verifyAccessToken(auth.substr(7)); }
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto chk = db->execSqlSync("SELECT merchant_id FROM products WHERE id=$1", id);
        if (chk.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["merchant_id"].as<std::string>() != uid) { Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return; }
        db->execSqlSync("UPDATE products SET is_deleted=true WHERE id=$1", id);
        Json::Value out; out["message"]="deleted";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}