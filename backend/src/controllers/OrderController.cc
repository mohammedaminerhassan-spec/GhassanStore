#include "OrderController.h"
#include <drogon/drogon.h>
#include <drogon/utils/Utilities.h>
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include <json/json.h>
#include <algorithm>
#include <string>
using namespace drogon;

// P1 FIX: g_jwt/g_db declared in utils/Globals.h — no per-file re-extern.

namespace {
std::string authUid(const HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) return g_jwt->verifyAccessToken(auth.substr(7));
    return "";
}
HttpResponsePtr err(int code, const std::string& e) {
    Json::Value v; v["error"] = e;
    auto r = HttpResponse::newHttpJsonResponse(v);
    r->setStatusCode(static_cast<HttpStatusCode>(code));
    return r;
}
Json::Value rowToOrder(const drogon::orm::Row& r) {
    Json::Value o;
    o["id"] = r["id"].as<std::string>();
    o["buyer_id"] = r["buyer_id"].as<std::string>();
    o["merchant_id"] = r["merchant_id"].as<std::string>();
    o["product_id"] = r["product_id"].as<std::string>();
    try { o["product_title"] = r["product_title"].as<std::string>(); } catch (...) { o["product_title"] = ""; }
    o["quantity"] = r["quantity"].as<int>();
    o["unit_price"] = r["unit_price"].as<double>();
    o["total_price"] = r["total_price"].as<double>();
    try { o["currency"] = r["currency"].as<std::string>(); } catch (...) { o["currency"] = "MAD"; }
    try { o["status"] = r["status"].as<std::string>(); } catch (...) { o["status"] = "pending"; }
    try { o["created_at"] = r["created_at"].as<std::string>(); } catch (...) { o["created_at"] = ""; }
    return o;
}
bool validTransition(const std::string& from, const std::string& to) {
    if (to == "cancelled") return from == "pending" || from == "confirmed";
    if (from == "pending" && to == "confirmed") return true;
    if (from == "confirmed" && to == "shipped") return true;
    if (from == "shipped" && to == "delivered") return true;
    return false;
}
}

void OrderController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = authUid(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    auto j = req->getJsonObject();
    if (!j) { cb(err(k400BadRequest, "invalid_json")); return; }
    std::string productId = (*j).get("product_id", "").asString();
    if (productId.empty()) productId = (*j).get("productId", "").asString();
    int qty = (*j).get("quantity", 1).asInt();
    std::string idem = (*j).get("idempotency_key", "").asString();
    if (idem.empty()) idem = (*j).get("idempotencyKey", "").asString();
    std::string orderId = (*j).get("id", "").asString();
    if (productId.empty() || productId.size() > 128) { cb(err(k400BadRequest, "invalid_product")); return; }
    if (qty < 1 || qty > 999) { cb(err(k400BadRequest, "invalid_quantity")); return; }
    // P1 FIX: الاقتطاع الصامت resize(128) كان يصادم مفتاحين مختلفين بنفس البادئة
    // كتكرار كاذب. ارفض بصوت عالٍ ليفهم العميل.
    if (idem.size() > 128) { cb(err(k400BadRequest, "invalid_idempotency_key")); return; }
    if (orderId.empty()) orderId = drogon::utils::getUuid();
    if (orderId.size() > 128) { cb(err(k400BadRequest, "invalid_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid, productId, qty, idem, orderId]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        try {
            // Idempotency: same buyer + key returns the original order (safe retry).
            if (!idem.empty()) {
                try {
                    auto prev = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.buyer_id=$1 AND o.idempotency_key=$2 LIMIT 1", uid, idem);
                    if (!prev.empty()) { Json::Value out; out["order"] = rowToOrder(prev[0]); out["duplicate"] = true; return HttpResponse::newHttpJsonResponse(out); }
                } catch (...) {}
                auto prevId = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 AND o.buyer_id=$2 LIMIT 1", orderId, uid);
                if (!prevId.empty()) { Json::Value out; out["order"] = rowToOrder(prevId[0]); out["duplicate"] = true; return HttpResponse::newHttpJsonResponse(out); }
            }
            // Lock product row, validate stock, decrement atomically (P0: inside trx — FOR UPDATE is a no-op without one).
            auto trx = db->newTransaction();
            if (!trx) return err(k503ServiceUnavailable, "database_unavailable");
            try {
            auto prow = trx->execSqlSync("SELECT id,merchant_id,title,price,currency,quantity,is_deleted FROM products WHERE id=$1 FOR UPDATE", productId);
            if (prow.empty()) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "product_not_found"); }
            if (!prow[0]["is_deleted"].isNull() && prow[0]["is_deleted"].as<bool>()) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "product_not_found"); }
            int stock = prow[0]["quantity"].isNull() ? 0 : prow[0]["quantity"].as<int>();
            if (stock < qty) { try { trx->rollback(); } catch (...) {} return err(k409Conflict, "insufficient_stock"); }
            std::string merchantId = prow[0]["merchant_id"].as<std::string>();
            if (merchantId == uid) { try { trx->rollback(); } catch (...) {} return err(k400BadRequest, "cannot_order_own_product"); }
            double unit = prow[0]["price"].isNull() ? 0.0 : prow[0]["price"].as<double>();
            std::string currency = "MAD";
            try { if (!prow[0]["currency"].isNull()) currency = prow[0]["currency"].as<std::string>(); } catch (...) {}
            double total = unit * qty;
            trx->execSqlSync("UPDATE products SET quantity = quantity - $1 WHERE id=$2", qty, productId);
            try {
                trx->execSqlSync("INSERT INTO orders(id,buyer_id,merchant_id,product_id,quantity,unit_price,total_price,currency,status,idempotency_key) VALUES($1,$2,$3,$4,$5,$6,$7,$8,'pending',$9)", orderId, uid, merchantId, productId, qty, unit, total, currency, idem);
            } catch (const drogon::orm::DrogonDbException&) {
                // Unique violation on retry → return existing (idempotent).
                // NOTE: DrogonDbException does NOT derive std::exception — must
                // catch it explicitly, otherwise retries 500 instead of deduping.
                // P1 FIX: ابحث بالمفتاح أولاً — طلبان متزامنان بنفس idempotency_key
                // لكن orderId مختلفين كان الثاني يفشل 500 بدل إرجاع الأول.
                try { trx->rollback(); } catch (...) {}
                try {
                    if (!idem.empty()) {
                        auto prevK = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.buyer_id=$1 AND o.idempotency_key=$2 LIMIT 1", uid, idem);
                        if (!prevK.empty()) { Json::Value out; out["order"] = rowToOrder(prevK[0]); out["duplicate"] = true; return HttpResponse::newHttpJsonResponse(out); }
                    }
                    auto prev = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 AND o.buyer_id=$2 LIMIT 1", orderId, uid);
                    if (!prev.empty()) { Json::Value out; out["order"] = rowToOrder(prev[0]); out["duplicate"] = true; return HttpResponse::newHttpJsonResponse(out); }
                } catch (...) {}
                throw;
            }
            trx.reset(); // commit (Drogon commits on successful destruction)
            } catch (const drogon::orm::DrogonDbException& e) {
                try { LOG_ERROR << "orders/create DB error: " << e.base().what(); } catch (...) {}
                return err(k500InternalServerError, "internal");
            } catch (const std::exception& e) {
                std::string what;
                try { what = e.what(); } catch (...) {}
                if (what.find("insufficient") != std::string::npos) return err(k409Conflict, "insufficient_stock");
                return err(k500InternalServerError, "internal");
            } catch (...) { return err(k500InternalServerError, "internal"); }
            auto res = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1", orderId);
            Json::Value out; out["order"] = rowToOrder(res[0]); out["duplicate"] = false;
            auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k201Created); return r;
        } catch (const std::exception& e) {
            std::string what;
            try { what = e.what(); } catch (...) {}
            if (what.find("insufficient") != std::string::npos) return err(k409Conflict, "insufficient_stock");
            return err(k500InternalServerError, "internal");
        } catch (...) { return err(k500InternalServerError, "internal"); }
    }, std::move(cb));
}

void OrderController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = authUid(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    std::string role = req->getParameter("role");
    if (role != "merchant") role = "buyer";
    int limit = 50; try { if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit")); } catch (...) {}
    limit = std::clamp(limit, 1, 100);
    int offset = 0; try { if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset")); } catch (...) {}
    offset = std::clamp(offset, 0, 100000);
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid, role, limit, offset]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        try {
            drogon::orm::Result res{nullptr};
            std::string col = (role == "merchant") ? "o.merchant_id" : "o.buyer_id";
            // NOTE: LIMIT/OFFSET are inlined as literals (clamped ints above —
            // injection-safe). Binding them as binary params breaks the PG
            // extended protocol on some paths ("insufficient data left in
            // message"). Same pattern as ProductController cursor paging.
            res = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE " + col + "=$1 ORDER BY o.created_at DESC LIMIT " + std::to_string(limit + 1) + " OFFSET " + std::to_string(offset), uid);
            bool hasMore = res.size() > static_cast<size_t>(limit);
            Json::Value arr(Json::arrayValue);
            for (size_t i = 0; i < res.size() && i < static_cast<size_t>(limit); ++i) arr.append(rowToOrder(res[i]));
            Json::Value out; out["orders"] = arr; out["hasMore"] = hasMore;
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const drogon::orm::DrogonDbException& e) {
            try { LOG_ERROR << "orders/list DB error: " << e.base().what(); } catch (...) {}
            return err(k500InternalServerError, "internal");
        } catch (const std::exception& e) {
            LOG_ERROR << "orders/list error: " << e.what();
            return err(k500InternalServerError, "internal");
        } catch (...) { return err(k500InternalServerError, "internal"); }
    }, std::move(cb));
}

void OrderController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = authUid(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    if (id.empty() || id.size() > 128) { cb(err(k400BadRequest, "invalid_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid, id]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        try {
            auto res = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1", id);
            if (res.empty()) return err(k404NotFound, "not_found");
            auto r0 = res[0];
            if (r0["buyer_id"].as<std::string>() != uid && r0["merchant_id"].as<std::string>() != uid) return err(k403Forbidden, "forbidden");
            Json::Value out; out["order"] = rowToOrder(r0);
            return HttpResponse::newHttpJsonResponse(out);
        } catch (...) { return err(k500InternalServerError, "internal"); }
    }, std::move(cb));
}

static HttpResponsePtr updateStatusImpl(const std::string& uid, const std::string& id, const std::string& to) {
    auto db = g_db ? g_db : drogon::app().getDbClient();
    if (!db) return err(k503ServiceUnavailable, "database_unavailable");
    if (to != "confirmed" && to != "shipped" && to != "delivered" && to != "cancelled") return err(k400BadRequest, "invalid_status");
    try {
        // P0 FIX: FOR UPDATE requires a transaction — otherwise the lock is released immediately.
        auto trx = db->newTransaction();
        if (!trx) return err(k503ServiceUnavailable, "database_unavailable");
        try {
        auto res = trx->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 FOR UPDATE", id);
        if (res.empty()) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "not_found"); }
        auto r0 = res[0];
        std::string buyer = r0["buyer_id"].as<std::string>(), merchant = r0["merchant_id"].as<std::string>();
        std::string from; try { from = r0["status"].as<std::string>(); } catch (...) { from = "pending"; }
        bool isMerchant = (merchant == uid), isBuyer = (buyer == uid);
        if (!isMerchant && !isBuyer) { try { trx->rollback(); } catch (...) {} return err(k403Forbidden, "forbidden"); }
        // Buyers may only cancel their own pending/confirmed orders; all forward
        // transitions are merchant-only (prevents buyer self-shipping).
        if (!isMerchant) {
            if (!(to == "cancelled" && (from == "pending" || from == "confirmed"))) { try { trx->rollback(); } catch (...) {} return err(k403Forbidden, "merchant_only"); }
        }
        if (!validTransition(from, to)) { try { trx->rollback(); } catch (...) {} return err(k409Conflict, "invalid_transition"); }
        if (to == "cancelled") {
            // Restock on cancel (best-effort, never fail the cancel if restock races).
            try { trx->execSqlSync("UPDATE products SET quantity = quantity + $1 WHERE id=$2", r0["quantity"].as<int>(), r0["product_id"].as<std::string>()); } catch (...) {}
        }
        trx->execSqlSync("UPDATE orders SET status=$1 WHERE id=$2", to, id);
        trx.reset(); // commit
        } catch (...) { try { trx->rollback(); } catch (...) {} throw; }
        auto res2 = db->execSqlSync("SELECT o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1", id);
        Json::Value out; out["order"] = rowToOrder(res2[0]);
        return HttpResponse::newHttpJsonResponse(out);
    } catch (...) { return err(k500InternalServerError, "internal"); }
}

void OrderController::updateStatus(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = authUid(req);
    if (uid.empty()) { cb(err(k401Unauthorized, "unauthorized")); return; }
    auto j = req->getJsonObject();
    std::string to = j ? (*j).get("status", "").asString() : req->getParameter("status");
    if (id.empty() || id.size() > 128) { cb(err(k400BadRequest, "invalid_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid, id, to]() { return updateStatusImpl(uid, id, to); }, std::move(cb));
}
void OrderController::updateStatusPost(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    updateStatus(req, std::move(cb), std::move(id));
}
