#include "ProductController.h"
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include <json/json.h>
#include <drogon/utils/Utilities.h>
#include <drogon/drogon.h>

extern std::shared_ptr<apputils::JwtUtil> g_jwt;

static std::string extractUserIdProd(const drogon::HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    // Also check token query param for flexibility
    std::string token = req->getParameter("token");
    if (!token.empty()) return g_jwt->verifyAccessToken(token);
    return "";
}

void ProductController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = 1, limit = 50;
    try {
        if (!req->getParameter("page").empty()) page = std::stoi(req->getParameter("page"));
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) { /* ignore, use defaults */ }
    if (page < 1) page = 1;
    if (limit < 1) limit = 10;
    if (limit > 100) limit = 100;
    int offset = (page-1)*limit;
    try {
        auto db = g_db;
        // NOTE: limit/offset inlined as sanitized ints — libpq int params
        // caused "insufficient data left in message" errors.
        std::string q = "SELECT * FROM products WHERE is_deleted=false ORDER BY date_added DESC LIMIT " + std::to_string(limit) + " OFFSET " + std::to_string(offset);
        auto res = db->execSqlSync(q);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value p;
            try {
                p["id"]=row["id"].as<std::string>();
                p["title"]=row["title"].as<std::string>();
                p["price"]=row["price"].as<double>();
                p["currency"]=row["currency"].as<std::string>();
                p["category"]=row["category"].as<std::string>();
                p["merchant_id"]=row["merchant_id"].as<std::string>();
                // extra fields for UI
                try { p["description"]=row["description"].as<std::string>(); } catch (...) { p["description"]=""; }
                try { p["logo_uri"]=row["logo_uri"].as<std::string>(); } catch (...) { p["logo_uri"]=""; }
                try { p["merchant_name"]=row["merchant_name"].as<std::string>(); } catch (...) {}
            } catch (...) { continue; }
            arr.append(p);
        }
        Json::Value out;
        out["products"] = arr;
        out["page"] = page;
        out["limit"] = limit;
        out["count"] = (int)arr.size();
        auto resp = HttpResponse::newHttpJsonResponse(out);
        cb(resp);
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // ── Auth required for creating products ──
    std::string userId = extractUserIdProd(req);
    if (userId.empty()) {
        Json::Value err; err["error"]="Unauthorized — Bearer token required";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }

    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string id = (*j).get("id", drogon::utils::getUuid()).asString();
    if (id.empty()) id = drogon::utils::getUuid();
    std::string title = (*j).get("title","").asString();
    std::string description = (*j).get("description","").asString();
    std::string category = (*j).get("category","").asString();
    double price = (*j).get("price",0).asDouble();
    // P1 fix: enforce server-side ownership — ignore client merchant_id (prevent spoof)
    std::string merchant_id = userId;
    std::string clientMid = (*j).get("merchant_id","").asString();
    if (!clientMid.empty() && clientMid != userId) {
        LOG_WARN << "Product create: client merchant_id mismatch ignored client=" << clientMid << " real=" << userId;
    }
    std::string currency = (*j).get("currency","MAD").asString();
    int quantity = (*j).get("quantity",1).asInt();
    std::string logo_uri = (*j).get("logo_uri","").asString();
    std::string images_uris = (*j).get("images_uris","").asString();
    std::string merchant_phone = (*j).get("merchant_phone","").asString();
    double latitude = (*j).get("latitude",0).asDouble();
    double longitude = (*j).get("longitude",0).asDouble();
    std::string address = (*j).get("address","").asString();
    std::string commercial_zone = (*j).get("commercial_zone","").asString();
    std::string facebook_link = (*j).get("facebook_link","").asString();
    std::string instagram_link = (*j).get("instagram_link","").asString();
    std::string whatsapp_number = (*j).get("whatsapp_number","").asString();

    if (title.empty() || category.empty() || price < 0) {
        Json::Value e; e["error"]="title, category and valid price required";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Validate merchant exists
    try {
        auto db = g_db;
        // Get merchant name for denormalized field
        std::string merchantName = userId;
        try {
            auto mres = db->execSqlSync("SELECT name FROM merchants WHERE id=$1", merchant_id);
            if (!mres.empty()) merchantName = mres[0]["name"].as<std::string>();
        } catch (...) {}
        db->execSqlSync("INSERT INTO products (id,title,description,category,price,merchant_id,merchant_name,quantity,currency,logo_uri,images_uris,merchant_phone,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17,$18,$19) ON CONFLICT (id) DO NOTHING",
                        id, title, description, category, price, merchant_id, merchantName, quantity, currency, logo_uri, images_uris, merchant_phone, latitude, longitude, address, commercial_zone, facebook_link, instagram_link, whatsapp_number);
        Json::Value out; out["id"]=id; out["message"]="created";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::getOne(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        auto db = g_db;
        auto res = db->execSqlSync("SELECT * FROM products WHERE id=$1 AND is_deleted=false", id);
        if (res.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        auto row = res[0];
        Json::Value p;
        p["id"]=row["id"].as<std::string>();
        p["title"]=row["title"].as<std::string>();
        try { p["description"]=row["description"].as<std::string>(); } catch (...) {}
        try { p["price"]=row["price"].as<double>(); } catch (...) {}
        try { p["category"]=row["category"].as<std::string>(); } catch (...) {}
        try { p["merchant_id"]=row["merchant_id"].as<std::string>(); } catch (...) {}
        cb(HttpResponse::newHttpJsonResponse(p));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    std::string userId = extractUserIdProd(req);
    if (userId.empty()) {
        Json::Value err; err["error"]="Unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    try {
        auto db = g_db;
        // Verify ownership — strict 403 if not owner
        auto res = db->execSqlSync("SELECT merchant_id FROM products WHERE id=$1 AND is_deleted=false", id);
        if (res.empty()) {
            Json::Value e; e["error"]="product not found";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return;
        }
        std::string owner = res[0]["merchant_id"].as<std::string>();
        if (owner != userId) {
            LOG_WARN << "Product delete forbidden: " << userId << " owner=" << owner << " product=" << id;
            Json::Value e; e["error"]="forbidden — not your product";
            auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        db->execSqlSync("UPDATE products SET is_deleted=true WHERE id=$1", id);
        Json::Value out; out["message"]="deleted";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

// ── GET /api/v1/zones — commercial zones list (from Neon, seeded) ── P3 fix: return empty if table missing
void ProductController::zones(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    try {
        auto db = g_db;
        auto res = db->execSqlSync("SELECT name, region, latitude, longitude FROM commercial_zones ORDER BY region, name");
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value z;
            z["name"] = row["name"].as<std::string>();
            z["region"] = row["region"].as<std::string>();
            try { z["latitude"] = row["latitude"].as<double>(); } catch (...) { z["latitude"] = 0.0; }
            try { z["longitude"] = row["longitude"].as<double>(); } catch (...) { z["longitude"] = 0.0; }
            arr.append(z);
        }
        Json::Value out;
        out["zones"] = arr;
        out["count"] = (int)arr.size();
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        std::string msg = e.what();
        if (msg.find("does not exist") != std::string::npos || msg.find("commercial_zones") != std::string::npos) {
            Json::Value out; out["zones"]=Json::Value(Json::arrayValue); out["count"]=0;
            cb(HttpResponse::newHttpJsonResponse(out));
            return;
        }
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
