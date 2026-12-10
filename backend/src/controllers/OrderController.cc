#include "OrderController.h"
#include <drogon/drogon.h>
#include <drogon/utils/Utilities.h>
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include "../utils/Cache.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../services/FcmService.h"
#include <algorithm>
#include <cmath>
#include <future>
#include <limits>
#include <string>
#include <vector>
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
using namespace drogon;
namespace {
std::string verifyBearer(const std::string& bearer) {
    if (bearer.empty() || bearer.size() > 8192 || !g_jwt) return {};
    return g_jwt->verifyAccessToken(bearer);
}
drogon::orm::DbClientPtr dbClient() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
HttpResponsePtr err(int code, const std::string& e) {
    auto r = ::utils::jsonError(e);
    r->setStatusCode(static_cast<HttpStatusCode>(code));
    return r;
}
bool tryAdmit(std::function<void(const HttpResponsePtr&)>& cb, ::utils::Governor::Ticket& ticket) {
    if (ticket.admitted()) return true;
    auto r = err(k503ServiceUnavailable, "overloaded");
    r->addHeader("Retry-After", "2");
    cb(r);
    return false;
}
// Commits via Drogon's async commit and blocks the (worker) thread until
// PostgreSQL confirms, so clients are never told "done" before the
// transaction is durable. Bounded wait; false on failure/timeout.
bool commitAndWait(std::shared_ptr<drogon::orm::Transaction>& trx) {
    auto done = std::make_shared<std::promise<bool>>();
    trx->setCommitCallback([done](bool ok) {
        try { done->set_value(ok); } catch (...) {}
    });
    trx.reset();
    try {
        auto fut = done->get_future();
        if (fut.wait_for(std::chrono::seconds(10)) != std::future_status::ready) return false;
        return fut.get();
    } catch (...) {
        return false;
    }
}
const char* kOrderColumns =
    "o.id,o.buyer_id,o.merchant_id,o.product_id,p.title AS product_title,"
    "o.quantity,o.unit_price,o.total_price,o.currency,o.status,o.created_at";
bool validTransition(const std::string& from, const std::string& to) {
    if (from == to) return false;
    if (to == "cancelled") return from == "pending" || from == "confirmed";
    if (from == "pending" && to == "confirmed") return true;
    if (from == "confirmed" && to == "shipped") return true;
    if (from == "shipped" && to == "delivered") return true;
    return false;
}
bool validOrderId(const std::string& s) {
    if (s.empty() || s.size() > 128) return false;
    for (char c : s) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') || c == '-' || c == '_';
        if (!ok) return false;
    }
    return true;
}
bool isoTimestampShape(const std::string& s) {
    if (s.size() < 19 || s.size() > 40) return false;
    for (size_t i = 0; i < 19; ++i) {
        const char c = s[i];
        if (i == 4 || i == 7) { if (c != '-') return false; continue; }
        if (i == 10) { if (c != 'T' && c != ' ') return false; continue; }
        if (i == 13 || i == 16) { if (c != ':') return false; continue; }
        if (c < '0' || c > '9') return false;
    }
    for (size_t i = 19; i < s.size(); ++i) {
        const char c = s[i];
        const bool ok = (c >= '0' && c <= '9') || c == '.' || c == '+' || c == '-' || c == 'Z' || c == 'z';
        if (!ok) return false;
    }
    return true;
}
std::string centsToStr(long long c) {
    if (c < 0) c = 0;
    std::string s = std::to_string(c / 100);
    s.push_back('.');
    const long long r = c % 100;
    if (r < 10) s.push_back('0');
    s += std::to_string(r);
    return s;
}
std::string orderStatusOf(const drogon::orm::Row& r) {
    try { return r["status"].as<std::string>(); } catch (...) { return "pending"; }
}
void appendOrderJson(::utils::JsonBuilder& o, const drogon::orm::Row& r) {
    o.beginObj().strField("id", r["id"].as<std::string>())
     .strField("buyer_id", r["buyer_id"].as<std::string>())
     .strField("merchant_id", r["merchant_id"].as<std::string>())
     .strField("product_id", r["product_id"].as<std::string>());
    try { o.strField("product_title", r["product_title"].as<std::string>()); } catch (...) { o.strField("product_title", ""); }
    try { o.intField("quantity", r["quantity"].as<int>()); } catch (...) { o.intField("quantity", 0); }
    try { o.numField("unit_price", r["unit_price"].as<double>()); } catch (...) { o.numField("unit_price", 0.0); }
    try { o.numField("total_price", r["total_price"].as<double>()); } catch (...) { o.numField("total_price", 0.0); }
    try { o.strField("currency", r["currency"].as<std::string>()); } catch (...) { o.strField("currency", "MAD"); }
    o.strField("status", orderStatusOf(r));
    try { o.strField("created_at", r["created_at"].as<std::string>()); } catch (...) { o.strField("created_at", ""); }
    o.endObj();
}
void notifyStatusChange(drogon::orm::DbClientPtr db, const std::string& recipient,
                        const std::string& orderId, const std::string& status) {
    if (!db || recipient.empty()) return;
    const bool accepted = ::utils::WorkerPools::notificationPool().enqueue(
        [db, recipient, orderId, status]() {
            try {
                std::vector<std::string> tokens;
                auto r = db->execSqlSync("SELECT token FROM push_tokens WHERE user_id=$1 LIMIT 10", recipient);
                for (auto& row : r) {
                    const std::string t = row["token"].as<std::string>();
                    if (!t.empty() && tokens.size() < 10) tokens.push_back(t);
                }
                if (tokens.empty() || !g_fcm) return;
                ::utils::JsonBuilder metaB;
                metaB.beginObj().strField("type", "order").strField("order_id", orderId).strField("status", status).endObj();
                const std::string meta = metaB.take();
                try {
                    db->execSqlSync(
                        "INSERT INTO notifications (id,user_id,title,body,type,metadata_json) "
                        "VALUES ($1,$2,$3,$4,'order',$5)",
                        drogon::utils::getUuid(), recipient, "تحديث الطلب",
                        "طلبك " + orderId + " أصبح: " + status, meta);
                } catch (...) {}
                // FIX #3: replace sequential per-token sendToToken loop with a single
                // sendBatch call. The old loop held a notificationPool thread for the
                // cumulative RTT of N separate HTTPS requests (2-4s for 5-10 tokens).
                // sendBatch fans out to all tokens in one HTTP round-trip.
                try {
                    g_fcm->sendBatch(tokens, "تحديث الطلب",
                                     "طلبك " + orderId + " أصبح: " + status, "order", meta);
                } catch (...) {}
            } catch (...) {}
        });
    if (!accepted) {
        LOG_WARN << "orders: status notification dropped (notificationPool saturated) order=" << orderId;
    }
}
}
void OrderController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!tryAdmit(cb, admission)) return;
    std::string bearer;
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) bearer = auth.substr(7);
    if (bearer.empty() || bearer.size() > 8192) { cb(err(k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [req, bearer]() {
        const std::string uid = verifyBearer(bearer);
        if (uid.empty()) return err(k401Unauthorized, "unauthorized");
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        // Per-user creation budget: every order decrements stock inside its
        // transaction, so an unbounded loop can zero a victim product's
        // inventory. Fail closed on a Redis outage (local fallback counter).
        {
            long long hits = 0;
            const bool counted = ::utils::RedisCache::instance().incrWithTtl("order:create:" + uid, 3600, hits)
                              || ::utils::RedisCache::instance().incrLocalWithTtl("order:create:" + uid, 3600, hits);
            if (!counted || hits > 10) return err(k429TooManyRequests, "rate_limited");
        }
        auto j = ::utils::JsonIn::parseBody(req);
        if (!j) return err(k400BadRequest, "invalid_json");
        const std::string productId = (*j).get("product_id", "").asString().empty()
            ? (*j).get("productId", "").asString()
            : (*j).get("product_id", "").asString();
        bool qtyOk = true; const int qty = ::utils::asIntStrict((*j)["quantity"], 1, 0, 1000000000, qtyOk);
        std::string idem = (*j).get("idempotency_key", "").asString();
        if (idem.empty()) idem = (*j).get("idempotencyKey", "").asString();
        std::string orderId = (*j).get("id", "").asString();
        if (productId.empty() || productId.size() > 128) return err(k400BadRequest, "invalid_product");
        if (!qtyOk || qty < 1 || qty > 999) return err(k400BadRequest, "invalid_quantity");
        if (idem.size() > 128) return err(k400BadRequest, "invalid_idempotency_key");
        if (orderId.empty()) orderId = drogon::utils::getUuid();
        if (!validOrderId(orderId)) return err(k400BadRequest, "invalid_id");
        auto db = dbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        // The transaction handle is declared OUTSIDE the try block so that
        // every error path can roll it back explicitly. Drogon COMMITS a
        // transaction whose destructor runs without an explicit commit or
        // rollback, so an exception escaping this block used to commit the
        // stock decrement even though the order row was never inserted.
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            auto existing = db->execSqlSync(
                std::string("SELECT ") + kOrderColumns +
                " FROM orders o JOIN products p ON p.id=o.product_id "
                "WHERE o.buyer_id=$1 AND o.idempotency_key=$2 AND o.idempotency_key<>'' LIMIT 1",
                uid, idem);
            if (!idem.empty() && !existing.empty()) {
                ::utils::JsonBuilder out;
                out.beginObj().key("order");
                appendOrderJson(out, existing[0]);
                out.boolField("duplicate", true).endObj();
                return ::utils::jsonResponse(std::move(out));
            }
            trx = db->newTransaction();
            if (!trx) return err(k503ServiceUnavailable, "database_unavailable");
            try { trx->execSqlSync("SET LOCAL statement_timeout='30s'"); } catch (...) {}
            auto prow = trx->execSqlSync(
                "SELECT id,merchant_id,title,price,currency,quantity,is_deleted,is_visible,moderation_status "
                "FROM products WHERE id=$1 FOR UPDATE", productId);
            if (prow.empty()) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "product_not_found"); }
            bool deleted = true;
            bool visible = false;
            std::string moderationStatus;
            try {
                if (!prow[0]["is_deleted"].isNull())
                    deleted = prow[0]["is_deleted"].as<bool>();
                if (!prow[0]["is_visible"].isNull())
                    visible = prow[0]["is_visible"].as<bool>();
                if (!prow[0]["moderation_status"].isNull())
                    moderationStatus = prow[0]["moderation_status"].as<std::string>();
            } catch (...) {
                // Unknown visibility/moderation state must fail closed.
                deleted = true;
                visible = false;
                moderationStatus.clear();
            }
            if (deleted || !visible || moderationStatus != "approved") {
                try { trx->rollback(); } catch (...) {}
                return err(k404NotFound, "product_not_found");
            }
            int stock = 0;
            if (!prow[0]["quantity"].isNull()) { try { stock = prow[0]["quantity"].as<int>(); } catch (...) { stock = 0; } }
            if (stock < qty) { try { trx->rollback(); } catch (...) {} return err(k409Conflict, "insufficient_stock"); }
            // Cap outstanding pending orders per buyer: many small orders
            // must not park a product's stock indefinitely either (the
            // hourly creation limiter alone does not bound the total).
            {
                auto pend = trx->execSqlSync(
                    "SELECT count(*) AS n FROM orders WHERE buyer_id=$1 AND status='pending'", uid);
                long long pendN = 0;
                try { if (!pend.empty() && !pend[0]["n"].isNull()) pendN = pend[0]["n"].as<long long>(); } catch (...) {}
                if (pendN >= 50) { try { trx->rollback(); } catch (...) {} return err(k429TooManyRequests, "too_many_pending_orders"); }
            }
            const std::string merchantId = prow[0]["merchant_id"].as<std::string>();
            if (merchantId == uid) { try { trx->rollback(); } catch (...) {} return err(k400BadRequest, "cannot_order_own_product"); }
            // A banned merchant's products are not purchasable (fail closed).
            bool merchantBanned = true;
            try {
                auto mrows = trx->execSqlSync("SELECT COALESCE(is_banned,false) AS is_banned FROM merchants WHERE id=$1", merchantId);
                if (!mrows.empty()) {
                    bool known = false;
                    const bool parsed = ::utils::parsePgBool(mrows[0]["is_banned"], known);
                    if (known) merchantBanned = parsed;
                }
            } catch (...) { merchantBanned = true; }
            if (merchantBanned) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "product_not_found"); }
            std::string unitStr;
            try {
                if (!prow[0]["price"].isNull()) unitStr = prow[0]["price"].as<std::string>();
            } catch (...) {
                try { unitStr = centsToStr(std::llround(prow[0]["price"].as<double>() * 100.0)); }
                catch (...) { unitStr.clear(); }
            }
            const long long unitCents = ::utils::parseCents(unitStr);
            if (unitCents < 0) { try { trx->rollback(); } catch (...) {} return err(k500InternalServerError, "internal"); }
            if (unitCents > 9000000000LL / static_cast<long long>(qty)) {
                try { trx->rollback(); } catch (...) {}
                return err(k500InternalServerError, "internal");
            }
            const long long totalCents = unitCents * qty;
            std::string currency = "MAD";
            try { if (!prow[0]["currency"].isNull()) currency = prow[0]["currency"].as<std::string>(); } catch (...) {}
            if (currency.empty() || currency.size() > 8) currency = "MAD";
            trx->execSqlSync("UPDATE products SET quantity = quantity - $1 WHERE id=$2", qty, productId);
            trx->execSqlSync(
                "INSERT INTO orders(id,buyer_id,merchant_id,product_id,quantity,unit_price,total_price,currency,status,idempotency_key) "
                "VALUES($1,$2,$3,$4,$5,$6,$7,$8,'pending',$9) "
                "ON CONFLICT (buyer_id, idempotency_key) WHERE idempotency_key <> '' DO NOTHING",
                orderId, uid, merchantId, productId, qty,
                centsToStr(unitCents), centsToStr(totalCents), currency, idem);
            auto persisted = trx->execSqlSync(
                "SELECT id,buyer_id FROM orders WHERE buyer_id=$1 AND idempotency_key=$2 AND idempotency_key<>'' LIMIT 1",
                uid, idem);
            std::string finalId = orderId;
            bool duplicate = false;
            if (!persisted.empty()) {
                finalId = persisted[0]["id"].as<std::string>();
                duplicate = (finalId != orderId);
                if (duplicate) {
                    try { trx->rollback(); } catch (...) {}
                    auto prev = db->execSqlSync(
                        std::string("SELECT ") + kOrderColumns +
                        " FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 AND o.buyer_id=$2",
                        finalId, uid);
                    if (prev.empty()) return err(k409Conflict, "order_conflict");
                    ::utils::JsonBuilder out;
                    out.beginObj().key("order");
                    appendOrderJson(out, prev[0]);
                    out.boolField("duplicate", true).endObj();
                    return ::utils::jsonResponse(std::move(out));
                }
            }
            auto res = trx->execSqlSync(
                std::string("SELECT ") + kOrderColumns +
                " FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 AND o.buyer_id=$2",
                finalId, uid);
            if (res.empty()) {
                LOG_ERROR << "orders/create insert not visible in transaction, rolling back: orderId="
                          << finalId << " product=" << productId << " buyer=" << uid;
                try { trx->rollback(); } catch (...) {}
                return err(k500InternalServerError, "internal");
            }
            ::utils::JsonBuilder out;
            out.beginObj().key("order");
            appendOrderJson(out, res[0]);
            out.boolField("duplicate", duplicate).endObj();
            auto created = ::utils::jsonResponse(std::move(out));
            created->setStatusCode(k201Created);
            if (!commitAndWait(trx)) {
                LOG_ERROR << "orders/create commit FAILED order=" << finalId;
                return err(k503ServiceUnavailable, "commit_failed");
            }
            if (!duplicate) {
                // Stock changed in this transaction: drop cached product
                // detail/feed pages instead of serving stale quantity.
                ::utils::LruCache::instance().del("product:" + productId);
                ::utils::RedisCache::instance().del("product:" + productId);
                ::utils::LruCache::incrementProductVersion();
                notifyStatusChange(db, merchantId, finalId, "pending");
            }
            return created;
        } catch (const drogon::orm::DrogonDbException& e) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            std::string what;
            try { what = e.base().what(); } catch (...) {}
            try { LOG_ERROR << "orders/create DB error: " << what; } catch (...) {}
            if (what.find("duplicate") != std::string::npos ||
                what.find("already exists") != std::string::npos ||
                what.find("UniqueViolation") != std::string::npos ||
                what.find("violates unique") != std::string::npos)
                return err(k409Conflict, "order_conflict");
            return err(k500InternalServerError, "internal");
        } catch (const std::exception& e) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            std::string what;
            try { what = e.what(); } catch (...) {}
            if (what.find("insufficient") != std::string::npos) return err(k409Conflict, "insufficient_stock");
            return err(k500InternalServerError, "internal");
        } catch (...) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            return err(k500InternalServerError, "internal");
        }
    }, std::move(cb), std::move(admission));
}
// Pending orders reserve stock from creation time. Without an expiry, a
// buyer could park a product's entire inventory forever by simply never
// paying/confirming. Cancel stale pendings (24h) and restock, reusing the
// exact lock+restock+invalidate sequence from updateStatus=cancelled.
void OrderController::expireStalePendingOrders() {
    if (!::utils::WorkerPools::analyticsPool().enqueue([] {
        try {
            auto db = dbClient();
            if (!db) return;
            int expired = 0;
            int batches = 0;
            for (;;) {
            auto rows = db->execSqlSync(
                "SELECT id FROM orders WHERE status='pending' "
                "AND created_at < NOW() - INTERVAL '24 hours' "
                "ORDER BY created_at ASC LIMIT 100");
            if (rows.empty()) break;
            // Bound work per sweep run (a persistently failing row must not
            // spin this loop forever refetching the same batch).
            if (++batches > 10) break;
            const std::size_t batchSize = rows.size();
            for (const auto& row : rows) {
                const std::string oid = row["id"].as<std::string>();
                std::string productId, buyer, merchant;
                int qty = 0;
                {
                    auto trx = db->newTransaction();
                    if (!trx) continue;
                    try {
                        try { trx->execSqlSync("SET LOCAL statement_timeout='8s'"); } catch (...) {}
                        auto upd = trx->execSqlSync(
                            "UPDATE orders SET status='cancelled' WHERE id=$1 AND status='pending' "
                            "RETURNING product_id, quantity, buyer_id, merchant_id", oid);
                        if (upd.empty()) { try { trx->rollback(); } catch (...) {} continue; }
                        productId = upd[0]["product_id"].as<std::string>();
                        qty = upd[0]["quantity"].as<int>();
                        buyer = upd[0]["buyer_id"].as<std::string>();
                        merchant = upd[0]["merchant_id"].as<std::string>();
                        if (qty > 0 && !productId.empty()) {
                            trx->execSqlSync("SELECT id FROM products WHERE id=$1 FOR UPDATE", productId);
                            trx->execSqlSync("UPDATE products SET quantity = quantity + $1 WHERE id=$2", qty, productId);
                        }
                    } catch (...) {
                        try { trx->rollback(); } catch (...) {}
                        continue;
                    }
                    if (!commitAndWait(trx)) {
                        LOG_ERROR << "orders: expiry commit FAILED order=" << oid;
                        continue;
                    }
                }
                if (!productId.empty()) {
                    ::utils::LruCache::instance().del("product:" + productId);
                    ::utils::RedisCache::instance().del("product:" + productId);
                    ::utils::LruCache::incrementProductVersion();
                }
                notifyStatusChange(db, buyer, oid, "cancelled");
                notifyStatusChange(db, merchant, oid, "cancelled");
                ++expired;
            }
            if (batchSize < 100) break;
            }
            if (expired > 0)
                LOG_INFO << "orders: expired " << expired << " stale pending orders (stock restocked)";
        } catch (const std::exception& e) {
            LOG_WARN << "orders: pending expiry sweep failed: " << e.what();
        } catch (...) {
            LOG_WARN << "orders: pending expiry sweep failed: unknown error";
        }
    })) {
        LOG_WARN << "orders: pending expiry sweep skipped (analytics queue full)";
    }
}

void OrderController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Light};
    if (!tryAdmit(cb, admission)) return;
    std::string bearer;
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) bearer = auth.substr(7);
    if (bearer.empty() || bearer.size() > 8192) { cb(err(k401Unauthorized, "unauthorized")); return; }
    std::string role = req->getParameter("role");
    if (role != "merchant") role = "buyer";
    int limit = 50;
    try { if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit")); } catch (...) {}
    limit = std::clamp(limit, 1, 100);
    int offset = 0;
    try { if (!req->getParameter("offset").empty()) offset = std::stoi(req->getParameter("offset")); } catch (...) {}
    offset = std::clamp(offset, 0, 2000);  // deep-OFFSET bound (cursor pagination is preferred)
    const std::string cursor = req->getParameter("cursor");
    ::utils::offloadResponse(::utils::WorkerPools::readPool(), [bearer, role, limit, cursor, offset]() {
        const std::string uid = verifyBearer(bearer);
        if (uid.empty()) return err(k401Unauthorized, "unauthorized");
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto db = dbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        const std::string col = (role == "merchant") ? "o.merchant_id" : "o.buyer_id";
        try {
            drogon::orm::Result res{nullptr};
            const std::string cols = std::string(kOrderColumns);
            const std::string base =
                "SELECT " + cols +
                " FROM orders o JOIN products p ON p.id=o.product_id WHERE " + col + "=$1";
            bool cursorUsed = false;
            std::string cTime, cId;
            if (!cursor.empty()) {
                if (cursor.size() > 256) return err(k400BadRequest, "invalid_cursor");
                const size_t comma = cursor.rfind(',');
                if (comma == std::string::npos || comma == 0 || comma + 1 >= cursor.size())
                    return err(k400BadRequest, "invalid_cursor");
                cTime = cursor.substr(0, comma);
                cId = cursor.substr(comma + 1);
                if (cId.size() > 128) return err(k400BadRequest, "invalid_cursor");
                if (!isoTimestampShape(cTime)) return err(k400BadRequest, "invalid_cursor");
                cursorUsed = true;
            }
            if (cursorUsed) {
                try {
                    res = db->execSqlSync(
                        base + " AND (o.created_at, o.id) < ($2::timestamptz, $3) "
                               "ORDER BY o.created_at DESC, o.id DESC LIMIT $4",
                        uid, cTime, cId, static_cast<long long>(limit + 1));
                } catch (const drogon::orm::DrogonDbException& e) {
                    const std::string msg = e.base().what();
                    if (msg.find("timestamp") != std::string::npos ||
                        msg.find("date/time") != std::string::npos ||
                        msg.find("syntax") != std::string::npos) {
                        return err(k400BadRequest, "invalid_cursor");
                    }
                    throw;
                }
            } else {
                res = db->execSqlSync(
                    base + " ORDER BY o.created_at DESC, o.id DESC LIMIT $2 OFFSET $3",
                    uid, static_cast<long long>(limit + 1), static_cast<long long>(offset));
            }
            const bool hasMore = res.size() > static_cast<size_t>(limit);
            const size_t n = std::min<size_t>(res.size(), static_cast<size_t>(limit));
            ::utils::JsonBuilder out;
            out.beginObj().key("orders").beginArr();
            for (size_t i = 0; i < n; ++i) appendOrderJson(out, res[i]);
            out.endArr().boolField("hasMore", hasMore);
            if (hasMore && n > 0) {
                try {
                    const auto& last = res[n - 1];
                    out.strField("nextCursor", last["created_at"].as<std::string>() + "," + last["id"].as<std::string>());
                } catch (...) {}
            }
            out.endObj();
            auto resp = ::utils::jsonResponse(std::move(out));
            if (!cursorUsed) resp->addHeader("Deprecation", "true");
            return resp;
        } catch (const drogon::orm::DrogonDbException& e) {
            try { LOG_ERROR << "orders/list DB error: " << e.base().what(); } catch (...) {}
            return err(k500InternalServerError, "internal");
        } catch (const std::exception& e) {
            try { LOG_ERROR << "orders/list error: " << e.what(); } catch (...) {}
            return err(k500InternalServerError, "internal");
        } catch (...) {
            return err(k500InternalServerError, "internal");
        }
    }, std::move(cb), std::move(admission));
}
void OrderController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Light};
    if (!tryAdmit(cb, admission)) return;
    std::string bearer;
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) bearer = auth.substr(7);
    if (bearer.empty() || bearer.size() > 8192) { cb(err(k401Unauthorized, "unauthorized")); return; }
    if (!validOrderId(id)) { cb(err(k400BadRequest, "invalid_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::readPool(), [bearer, id]() {
        const std::string uid = verifyBearer(bearer);
        if (uid.empty()) return err(k401Unauthorized, "unauthorized");
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto db = dbClient();
        if (!db) return err(k503ServiceUnavailable, "database_unavailable");
        try {
            // Uniform 404 for missing AND other users' orders (no existence oracle).
            auto res = db->execSqlSync(
                std::string("SELECT ") + kOrderColumns +
                " FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 AND (o.buyer_id=$2 OR o.merchant_id=$2)", id, uid);
            if (res.empty()) return err(k404NotFound, "not_found");
            auto r0 = res[0];
            ::utils::JsonBuilder out;
            out.beginObj().key("order");
            appendOrderJson(out, r0);
            out.endObj();
            return ::utils::jsonResponse(std::move(out));
        } catch (...) { return err(k500InternalServerError, "internal"); }
    }, std::move(cb), std::move(admission));
}
static HttpResponsePtr updateStatusImpl(const std::string& uid, const std::string& id, const std::string& to) {
    auto db = dbClient();
    if (!db) return err(k503ServiceUnavailable, "database_unavailable");
    if (to != "confirmed" && to != "shipped" && to != "delivered" && to != "cancelled")
        return err(k400BadRequest, "invalid_status");
    try {
        auto trx = db->newTransaction();
        if (!trx) return err(k503ServiceUnavailable, "database_unavailable");
        try { trx->execSqlSync("SET LOCAL statement_timeout='30s'"); } catch (...) {}
        std::string restockProductId;
        try {
            auto res = trx->execSqlSync(
                std::string("SELECT ") + kOrderColumns +
                " FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1 FOR UPDATE OF o", id);
            if (res.empty()) { try { trx->rollback(); } catch (...) {} return err(k404NotFound, "not_found"); }
            auto r0 = res[0];
            const std::string buyer = r0["buyer_id"].as<std::string>();
            const std::string merchant = r0["merchant_id"].as<std::string>();
            const std::string from = orderStatusOf(r0);
            std::string productId;
            try { productId = r0["product_id"].as<std::string>(); } catch (...) {}
            int qty = 0;
            try { qty = r0["quantity"].as<int>(); } catch (...) { qty = 0; }
            const bool isMerchant = (merchant == uid);
            const bool isBuyer = (buyer == uid);
            if (!isMerchant && !isBuyer) { try { trx->rollback(); } catch (...) {} return err(k403Forbidden, "forbidden"); }
            if (!isMerchant && to != "cancelled") { try { trx->rollback(); } catch (...) {} return err(k403Forbidden, "merchant_only"); }
            if (!validTransition(from, to)) { try { trx->rollback(); } catch (...) {} return err(k409Conflict, "invalid_transition"); }
            auto upd = trx->execSqlSync("UPDATE orders SET status=$1 WHERE id=$2 AND status=$3 RETURNING id", to, id, from);
            if (upd.empty()) { try { trx->rollback(); } catch (...) {} return err(k409Conflict, "invalid_transition"); }
            if (to == "cancelled" && qty > 0 && !productId.empty()) {
                trx->execSqlSync("SELECT id FROM products WHERE id=$1 FOR UPDATE", productId);
                trx->execSqlSync("UPDATE products SET quantity = quantity + $1 WHERE id=$2", qty, productId);
                restockProductId = productId;  // cache invalidated after durable commit below
            }
        } catch (...) {
            try { trx->rollback(); } catch (...) {}
            throw;
        }
        if (!commitAndWait(trx)) {
            return err(k503ServiceUnavailable, "commit_failed");
        }
        if (!restockProductId.empty()) {
            ::utils::LruCache::instance().del("product:" + restockProductId);
            ::utils::RedisCache::instance().del("product:" + restockProductId);
            ::utils::LruCache::incrementProductVersion();
        }
    } catch (const std::exception& e) {
        try { LOG_ERROR << "orders/updateStatus failed: " << e.what(); } catch (...) {}
        return err(k500InternalServerError, "internal");
    } catch (...) {
        return err(k500InternalServerError, "internal");
    }
    try {
        auto res2 = db->execSqlSync(
            std::string("SELECT ") + kOrderColumns +
            " FROM orders o JOIN products p ON p.id=o.product_id WHERE o.id=$1", id);
        if (res2.empty()) return err(k500InternalServerError, "internal");
        ::utils::JsonBuilder out;
        out.beginObj().key("order");
        appendOrderJson(out, res2[0]);
        out.endObj();
        const std::string buyer2 = res2[0]["buyer_id"].as<std::string>();
        const std::string merchant2 = res2[0]["merchant_id"].as<std::string>();
        notifyStatusChange(db, buyer2 == uid ? merchant2 : buyer2, id, to);
        return ::utils::jsonResponse(std::move(out));
    } catch (...) { return err(k500InternalServerError, "internal"); }
}
void OrderController::updateStatus(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!tryAdmit(cb, admission)) return;
    std::string bearer;
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) bearer = auth.substr(7);
    if (bearer.empty() || bearer.size() > 8192) { cb(err(k401Unauthorized, "unauthorized")); return; }
    if (!validOrderId(id)) { cb(err(k400BadRequest, "invalid_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [req, bearer, id]() {
        const std::string uid = verifyBearer(bearer);
        if (uid.empty()) return err(k401Unauthorized, "unauthorized");
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto j = ::utils::JsonIn::parseBody(req);
        std::string to;
        if (j && (*j).isMember("status")) to = (*j)["status"].asString();
        if (to.empty()) to = req->getParameter("status");
        if (to.size() > 32) return err(k400BadRequest, "invalid_status");
        return updateStatusImpl(uid, id, to);
    }, std::move(cb), std::move(admission));
}
void OrderController::updateStatusPost(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    updateStatus(req, std::move(cb), std::move(id));
}
