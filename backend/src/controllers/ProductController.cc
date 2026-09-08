#include "ProductController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <algorithm>
#include <cmath>
#include <string>
#include <vector>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include <drogon/utils/Utilities.h>
#include "../utils/JwtUtil.h"
using namespace drogon;

// P1 FIX: g_db/g_jwt declared in utils/Globals.h — no per-file re-extern
// (function-local externs below kept for minimal diff).

// P1: escape LIKE wildcards so a user search for "%"/"_" cannot broaden ILIKE
// into a full-table scan. Backslash is the ESCAPE char in the SQL below.
static std::string escapeLike(const std::string& s) {
    std::string o; o.reserve(s.size());
    for (char c : s) { if (c == '%' || c == '_' || c == '\\') o.push_back('\\'); o.push_back(c); }
    return o;
}

void ProductController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->listBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void ProductController::listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Cursor pagination is the primary read path. `page` is accepted only as a
    // legacy client parameter so old clients do not fail parsing the request;
    // there is deliberately no OFFSET query anymore.
    int limit = 50;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    limit = std::clamp(limit, 1, 100);

    std::string merchantId = req->getParameter("merchant_id");
    if (merchantId.empty()) merchantId = req->getParameter("merchantId");
    // P2 FIX: المعرف مطابق — الاقتطاع الصامت قد يطابق كياناً خاطئاً. ارفض.
    // (البحث النصي search يبقى اقتطاعاً: fuzzy لا هوية.)
    if (merchantId.size() > 128) { Json::Value e; e["error"] = "invalid_merchant"; auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string category = req->getParameter("category");
    if (category.size() > 100) { Json::Value e; e["error"] = "invalid_category"; auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string search = req->getParameter("search");
    if (search.size() > 200) search.resize(200); // bound cache key + ILIKE cost

    // Cursor format: base64url("date_added_ms:id"). The pair is used as a
    // deterministic keyset boundary and therefore remains stable while rows
    // are inserted before the user's current position.
    const std::string cursor = req->getParameter("cursor");
    // P2 FIX: حد أحجام الكورسر — بارامتر بلا حد يضخم مفاتيح LRU/Redis.
    if (cursor.size() > 512) {
        Json::Value e; e["error"] = "invalid_cursor";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    bool hasCursor = false;
    long long cursorDate = 0;
    std::string cursorId;
    if (!cursor.empty()) {
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(cursor);
        const auto sep = decoded.find(':');
        if (sep == std::string::npos) {
            Json::Value e; e["error"] = "invalid_cursor";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        try {
            cursorDate = std::stoll(decoded.substr(0, sep));
            cursorId = decoded.substr(sep + 1);
            if (cursorId.size() > 128) {
                Json::Value e; e["error"] = "invalid_cursor";
                auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
            }
            hasCursor = !cursorId.empty();
        } catch (...) {
            Json::Value e; e["error"] = "invalid_cursor";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }

    // Include one sentinel row so we can produce a next cursor without a COUNT.
    const int fetchLimit = std::min(limit + 1, 101);
    // Senior RAM fix: normalize the cache key (trim + lowercase search) so
    // "Chaise", "chaise " and "chaise" share one L1/L2 entry instead of three.
    // The SQL itself stays ILIKE (already case-insensitive), key-only change.
    std::string normSearch = search;
    normSearch.erase(0, normSearch.find_first_not_of(" \t\n\r"));
    normSearch.erase(normSearch.find_last_not_of(" \t\n\r") + 1);
    for (auto &c : normSearch) c = std::tolower((unsigned char)c);
    const std::string rawKey = merchantId + ":" + category + ":" + normSearch + ":" + cursor + ":" + std::to_string(limit);
    const std::string cacheKey = ::utils::LruCache::versionedKey("products", rawKey);
    // P0 FIX: cached envelope is "cursor\nhasMore(0/1)\ntotal\nbody" so HIT keeps pagination headers.
    auto serveCached = [&](const std::string& cached, const char* hitVal) -> bool {
        std::string cursorOut, bodyOut, hasMoreOut = "false", totalOut;
        if (!cached.empty() && cached[0] != '[') {
            size_t p1 = cached.find('\n');
            size_t p2 = p1 == std::string::npos ? std::string::npos : cached.find('\n', p1 + 1);
            size_t p3 = p2 == std::string::npos ? std::string::npos : cached.find('\n', p2 + 1);
            if (p1 != std::string::npos && p2 != std::string::npos && p3 != std::string::npos) {
                cursorOut = cached.substr(0, p1);
                hasMoreOut = cached.substr(p1 + 1, p2 - p1 - 1) == "1" ? "true" : "false";
                totalOut = cached.substr(p2 + 1, p3 - p2 - 1);
                bodyOut = cached.substr(p3 + 1);
            } else { bodyOut = cached; }
        } else { bodyOut = cached; }
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(bodyOut);
        resp->addHeader("Content-Type", "application/json");
        resp->addHeader("X-Cache", hitVal);
        resp->addHeader("X-Has-More", hasMoreOut);
        if (!cursorOut.empty()) resp->addHeader("X-Next-Cursor", cursorOut);
        if (!totalOut.empty()) resp->addHeader("X-Total-Count", totalOut);
        cb(resp); return true;
    };
    if (auto cached = ::utils::LruCache::instance().get(cacheKey)) {
        serveCached(*cached, "HIT"); return;
    }

    std::string redisVal;
    if (::utils::RedisCache::instance().get(cacheKey, redisVal)) {
        ::utils::LruCache::instance().put(cacheKey, redisVal, 10);
        serveCached(redisVal, "HIT-REDIS"); return;
    }

    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto buildArr = [&](const drogon::orm::Result &res) {
            Json::Value arr(Json::arrayValue);
            const std::size_t count = std::min<std::size_t>(res.size(), static_cast<std::size_t>(limit));
            for (std::size_t i = 0; i < count; ++i) {
                auto row = res[i];
                if (row["id"].isNull()) continue;
                Json::Value pp;
                pp["id"] = row["id"].as<std::string>();
                pp["title"] = row["title"].isNull() ? "" : row["title"].as<std::string>();
                if (!row["description"].isNull()) pp["description"] = row["description"].as<std::string>();
                pp["price"] = row["price"].isNull() ? 0 : row["price"].as<double>();
                pp["currency"] = row["currency"].isNull() ? "MAD" : row["currency"].as<std::string>();
                if (!row["category"].isNull()) pp["category"] = row["category"].as<std::string>();
                if (!row["merchant_id"].isNull()) pp["merchant_id"] = row["merchant_id"].as<std::string>();
                if (!row["merchant_name"].isNull()) pp["merchant_name"] = row["merchant_name"].as<std::string>();
                pp["quantity"] = row["quantity"].isNull() ? 0 : row["quantity"].as<int>();
                pp["likes"] = row["likes"].isNull() ? 0 : row["likes"].as<int>();
                pp["rating"] = row["rating"].isNull() ? 4.8 : row["rating"].as<double>();
                if (!row["logo_uri"].isNull()) pp["logo_uri"] = row["logo_uri"].as<std::string>();
                if (!row["images_uris"].isNull()) pp["images_uris"] = row["images_uris"].as<std::string>();
                try { pp["reels_uri"] = row["reels_uri"].isNull() ? "" : row["reels_uri"].as<std::string>(); } catch (...) { pp["reels_uri"] = ""; }
                try { pp["merchant_phone"] = row["merchant_phone"].isNull() ? "" : row["merchant_phone"].as<std::string>(); } catch (...) { pp["merchant_phone"] = ""; }
                try { pp["address"] = row["address"].isNull() ? "" : row["address"].as<std::string>(); } catch (...) { pp["address"] = ""; }
                try { pp["commercial_zone"] = row["commercial_zone"].isNull() ? "" : row["commercial_zone"].as<std::string>(); } catch (...) { pp["commercial_zone"] = ""; }
                try { pp["facebook_link"] = row["facebook_link"].isNull() ? "" : row["facebook_link"].as<std::string>(); } catch (...) { pp["facebook_link"] = ""; }
                try { pp["instagram_link"] = row["instagram_link"].isNull() ? "" : row["instagram_link"].as<std::string>(); } catch (...) { pp["instagram_link"] = ""; }
                try { pp["whatsapp_number"] = row["whatsapp_number"].isNull() ? "" : row["whatsapp_number"].as<std::string>(); } catch (...) { pp["whatsapp_number"] = ""; }
                if (!row["date_added"].isNull()) pp["date_added"] = Json::Int64(row["date_added"].as<long long>());
                try { if (!row["created_at"].isNull()) pp["created_at"] = row["created_at"].as<std::string>(); } catch (...) {}
                if (!row["latitude"].isNull()) pp["latitude"] = row["latitude"].as<double>();
                if (!row["longitude"].isNull()) pp["longitude"] = row["longitude"].as<double>();
                if (!row["barcode_value"].isNull()) pp["barcode_value"] = row["barcode_value"].as<std::string>();
                if (!row["barcode_image_uri"].isNull()) pp["barcode_image_uri"] = row["barcode_image_uri"].as<std::string>();
                if (!row["barcode_type"].isNull()) pp["barcode_type"] = row["barcode_type"].as<std::string>();
                arr.append(std::move(pp));
            }
            return arr;
        };

        const std::string boundary = " AND ($1::boolean = false OR date_added < $2 OR (date_added = $2 AND id < $3))";
        drogon::orm::Result res{nullptr};
        // Root-cause fix: filters used to be mutually exclusive (merchantId won,
        // silently dropping category+search). Combine with AND so
        // search-in-category / merchant-catalog-search actually filter.
        std::string cond = "FROM products WHERE is_deleted=false";
        std::vector<std::string> args;
        // $1..$3 are reserved for the cursor boundary above.
        if (!merchantId.empty()) { cond += " AND merchant_id=$" + std::to_string(args.size() + 4); args.push_back(merchantId); }
        if (!category.empty()) { cond += " AND category=$" + std::to_string(args.size() + 4); args.push_back(category); }
        std::string pat;
        if (!search.empty()) { pat = "%" + escapeLike(search) + "%"; const std::string ph = std::to_string(args.size() + 4); cond += " AND (title ILIKE $" + ph + " ESCAPE '\\' OR description ILIKE $" + ph + " ESCAPE '\\')"; args.push_back(pat); }
        const std::string cols = "SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,merchant_id,merchant_name,likes,rating,date_added,latitude,longitude,barcode_value,barcode_image_uri,barcode_type ";
        const std::string tail = boundary + " ORDER BY date_added DESC,id DESC LIMIT " + std::to_string(fetchLimit);
        if (args.empty()) {
            res = db->execSqlSync(cols + cond + tail, hasCursor, cursorDate, cursorId);
        } else if (args.size() == 1) {
            res = db->execSqlSync(cols + cond + tail, hasCursor, cursorDate, cursorId, args[0]);
        } else if (args.size() == 2) {
            // search contributes one placeholder used twice ($n ... OR ... $n).
            res = db->execSqlSync(cols + cond + tail, hasCursor, cursorDate, cursorId, args[0], args[1]);
        } else {
            res = db->execSqlSync(cols + cond + tail, hasCursor, cursorDate, cursorId, args[0], args[1], args[2]);
        }

        const bool hasMore = res.size() > static_cast<std::size_t>(limit);
        Json::Value arr = buildArr(res);
        std::string nextCursor;
        if (hasMore && !arr.empty()) {
            auto last = res[static_cast<std::size_t>(limit - 1)];
            const auto lastDate = last["date_added"].as<long long>();
            const auto lastId = last["id"].as<std::string>();
            nextCursor = ::utils::JwtUtil::base64UrlEncode(std::to_string(lastDate) + ":" + lastId);
        }

        Json::StreamWriterBuilder wb; wb["indentation"] = ""; wb["emitUTF8"] = true;
        const std::string body = Json::writeString(wb, arr);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        resp->addHeader("Content-Type", "application/json");
        resp->addHeader("Cache-Control", "public, max-age=10");
        resp->addHeader("X-Total-Count", std::to_string(arr.size()));
        resp->addHeader("X-Cache", "MISS");
        resp->addHeader("X-Has-More", hasMore ? "true" : "false");
        if (!nextCursor.empty()) resp->addHeader("X-Next-Cursor", nextCursor);
        const std::string cacheVal = nextCursor + "\n" + (hasMore ? "1" : "0") + "\n" + std::to_string(arr.size()) + "\n" + body;
        ::utils::LruCache::instance().put(cacheKey, cacheVal, 10);
        ::utils::RedisCache::instance().set(cacheKey, cacheVal, 10);
        cb(resp);
    } catch (const std::exception& e) {
        LOG_ERROR << "Product list error: " << e.what();
        Json::Value err; err["error"] = "internal"; /* internal exception detail intentionally not returned to clients */
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void ProductController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P0 Fix: require JWT + enforce ownership
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) { extern std::shared_ptr<::utils::JwtUtil> g_jwt; uid = g_jwt->verifyAccessToken(auth.substr(7)); }
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string id = (*j).get("id","").asString();
    if (id.empty()) id = drogon::utils::getUuid();
    // Root-cause fix: unbounded client ids reached PostgreSQL; oversized ids
    // also poison cache keys. Bound before any DB/cache use.
    if (id.size() > 128) { Json::Value e; e["error"]="invalid id"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string title = (*j).get("title","").asString();
    if (title.empty() || title.size() > 200) { Json::Value e; e["error"]="invalid title"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string category = (*j).get("category","").asString();
    double price = (*j).get("price",0).asDouble();
    if (!std::isfinite(price) || price < 0 || price > 1000000) { Json::Value e; e["error"]="invalid price"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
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
    if (quantity < 0 || quantity > 100000000) { Json::Value e; e["error"]="invalid quantity"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    // Geo + social — optional but synced for 50k fidelity
    double latitude = (*j).get("latitude", 0).asDouble();
    double longitude = (*j).get("longitude", 0).asDouble();
    std::string address = (*j).get("address","").asString();
    std::string commercial_zone = (*j).get("commercial_zone","").asString();
    if (commercial_zone.empty()) commercial_zone = (*j).get("commercialZone","").asString();
    std::string facebook_link = (*j).get("facebook_link","").asString();
    if (facebook_link.empty()) facebook_link = (*j).get("facebookLink","").asString();
    std::string instagram_link = (*j).get("instagram_link","").asString();
    if (instagram_link.empty()) instagram_link = (*j).get("instagramLink","").asString();
    std::string whatsapp_number = (*j).get("whatsapp_number","").asString();
    if (whatsapp_number.empty()) whatsapp_number = (*j).get("whatsappNumber","").asString();
    if (address.size()>500) address.resize(500);
    std::string barcode_value = (*j).get("barcode_value","").asString();
    if (barcode_value.empty()) barcode_value = (*j).get("barcodeValue","").asString();
    std::string barcode_image_uri = (*j).get("barcode_image_uri","").asString();
    if (barcode_image_uri.empty()) barcode_image_uri = (*j).get("barcodeImageUri","").asString();
    std::string barcode_type = (*j).get("barcode_type","").asString();
    if (barcode_type.empty()) barcode_type = (*j).get("barcodeType","").asString();
    if (barcode_value.size()>500) barcode_value.resize(500);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        auto chk = db->execSqlSync("SELECT 1 FROM merchants WHERE id=$1", merchant_id);
        if (chk.empty()) { Json::Value e; e["error"]="merchant not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        // Root-cause fix: ON CONFLICT DO NOTHING reported "created" even when
        // the id already existed (false success, possible cross-owner shadow).
        auto dup = db->execSqlSync("SELECT 1 FROM products WHERE id=$1", id);
        if (!dup.empty()) { Json::Value e; e["error"]="product_exists"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k409Conflict); cb(r); return; }
        db->execSqlSync("INSERT INTO products (id,title,description,category,price,merchant_id,merchant_name,quantity,currency,logo_uri,images_uris,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number,barcode_value,barcode_image_uri,barcode_type) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,'MAD',$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19,$20)",
                        id, title, description, category, price, merchant_id, merchant_name, quantity, logo_uri, images_uris, latitude, longitude, address, commercial_zone, facebook_link, instagram_link, whatsapp_number, barcode_value, barcode_image_uri, barcode_type);
        // Versioned invalidation — B.4, no clear() stampede
        ::utils::LruCache::incrementProductVersion();
        Json::Value out; out["id"]=id; out["message"]="created";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "Product create error: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->getOneBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void ProductController::getOneBlocking(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        // L2 cache — 30s TTL for product detail
        std::string cacheKey = "product:" + id;
        if (auto c = ::utils::LruCache::instance().get(cacheKey)) {
            auto r = HttpResponse::newHttpResponse();
            r->setBody(*c);
            r->addHeader("Content-Type", "application/json");
            r->addHeader("X-Cache", "HIT");
            cb(r);
            return;
        }
        auto db = g_db ? g_db : drogon::app().getDbClient();
        // P0 FIX: previously returned only 8 columns → Android overwrote full Room rows
        // with blanks (geo/social/barcode lost). Now return the full projection.
        auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,reels_uri,merchant_id,merchant_name,merchant_phone,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number,barcode_value,barcode_image_uri,barcode_type,likes,rating,date_added,created_at FROM products WHERE id=$1 AND is_deleted=false", id);
        if (res.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        auto row = res[0];
        Json::Value p;
        p["id"]=row["id"].as<std::string>();
        if (!row["title"].isNull()) p["title"]=row["title"].as<std::string>();
        if (!row["description"].isNull()) p["description"]=row["description"].as<std::string>();
        if (!row["category"].isNull()) p["category"]=row["category"].as<std::string>();
        if (!row["quantity"].isNull()) p["quantity"]=row["quantity"].as<int>(); else p["quantity"]=0;
        if (!row["price"].isNull()) p["price"]=row["price"].as<double>();
        if (!row["currency"].isNull()) p["currency"]=row["currency"].as<std::string>();
        if (!row["logo_uri"].isNull()) p["logo_uri"]=row["logo_uri"].as<std::string>();
        if (!row["images_uris"].isNull()) p["images_uris"]=row["images_uris"].as<std::string>();
        if (!row["reels_uri"].isNull()) p["reels_uri"]=row["reels_uri"].as<std::string>();
        if (!row["merchant_id"].isNull()) p["merchant_id"]=row["merchant_id"].as<std::string>();
        if (!row["merchant_name"].isNull()) p["merchant_name"]=row["merchant_name"].as<std::string>();
        try { if (!row["merchant_phone"].isNull()) p["merchant_phone"]=row["merchant_phone"].as<std::string>(); else p["merchant_phone"]=""; } catch (...) { p["merchant_phone"]=""; }
        try { if (!row["latitude"].isNull()) p["latitude"]=row["latitude"].as<double>(); else p["latitude"]=0.0; } catch (...) { p["latitude"]=0.0; }
        try { if (!row["longitude"].isNull()) p["longitude"]=row["longitude"].as<double>(); else p["longitude"]=0.0; } catch (...) { p["longitude"]=0.0; }
        try { if (!row["address"].isNull()) p["address"]=row["address"].as<std::string>(); else p["address"]=""; } catch (...) { p["address"]=""; }
        try { if (!row["commercial_zone"].isNull()) p["commercial_zone"]=row["commercial_zone"].as<std::string>(); else p["commercial_zone"]=""; } catch (...) { p["commercial_zone"]=""; }
        try { if (!row["facebook_link"].isNull()) p["facebook_link"]=row["facebook_link"].as<std::string>(); else p["facebook_link"]=""; } catch (...) { p["facebook_link"]=""; }
        try { if (!row["instagram_link"].isNull()) p["instagram_link"]=row["instagram_link"].as<std::string>(); else p["instagram_link"]=""; } catch (...) { p["instagram_link"]=""; }
        try { if (!row["whatsapp_number"].isNull()) p["whatsapp_number"]=row["whatsapp_number"].as<std::string>(); else p["whatsapp_number"]=""; } catch (...) { p["whatsapp_number"]=""; }
        try { if (!row["barcode_value"].isNull()) p["barcode_value"]=row["barcode_value"].as<std::string>(); else p["barcode_value"]=""; } catch (...) { p["barcode_value"]=""; }
        try { if (!row["barcode_image_uri"].isNull()) p["barcode_image_uri"]=row["barcode_image_uri"].as<std::string>(); else p["barcode_image_uri"]=""; } catch (...) { p["barcode_image_uri"]=""; }
        try { if (!row["barcode_type"].isNull()) p["barcode_type"]=row["barcode_type"].as<std::string>(); else p["barcode_type"]=""; } catch (...) { p["barcode_type"]=""; }
        try { if (!row["likes"].isNull()) p["likes"]=row["likes"].as<int>(); else p["likes"]=0; } catch (...) { p["likes"]=0; }
        try { if (!row["rating"].isNull()) p["rating"]=row["rating"].as<double>(); else p["rating"]=4.8; } catch (...) { p["rating"]=4.8; }
        try { if (!row["date_added"].isNull()) p["date_added"]=Json::Int64(row["date_added"].as<long long>()); } catch (...) {}
        try { if (!row["created_at"].isNull()) p["created_at"]=row["created_at"].as<std::string>(); } catch (...) {}
        auto resp = HttpResponse::newHttpJsonResponse(p);
        resp->addHeader("X-Cache", "MISS");
        // Store in cache (30s)
        std::string body = Json::writeString(Json::StreamWriterBuilder(), p);
        ::utils::LruCache::instance().put(cacheKey, body, 30);
        cb(resp);
    } catch (const std::exception& e) {
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // Keep the Drogon reactor free of synchronous I/O. The legacy body is
    // temporarily isolated behind a bounded worker during migration.
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->removeBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}

void ProductController::removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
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
        // P1: explicit detail-key invalidation + version bump (either alone
        // leaves a stale "product:<id>" readable for up to 30s).
        ::utils::LruCache::instance().del("product:" + id);
        ::utils::LruCache::incrementProductVersion();
        Json::Value out; out["message"]="deleted";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        LOG_ERROR << "Product delete error: " << e.what();
        Json::Value err; err["error"]="internal";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}