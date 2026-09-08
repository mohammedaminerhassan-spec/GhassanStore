#include "PaymentController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/HttpClient.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include <drogon/utils/Utilities.h>
#include <json/json.h>
#include <openssl/evp.h>
#include <cstdlib>
#include <chrono>
#include <cstdio>
#include <ctime>
#include <mutex>
#include <string>
#include <sstream>
#include <vector>
using namespace drogon;

// P1 FIX: g_jwt/g_db declared in utils/Globals.h — no per-file re-extern.

namespace {
std::string env(const char* k, const std::string& fallback = {}) {
    const char* v = std::getenv(k);
    return v ? std::string(v) : fallback;
}

std::string base64(const std::string& input) {
    std::string out;
    out.resize(4 * ((input.size() + 2) / 3));
    const int n = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                                  reinterpret_cast<const unsigned char*>(input.data()),
                                  static_cast<int>(input.size()));
    out.resize(n > 0 ? static_cast<size_t>(n) : 0U);
    return out;
}

std::string paypalBase() {
    const std::string mode = env("PAYPAL_MODE", "sandbox");
    return env("PAYPAL_BASE_URL", mode == "live"
        ? "https://api-m.paypal.com"
        : "https://api-m.sandbox.paypal.com");
}

std::string paypalAccessToken(::utils::HttpClient& http) {
    // P1: in-memory OAuth token cache (8h) — PayPal tokens live ~8h, so this
    // avoids 2 HTTPS round-trips per order (token + create/capture/verify).
    static std::mutex tokenMtx;
    static std::string cachedToken;
    static std::chrono::steady_clock::time_point tokenExpiry{};
    {
        std::lock_guard<std::mutex> lk(tokenMtx);
        if (!cachedToken.empty() &&
            tokenExpiry > std::chrono::steady_clock::now() + std::chrono::seconds(60)) {
            return cachedToken;
        }
    }
    const auto id = env("PAYPAL_CLIENT_ID");
    const auto secret = env("PAYPAL_SECRET");
    if (id.empty() || secret.empty()) return {};
    const auto auth = base64(id + ":" + secret);
    auto r = http.postJsonWithHeaders(
        paypalBase() + "/v1/oauth2/token",
        "grant_type=client_credentials",
        {"Accept: application/json", "Accept-Language: en_US",
         "Authorization: Basic " + auth,
         "Content-Type: application/x-www-form-urlencoded"});
    if (r.code < 200 || r.code >= 300) return {};
    Json::Value j; std::string errs; Json::CharReaderBuilder rb;
    std::istringstream is(r.body);
    if (!Json::parseFromStream(rb, is, &j, &errs)) return {};
    const std::string token = j.get("access_token", "").asString();
    if (token.empty()) return {};
    {
        std::lock_guard<std::mutex> lk(tokenMtx);
        cachedToken = token;
        tokenExpiry = std::chrono::steady_clock::now() + std::chrono::hours(8);
    }
    return token;
}

// P1: PayPal-Transmission-Time freshness (±300s replay guard).
// Format sketch: ISO8601 UTC e.g. "2024-01-01T12:00:00Z".
// Unparseable values defer to the verify-webhook-signature call below
// (fail-open on parse only — presence is still enforced by the caller);
// parseable-but-stale values are rejected.
bool paypalTransmissionFresh(const std::string& isoUtc, long toleranceSec = 300) {
    int Y = 0, M = 0, D = 0, h = 0, m = 0, s = 0;
    if (std::sscanf(isoUtc.c_str(), "%4d-%2d-%2dT%2d:%2d:%2dZ", &Y, &M, &D, &h, &m, &s) != 6) return true;
    std::tm tm{};
    tm.tm_year = Y - 1900; tm.tm_mon = M - 1; tm.tm_mday = D;
    tm.tm_hour = h; tm.tm_min = m; tm.tm_sec = s;
#ifdef _WIN32
    const std::time_t t = _mkgmtime(&tm);
#else
    const std::time_t t = timegm(&tm);
#endif
    if (t == static_cast<std::time_t>(-1)) return true;
    const long long diff = std::llabs(static_cast<long long>(std::time(nullptr)) - static_cast<long long>(t));
    return diff <= toleranceSec;
}

std::string authUser(const drogon::HttpRequestPtr& req) {
    const auto h = req->getHeader("Authorization");
    if (h.rfind("Bearer ", 0) != 0 || !g_jwt) return {};
    return g_jwt->verifyAccessToken(h.substr(7));
}

drogon::HttpResponsePtr errorResponse(int code, const std::string& msg) {
    Json::Value e; e["error"] = msg;
    auto r = drogon::HttpResponse::newHttpJsonResponse(e);
    r->setStatusCode(static_cast<drogon::HttpStatusCode>(code));
    return r;
}

std::string planAmount(const std::string& plan) {
    if (plan == "premium_monthly") return env("PAYPAL_MONTHLY_AMOUNT", "49.00");
    if (plan == "premium_yearly") return env("PAYPAL_YEARLY_AMOUNT", "499.00");
    return {};
}

int planDays(const std::string& plan) {
    return plan == "premium_yearly" ? 365 : 30;
}
}

void PaymentController::plans(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value out(Json::objectValue);
    Json::Value plans(Json::arrayValue);
    auto add = [&](const char* id, const char* name, const std::string& price, const char* interval) {
        Json::Value p;
        // P0 FIX: std::stod threw on corrupt env (PAYPAL_MONTHLY_AMOUNT=abc) and broke
        // the worker pool. Fail-closed per-plan instead of crashing the handler.
        double amount = 0.0;
        try { amount = std::stod(price); } catch (...) { LOG_ERROR << "Invalid PayPal amount for plan " << id << ": '" << price << "'"; return; }
        p["id"] = id; p["name"] = name; p["price"] = amount; p["currency"] = env("PAYPAL_CURRENCY", "USD"); p["interval"] = interval;
        p["features"] = Json::Value(Json::arrayValue);
        plans.append(p);
    };
    add("premium_monthly", "Premium Monthly", planAmount("premium_monthly"), "month");
    add("premium_yearly", "Gold Yearly", planAmount("premium_yearly"), "year");
    out["plans"] = plans;
    cb(drogon::HttpResponse::newHttpJsonResponse(out));
}

void PaymentController::createOrder(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    auto j = req->getJsonObject();
    const std::string plan = j ? (*j).get("plan_id", "").asString() : "";
    const std::string amount = planAmount(plan);
    if (amount.empty()) { cb(errorResponse(drogon::k400BadRequest, "invalid_plan")); return; }

    // PayPal HTTP calls take seconds: run on webhookPool, never criticalPool
    // (which would starve DB transactions under concurrent checkouts).
    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, plan, amount]() {
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        Json::Value payload;
        payload["intent"] = "CAPTURE";
        Json::Value unit;
        unit["reference_id"] = uid;
        Json::Value value; value["currency_code"] = env("PAYPAL_CURRENCY", "USD"); value["value"] = amount;
        unit["amount"] = value;
        Json::Value units(Json::arrayValue); units.append(unit); payload["purchase_units"] = units;
        Json::Value appCtx;
        appCtx["brand_name"] = "GhassanStore";
        appCtx["user_action"] = "PAY_NOW";
        // Root-cause fix: BASE_URL may lack a trailing slash (env) — join
        // safely instead of producing "...com payment/success".
        auto joinUrl = [](const std::string& base, const std::string& path) {
            if (base.empty()) return path;
            return base.back() == '/' ? base + path : base + "/" + path;
        };
        appCtx["return_url"] = env("PAYPAL_RETURN_URL", joinUrl(env("BASE_URL", ""), "payment/success"));
        appCtx["cancel_url"] = env("PAYPAL_CANCEL_URL", joinUrl(env("BASE_URL", ""), "payment/cancel"));
        payload["application_context"] = appCtx;
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        auto r = http.postJson(paypalBase() + "/v2/checkout/orders", Json::writeString(wb, payload), token, true);
        if (r.code < 200 || r.code >= 300) return errorResponse(drogon::k502BadGateway, "paypal_create_order_failed");
        Json::Value body; std::string errs; std::istringstream is(r.body);
        if (!Json::parseFromStream(Json::CharReaderBuilder(), is, &body, &errs)) return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
        const std::string createdOrderId = body.get("id", "").asString();
        if (createdOrderId.empty()) return errorResponse(drogon::k502BadGateway, "paypal_order_id_missing");
        // P0 FIX: fail-closed when DB is down — never return an order_id we did not persist.
        auto db = g_db;
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        try {
            db->execSqlSync(
                "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at) VALUES ($1,$2,$3,$4,'pending',NOW())",
                drogon::utils::getUuid(), uid, plan, createdOrderId);
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
        Json::Value out;
        out["order_id"] = createdOrderId;
        out["status"] = body.get("status", "CREATED").asString();
        std::string approval;
        for (const auto& link : body.get("links", Json::Value(Json::arrayValue))) {
            if (link.get("rel", "").asString() == "approve") { approval = link.get("href", "").asString(); break; }
        }
        out["approval_url"] = approval;
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void PaymentController::captureOrder(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    auto j = req->getJsonObject();
    const std::string orderId = j ? (*j).get("order_id", "").asString() : "";
    if (orderId.empty()) { cb(errorResponse(drogon::k400BadRequest, "missing_order_id")); return; }
    // P0 FIX: orderId is interpolated into the PayPal capture URL — strict charset/length.
    {
        bool ok = orderId.size() <= 64;
        for (char c : orderId) {
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_')) { ok = false; break; }
        }
        if (!ok) { cb(errorResponse(drogon::k400BadRequest, "invalid_order_id")); return; }
    }
    // PayPal capture HTTP runs on webhookPool (see createOrder).
    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, orderId]() {
        if (g_db) {
            try {
                auto ownership = g_db->execSqlSync(
                    "SELECT 1 FROM subscriptions WHERE user_id=$1 AND paypal_order_id=$2 "
                    "AND status='pending' LIMIT 1", uid, orderId);
                if (ownership.empty()) return errorResponse(drogon::k403Forbidden, "order_not_owned");
            } catch (...) {
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            }
        } else {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }

        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        auto r = http.postJson(paypalBase() + "/v2/checkout/orders/" + orderId + "/capture", "{}", token, true);
        if (r.code < 200 || r.code >= 300) return errorResponse(drogon::k502BadGateway, "paypal_capture_failed");
        Json::Value body; std::string errs; std::istringstream is(r.body);
        if (!Json::parseFromStream(Json::CharReaderBuilder(), is, &body, &errs)) return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
        const std::string status = body.get("status", "").asString();
        Json::Value out; out["success"] = (status == "COMPLETED"); out["status"] = status;
        out["authoritative"] = false;
        if (status == "COMPLETED") out["message"] = "payment_captured_waiting_for_webhook";
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void PaymentController::subscriptionStatus(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        auto db = g_db;
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        auto r = db->execSqlSync("SELECT plan_id,status,expires_at FROM subscriptions WHERE user_id=$1 AND status='active' AND (expires_at IS NULL OR expires_at > NOW()) ORDER BY expires_at DESC NULLS LAST LIMIT 1", uid);
        Json::Value out; out["active"] = false; out["plan_id"] = ""; out["status"] = "inactive"; out["current_period_end"] = "";
        if (!r.empty()) {
            out["active"] = true; out["plan_id"] = r[0]["plan_id"].as<std::string>(); out["status"] = r[0]["status"].as<std::string>();
            if (!r[0]["expires_at"].isNull()) out["current_period_end"] = r[0]["expires_at"].as<std::string>();
        }
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void PaymentController::cancelSubscription(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        auto db = g_db;
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        // P1: both writes in one transaction — a crash between them previously
        // left subscriptions cancelled while the merchant stayed premium (or vice versa).
        try {
            auto trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("UPDATE subscriptions SET status='cancelled' WHERE user_id=$1 AND status='active'", uid);
                trx->execSqlSync("UPDATE merchants SET has_subscription=false, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", uid);
            } catch (...) { try { trx->rollback(); } catch (...) {} throw; }
            trx.reset(); // commit on successful destruction
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
        Json::Value out; out["active"] = false; out["status"] = "cancelled"; out["plan_id"] = "";
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void PaymentController::webhook(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string payload = std::string(req->getBody());
    const std::string transmissionId = req->getHeader("PAYPAL-TRANSMISSION-ID");
    const std::string certUrl = req->getHeader("PAYPAL-CERT-URL");
    const std::string transmissionSig = req->getHeader("PAYPAL-TRANSMISSION-SIG");
    const std::string transmissionTime = req->getHeader("PAYPAL-TRANSMISSION-TIME");
    const std::string webhookId = env("PAYPAL_WEBHOOK_ID");
    if (payload.empty() || transmissionId.empty() || certUrl.empty() || transmissionSig.empty() || transmissionTime.empty() || webhookId.empty()) {
        cb(errorResponse(drogon::k400BadRequest, "invalid_webhook")); return;
    }
    // P1: reject replayed webhooks whose transmission timestamp is stale (±300s).
    if (!paypalTransmissionFresh(transmissionTime)) {
        cb(errorResponse(drogon::k400BadRequest, "stale_webhook")); return;
    }

    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [payload, transmissionId, certUrl, transmissionSig, transmissionTime, webhookId]() {
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        Json::Value verify;
        verify["auth_algo"] = "SHA256withRSA";
        verify["cert_url"] = certUrl;
        verify["transmission_id"] = transmissionId;
        verify["transmission_sig"] = transmissionSig;
        verify["transmission_time"] = transmissionTime;
        verify["webhook_id"] = webhookId;
        Json::Value event; std::string errs; std::istringstream is(payload);
        if (!Json::parseFromStream(Json::CharReaderBuilder(), is, &event, &errs)) return errorResponse(drogon::k400BadRequest, "invalid_json");
        verify["webhook_event"] = event;
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        auto vr = http.postJson(paypalBase() + "/v1/notifications/verify-webhook-signature", Json::writeString(wb, verify), token, true);
        if (vr.code < 200 || vr.code >= 300) return errorResponse(drogon::k502BadGateway, "webhook_verification_failed");
        Json::Value v; std::istringstream vis(vr.body); if (!Json::parseFromStream(Json::CharReaderBuilder(), vis, &v, &errs) || v.get("verification_status", "").asString() != "SUCCESS") return errorResponse(drogon::k401Unauthorized, "invalid_webhook_signature");

        const std::string eventId = event.get("id", "").asString();
        if (eventId.empty()) return errorResponse(drogon::k400BadRequest, "missing_event_id");
        const std::string eventType = event.get("event_type", "").asString();
        std::string orderId;
        const auto resource = event.get("resource", Json::Value(Json::objectValue));
        if (resource.isMember("supplementary_data") && resource["supplementary_data"].isMember("related_ids")) {
            orderId = resource["supplementary_data"]["related_ids"].get("order_id", "").asString();
        }
        if (orderId.empty()) orderId = resource.get("id", "").asString();

        auto db = g_db;
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        try {
            auto trx = db->newTransaction();
            auto already = trx->execSqlSync("SELECT id FROM payments WHERE paypal_event_id=$1", eventId);
            if (!already.empty()) return drogon::HttpResponse::newHttpResponse();

            std::string userId;
            std::string planId = "premium_monthly";
            if (!orderId.empty()) {
                auto pending = trx->execSqlSync(
                    "SELECT user_id,plan_id FROM subscriptions WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1", orderId);
                if (!pending.empty()) {
                    userId = pending[0]["user_id"].as<std::string>();
                    planId = pending[0]["plan_id"].as<std::string>();
                }
            }
            if (userId.empty() || orderId.empty()) {
                // Root-cause fix: never silently drop a verified webhook.
                // For CAPTURE events resource.id is a capture ID (not the order
                // ID), so the subscription lookup can miss even for legitimate
                // money. Log for manual reconciliation instead of vanishing.
                LOG_ERROR << "PayPal webhook unmatched: event=" << eventId
                          << " type=" << eventType << " orderOrCapture=" << orderId;
                trx->rollback();
                return drogon::HttpResponse::newHttpResponse();
            }
            // Refunds/reversals/denials must revoke the subscription.
            if (eventType == "PAYMENT.CAPTURE.REFUNDED" || eventType == "PAYMENT.CAPTURE.REVERSED" ||
                eventType == "PAYMENT.CAPTURE.DENIED" || eventType == "CHECKOUT.ORDER.CANCELLED") {
                trx->execSqlSync("UPDATE subscriptions SET status='cancelled' WHERE paypal_order_id=$1 AND status='active'", orderId);
                trx->execSqlSync("UPDATE subscriptions SET status='cancelled' WHERE user_id=$1 AND status='active'", userId);
                Json::Value ack; ack["ok"]=true;
                return HttpResponse::newHttpJsonResponse(ack);
            }
            double amountVal = 0; std::string currencyVal = env("PAYPAL_CURRENCY", "USD");
            try {
                if (resource.isMember("amount") && resource["amount"].isObject()) {
                    amountVal = std::stod(resource["amount"].get("value","0").asString());
                    currencyVal = resource["amount"].get("currency_code", currencyVal).asString();
                } else if (resource.isMember("purchase_units") && resource["purchase_units"].isArray() && resource["purchase_units"].size()>0) {
                    auto pu = resource["purchase_units"][0];
                    if (pu.isMember("amount")) {
                        amountVal = std::stod(pu["amount"].get("value","0").asString());
                        currencyVal = pu["amount"].get("currency_code", currencyVal).asString();
                    }
                }
            } catch(...) { amountVal = 0; }
            std::string expectedAmt = planAmount(planId);
            double expectedVal = 0; try{ expectedVal = std::stod(expectedAmt);}catch(...){}

            // P15.1 FIX: Fail-closed amount validation — require valid positive amount matching expected plan amount
            if (amountVal <= 0 || expectedVal <= 0 || std::abs(amountVal - expectedVal) > 0.01) {
                LOG_WARN << "PayPal amount invalid or mismatch (rejected): got " << amountVal << " expected " << expectedVal << " plan " << planId;
                trx->rollback(); return drogon::HttpResponse::newHttpResponse();
            }

            // P15.2 FIX: Fail-closed currency validation
            std::string configuredCurrency = env("PAYPAL_CURRENCY", "USD");
            if (currencyVal != configuredCurrency) {
                LOG_WARN << "PayPal currency mismatch (rejected): got " << currencyVal << " expected " << configuredCurrency;
                trx->rollback(); return drogon::HttpResponse::newHttpResponse();
            }
            const std::string status = (eventType == "PAYMENT.CAPTURE.COMPLETED") ? "completed" : (eventType == "CHECKOUT.ORDER.COMPLETED" ? "received" : "received");

            // FIX: Idempotent webhook — if a payment for this order was already
            // successfully activated, skip to prevent permanent activation loss
            // when a second verified event arrives for the same paypal_order_id.
            if (!orderId.empty()) {
                auto existingPay = trx->execSqlSync(
                    "SELECT id FROM payments WHERE paypal_order_id=$1 AND status='completed' LIMIT 1", orderId);
                if (!existingPay.empty()) {
                    return drogon::HttpResponse::newHttpResponse();
                }
            }

            // FIX: ON CONFLICT DO NOTHING handles both paypal_event_id and
            // paypal_order_id unique constraints gracefully. Previously only
            // paypal_event_id was handled — a different event for the same order
            // would hard-fail the insert and permanently lose activation.
            trx->execSqlSync("INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_event_id,paypal_order_id) VALUES ($1,$2,$3,$4,'paypal',$5,$6,$7) ON CONFLICT DO NOTHING",
                             drogon::utils::getUuid(), userId, amountVal, currencyVal, status, eventId, orderId);
            if (status == "completed") {
                trx->execSqlSync("UPDATE subscriptions SET status='cancelled' WHERE user_id=$1 AND status='active'", userId);
                trx->execSqlSync("INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at,expires_at) VALUES ($1,$2,$3,$4,'active',NOW(),NOW()+make_interval(days=>$5))",
                                 drogon::utils::getUuid(), userId, planId, orderId, planDays(planId));
                trx->execSqlSync("UPDATE merchants SET has_subscription=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
            }
        } catch (const std::exception& e) {
            LOG_ERROR << "PayPal webhook transaction failed: " << e.what();
            return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
        }
        return drogon::HttpResponse::newHttpResponse();
    }, std::move(cb));
}