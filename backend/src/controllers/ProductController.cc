#include "ProductController.h"
#include <json/json.h>

void ProductController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    int page = req->getParameter("page").empty() ? 1 : std::stoi(req->getParameter("page"));
    int limit = req->getParameter("limit").empty() ? 50 : std::stoi(req->getParameter("limit"));
    int offset = (page-1)*limit;
    try {
        auto db = drogon::app().getDbClient();
        auto res = db->execSqlSync("SELECT * FROM products WHERE is_deleted=false ORDER BY date_added DESC LIMIT $1 OFFSET $2", limit, offset);
        Json::Value arr(Json::arrayValue);
        for (auto &row : res) {
            Json::Value p;
            p["id"]=row["id"].as<std::string>(); p["title"]=row["title"].as<std::string>();
            p["price"]=row["price"].as<double>(); p["currency"]=row["currency"].as<std::string>();
            p["category"]=row["category"].as<std::string>(); p["merchant_id"]=row["merchant_id"].as<std::string>();
            arr.append(p);
        }
        auto resp = HttpResponse::newHttpJsonResponse(arr);
        cb(resp);
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string id = (*j).get("id", std::to_string(rand())).asString();
    std::string title = (*j).get("title","").asString();
    std::string category = (*j).get("category","").asString();
    double price = (*j).get("price",0).asDouble();
    std::string merchant_id = (*j).get("merchant_id","").asString();
    try {
        auto db = drogon::app().getDbClient();
        db->execSqlSync("INSERT INTO products (id,title,category,price,merchant_id,merchant_name,quantity,currency,logo_uri) VALUES ($1,$2,$3,$4,$5,$6,0,'MAD','') ON CONFLICT (id) DO NOTHING",
                        id, title, category, price, merchant_id, merchant_id);
        Json::Value out; out["id"]=id; out["message"]="created";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::getOne(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        auto db = drogon::app().getDbClient();
        auto res = db->execSqlSync("SELECT * FROM products WHERE id=$1", id);
        if (res.empty()) { Json::Value e; e["error"]="not found"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); cb(r); return; }
        auto row = res[0];
        Json::Value p; p["id"]=row["id"].as<std::string>(); p["title"]=row["title"].as<std::string>();
        cb(HttpResponse::newHttpJsonResponse(p));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}

void ProductController::remove(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    try {
        auto db = drogon::app().getDbClient();
        db->execSqlSync("UPDATE products SET is_deleted=true WHERE id=$1", id);
        Json::Value out; out["message"]="deleted";
        cb(HttpResponse::newHttpJsonResponse(out));
    } catch (const std::exception& e) {
        Json::Value err; err["error"]=e.what();
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
