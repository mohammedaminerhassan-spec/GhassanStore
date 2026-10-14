#include "PaymentController.h"
#include "../utils/FastJson.h"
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
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <ctime>
#include <mutex>
#include <condition_variable>
#include <string>
#include <sstream>
#include <unordered_map>
#include <vector>
using namespace drogon;

namespace {
std::string env(const char* k, const std::string& fallback = {}) {
    const char* v = std::getenv(k);
    return v ? std::string(v) : fallback;
}

drogon::orm::DbClientPtr dbClient() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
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

bool paypalCertUrlAllowed(const std::string& url) {
    return url.rfind("https://api.paypal.com/", 0) == 0 ||
           url.rfind("https://api-m.paypal.com/", 0) == 0 ||
           url.rfind("https://api.sandbox.paypal.com/", 0) == 0 ||
           url.rfind("https://api-m.sandbox.paypal.com/", 0) == 0;
}

bool validPaypalOrderId(const std::string& s) {
    if (s.empty() || s.size() > 64) return false;
    for (char c : s) {
        const bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                        (c >= '0' && c <= '9') || c == '-' || c == '_';
        if (!ok) return false;
    }
    return true;
}

long long parseCents(const std::string& v) {
    if (v.empty() || v.size() > 32) return -1;
    const size_t dot = v.find('.');
    try {
        if (dot == std::string::npos) return std::stoll(v) * 100;
        std::string whole = v.substr(0, dot);
        std::string frac = v.substr(dot + 1);
        if (frac.size() > 2) return -1;
        while (frac.size() < 2) frac.push_back('0');
        const long long w = whole.empty() ? 0 : std::stoll(whole);
        const long long f = std::stoll(frac);
        if (w < 0 || f < 0 || f > 99) return -1;
        return w * 100 + f;
    } catch (...) { return -1; }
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

class WebhookLimiter {
public:
    // PayPal sends a fresh transmission id per delivery, so keying on it alone
    // gives every request its own bucket and limits nothing. Rate limit on the
    // peer (the meaningful axis) and track transmission ids separately purely
    // to reject replays.
    bool allowByPeer(const std::string& peer) { return bucket(peer_, peer, kPeerCap, kPeerWindow); }
    bool allowTransmission(const std::string& tid) {
        if (tid.empty()) return true;
        return bucket(tid_, tid, 3, std::chrono::minutes(10));
    }
private:
    using clock = std::chrono::steady_clock;

    bool bucket(std::unordered_map<std::string, Entry>& map,
                const std::string& key,
                size_t cap,
                std::chrono::seconds window) {
        const auto now = clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        if (++sweep_ % 64 == 0 && map.size() > kMaxKeys) {
            std::vector<std::pair<std::string, clock::time_point>> ages;
            ages.reserve(map.size());
            for (const auto& kv : map) ages.emplace_back(kv.first, kv.second.lastSeen);
            const size_t drop = std::min(map.size() / 4, ages.size());
            if (drop > 0) {
                std::nth_element(ages.begin(), ages.begin() + drop, ages.end(),
                                  [](const auto& a, const auto& b) { return a.second < b.second; });
                for (size_t i = 0; i < drop; ++i) map.erase(ages[i].first);
            }
        }
        auto& e = map[key];
        e.lastSeen = now;
        e.hits.erase(std::remove_if(e.hits.begin(), e.hits.end(),
                        [&](const auto& t) { return now - t > window; }),
                    e.hits.end());
        if (e.hits.size() >= cap) return false;
        e.hits.push_back(now);
        return true;
    }

    struct Entry {
        std::vector<clock::time_point> hits;
        clock::time_point lastSeen = clock::now();
    };

    static constexpr size_t kMaxKeys = 20000;
    static constexpr size_t kPeerCap = 120;
    static constexpr std::chrono::seconds kPeerWindow{600};

    std::mutex mtx_;
    size_t sweep_ = 0;
    std::unordered_map<std::string, Entry> peer_;
    std::unordered_map<std::string, Entry> tid_;
};

bool webhookRateLimit(const HttpRequestPtr& req) {
    static WebhookLimiter limiter;
    // peerAddr() is the nginx container for every request in this deployment, so
    // keying on it would turn the per-peer cap into one platform-wide cap and
    // start rejecting legitimate webhooks. Prefer the forwarded client address,
    // matching AuthController::clientIp.
    std::string peer = req->peerAddr().toIp();
    const std::string fwd = req->getHeader("X-Forwarded-For");
    if (!fwd.empty()) {
        const auto comma = fwd.find(',');
        peer = fwd.substr(0, comma == std::string::npos ? fwd.size() : comma);
    }
    if (peer.empty()) peer = "unknown";
    if (!limiter.allowByPeer(peer)) return false;
    return limiter.allowTransmission(req->getHeader("PAYPAL-TRANSMISSION-ID"));
}

std::string paypalAccessToken(::utils::HttpClient& http) {

    static std::mutex tokenMtx;
    static std::string cachedToken;
    static std::chrono::steady_clock::time_point tokenExpiry{};
    static std::mutex refreshMtx;
    static std::condition_variable refreshCv;
    static bool refreshing = false;
    {
        std::lock_guard<std::mutex> lk(tokenMtx);
        if (!cachedToken.empty() &&
            tokenExpiry > std::chrono::steady_clock::now() + std::chrono::seconds(60)) {
            return cachedToken;
        }
    }
    {
        std::unique_lock<std::mutex> lk(refreshMtx);
        if (!refreshing) {
            refreshing = true;
            lk.unlock();
            std::string result;

            const auto id = env("PAYPAL_CLIENT_ID");
            const auto secret = env("PAYPAL_SECRET");
            if (!id.empty() && !secret.empty()) {
                const auto auth = base64(id + ":" + secret);
                auto r = http.postJsonWithHeaders(
                    paypalBase() + "/v1/oauth2/token",
                    "grant_type=client_credentials",
                    {"Accept: application/json", "Accept-Language: en_US",
                     "Authorization: Basic " + auth,
                     "Content-Type: application/x-www-form-urlencoded"});
                if (r.code >= 200 && r.code < 300) {
                    Json::Value j; std::string errs; Json::CharReaderBuilder rb;
                    std::istringstream is(r.body);
                    if (::utils::parseFast(r.body, j)) {
                        const std::string token = j.get("access_token", "").asString();
                        long expiresIn = 0;
                        try {
                            if (j.isMember("expires_in")) {
                                if (j["expires_in"].isInt() || j["expires_in"].isUInt() || j["expires_in"].isInt64())
                                    expiresIn = static_cast<long>(j["expires_in"].asInt64());
                                else
                                    expiresIn = std::stol(j["expires_in"].asString());
                            }
                        } catch (...) { expiresIn = 0; }
                        if (expiresIn <= 0) expiresIn = 8 * 3600;
                        if (expiresIn < 120) expiresIn = 120;
                        if (expiresIn > 24 * 3600) expiresIn = 24 * 3600;
                        const long effectiveTtl = expiresIn - 60;
                        if (!token.empty()) {
                            std::lock_guard<std::mutex> wlk(tokenMtx);
                            cachedToken = token;
                            tokenExpiry = std::chrono::steady_clock::now() + std::chrono::seconds(effectiveTtl);
                            result = token;
                        }
                    }
                }
            }
            {
                std::lock_guard<std::mutex> wlk(refreshMtx);
                refreshing = false;
            }
            refreshCv.notify_all();
            return result;
        }
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(20);
        while (refreshing) {
            if (refreshCv.wait_until(lk, deadline) == std::cv_status::timeout) break;
        }
    }
    {
        std::lock_guard<std::mutex> lk(tokenMtx);
        if (!cachedToken.empty() &&
            tokenExpiry > std::chrono::steady_clock::now() + std::chrono::seconds(60))
            return cachedToken;
    }
    return {};
}

bool paypalTransmissionFresh(const std::string& isoUtc, long toleranceSec = 300) {
    if (isoUtc.empty() || isoUtc.size() > 64) return false;
    int Y = 0, M = 0, D = 0, h = 0, m = 0, s = 0;
    if (std::sscanf(isoUtc.c_str(), "%4d-%2d-%2dT%2d:%2d:%2dZ", &Y, &M, &D, &h, &m, &s) != 6) return false;
    if (M < 1 || M > 12 || D < 1 || D > 31 || h < 0 || h > 23 || m < 0 || m > 59 || s < 0 || s > 60) return false;
    if (Y < 2020 || Y > 2100) return false;
    std::tm tm{};
    tm.tm_year = Y - 1900; tm.tm_mon = M - 1; tm.tm_mday = D;
    tm.tm_hour = h; tm.tm_min = m; tm.tm_sec = s;
#ifdef _WIN32
    const std::time_t t = _mkgmtime(&tm);
#else
    const std::time_t t = timegm(&tm);
#endif
    if (t == static_cast<std::time_t>(-1)) return false;
    const std::time_t now = std::time(nullptr);
    if (now == static_cast<std::time_t>(-1)) return false;
    const long long diff = std::llabs(static_cast<long long>(now) - static_cast<long long>(t));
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
        bool valid = !price.empty() && price.size() <= 16;
        size_t dots = 0;
        for (char c : price) {
            if (c == '.') { if (++dots > 1) { valid = false; break; } }
            else if (c < '0' || c > '9') { valid = false; break; }
        }
        if (!valid) { LOG_ERROR << "Invalid PayPal amount for plan " << id; return; }
        p["id"] = id; p["name"] = name; p["price"] = price; p["currency"] = env("PAYPAL_CURRENCY", "USD"); p["interval"] = interval;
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

    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, plan, amount]() {
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        Json::Value payload;
        payload["intent"] = "CAPTURE";
        Json::Value unit;
        unit["reference_id"] = uid;
        unit["custom_id"] = uid;
        Json::Value value; value["currency_code"] = env("PAYPAL_CURRENCY", "USD"); value["value"] = amount;
        unit["amount"] = value;
        Json::Value units(Json::arrayValue); units.append(unit); payload["purchase_units"] = units;
        Json::Value appCtx;
                appCtx["brand_name"] = "GhassanStore";
        appCtx["user_action"] = "PAY_NOW";

        auto joinUrl = [](const std::string& base, const std::string& path) {
            if (base.empty()) return path;
            return base.back() == '/' ? base + path : base + "/" + path;
        };
        appCtx["return_url"] = env("PAYPAL_RETURN_URL", joinUrl(env("BASE_URL", ""), "payment/success"));
        appCtx["cancel_url"] = env("PAYPAL_CANCEL_URL", joinUrl(env("BASE_URL", ""), "payment/cancel"));
        payload["application_context"] = appCtx;
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        auto r = http.postJson(paypalBase() + "/v2/checkout/orders", Json::writeString(wb, payload), token, true);
        if (r.code < 200 || r.code >= 300) {
            try { LOG_ERROR << "PayPal create-order failed: HTTP " << r.code; } catch (...) {}
            return errorResponse(drogon::k502BadGateway, "paypal_create_order_failed");
        }
        Json::Value body; std::string errs; std::istringstream is(r.body);
        if (!::utils::parseFast(r.body, body)) return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
        const std::string createdOrderId = body.get("id", "").asString();
        if (!validPaypalOrderId(createdOrderId)) return errorResponse(drogon::k502BadGateway, "paypal_order_id_missing");

        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        try {
            auto trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                trx->execSqlSync(
                    "DELETE FROM subscriptions WHERE user_id=$1 AND status='pending'", uid);
                trx->execSqlSync(
                    "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at) "
                    "VALUES ($1,$2,$3,$4,'pending',NOW())",
                    drogon::utils::getUuid(), uid, plan, createdOrderId);
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            trx.reset();
        } catch (const std::exception& e) {
            try { LOG_ERROR << "PayPal subscription insert failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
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
    if (!validPaypalOrderId(orderId)) { cb(errorResponse(drogon::k400BadRequest, "invalid_order_id")); return; }

    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, orderId]() {
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");

        std::string planId;
        {
            try {
                auto ownership = db->execSqlSync(
                    "SELECT plan_id FROM subscriptions WHERE user_id=$1 AND paypal_order_id=$2 "
                    "AND status='pending' LIMIT 1", uid, orderId);
                if (ownership.empty()) return errorResponse(drogon::k403Forbidden, "order_not_owned");
                planId = ownership[0]["plan_id"].as<std::string>();
            } catch (const std::exception& e) {
                try { LOG_ERROR << "payments/capture ownership check failed: " << e.what(); } catch (...) {}
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            } catch (...) {
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            }
        }

        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");

        auto r = http.postJson(paypalBase() + "/v2/checkout/orders/" + orderId + "/capture", "{}", token, true);
        if (r.code < 200 || r.code >= 300) return errorResponse(drogon::k502BadGateway, "paypal_capture_failed");
        Json::Value body; std::string errs; std::istringstream is(r.body);
        if (!::utils::parseFast(r.body, body))
            return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");

        const std::string status = body.get("status", "").asString();
        Json::Value out;
        out["success"] = (status == "COMPLETED");
        out["status"] = status;
        out["authoritative"] = true;

        if (status != "COMPLETED") {
            out["message"] = "paypal_order_not_completed";
            return drogon::HttpResponse::newHttpJsonResponse(out);
        }

        long long capturedCents = -1;
        std::string capturedCurrency;
        bool shapeOk = false;
        try {
            const auto& units = body["purchase_units"];
            if (units.isArray() && !units.empty()) {
                const auto& pu = units[0];
                capturedCents = parseCents(pu["amount"].get("value", "").asString());
                capturedCurrency = pu["amount"].get("currency_code", "").asString();
                const std::string ref = pu["reference_id"].asString();
                shapeOk = (ref == uid);
                if (pu["custom_id"].isString() && pu["custom_id"].asString() == uid) shapeOk = true;
            }
        } catch (...) { shapeOk = false; }

        const long long expectedCents = parseCents(planAmount(planId));
        const std::string expectedCurrency = env("PAYPAL_CURRENCY", "USD");

        if (!shapeOk || capturedCents <= 0 || expectedCents <= 0 ||
            capturedCents != expectedCents || capturedCurrency != expectedCurrency) {
            try {
                LOG_ERROR << "PayPal capture rejected: order=" << orderId
                          << " amount=" << capturedCents << " expected=" << expectedCents
                          << " currency=" << capturedCurrency << " ref_ok=" << (shapeOk ? 1 : 0);
            } catch (...) {}
            out["success"] = false;
            out["message"] = "capture_verification_failed";
            out["authoritative"] = true;
            return drogon::HttpResponse::newHttpJsonResponse(out);
        }

        try {
            auto trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                const auto already = trx->execSqlSync(
                    "SELECT 1 FROM payments WHERE paypal_order_id=$1 AND status='completed' LIMIT 1", orderId);
                if (!already.empty()) { trx.reset(); out["message"] = "already_completed"; return drogon::HttpResponse::newHttpJsonResponse(out); }

                trx->execSqlSync(
                    "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_order_id) "
                    "VALUES ($1,$2,$3,$4,'paypal','completed',$5) ON CONFLICT DO NOTHING",
                    drogon::utils::getUuid(), uid, centsToStr(capturedCents), capturedCurrency, orderId);

                trx->execSqlSync(
                    "DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending','cancelled')", uid);
                trx->execSqlSync(
                    "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at,expires_at) "
                    "VALUES ($1,$2,$3,$4,'active',NOW(),NOW()+make_interval(days=>$5))",
                    drogon::utils::getUuid(), uid, planId, orderId, planDays(planId));
                trx->execSqlSync(
                    "UPDATE merchants SET has_subscription=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", uid);
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            trx.reset();
        } catch (const std::exception& e) {
            try { LOG_ERROR << "PayPal capture activation failed: " << e.what(); } catch (...) {}
            out["success"] = false;
            out["message"] = "activation_failed";
            return drogon::HttpResponse::newHttpJsonResponse(out);
        } catch (...) {
            out["success"] = false;
            out["message"] = "activation_failed";
            return drogon::HttpResponse::newHttpJsonResponse(out);
        }

        out["message"] = "payment_completed";
        out["plan_id"] = planId;
        return drogon::HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void PaymentController::subscriptionStatus(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        try {
            auto r = db->execSqlSync(
                "SELECT plan_id,status,expires_at FROM subscriptions WHERE user_id=$1 AND status='active' "
                "AND (expires_at IS NULL OR expires_at > NOW()) ORDER BY expires_at DESC NULLS LAST LIMIT 1", uid);
            Json::Value out;
            out["active"] = false; out["plan_id"] = ""; out["status"] = "inactive"; out["current_period_end"] = "";
            if (!r.empty()) {
                out["active"] = true;
                out["plan_id"] = r[0]["plan_id"].as<std::string>();
                out["status"] = r[0]["status"].as<std::string>();
                if (!r[0]["expires_at"].isNull()) out["current_period_end"] = r[0]["expires_at"].as<std::string>();
            }
            return drogon::HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            try { LOG_ERROR << "payments/subscription/status failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
    }, std::move(cb));
}

void PaymentController::cancelSubscription(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");

        try {
            auto trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                trx->execSqlSync("DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending')", uid);
                trx->execSqlSync(
                    "UPDATE merchants SET has_subscription=false, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", uid);
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            trx.reset();
        } catch (const std::exception& e) {
            try { LOG_ERROR << "payments/subscription/cancel failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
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

    if (transmissionId.size() > 128 || transmissionSig.size() > 1024 ||
        transmissionTime.size() > 64 || certUrl.size() > 256) {
        cb(errorResponse(drogon::k400BadRequest, "invalid_webhook"));
        return;
    }
    if (payload.empty() || payload.size() > 262144 ||
        transmissionId.empty() || certUrl.empty() || transmissionSig.empty() ||
        transmissionTime.empty() || webhookId.empty()) {
        cb(errorResponse(drogon::k400BadRequest, "invalid_webhook"));
        return;
    }
    if (!paypalCertUrlAllowed(certUrl)) {
        cb(errorResponse(drogon::k400BadRequest, "invalid_webhook"));
        return;
    }
    if (!paypalTransmissionFresh(transmissionTime)) {
        cb(errorResponse(drogon::k400BadRequest, "stale_webhook"));
        return;
    }
    if (!webhookRateLimit(req)) {
        cb(errorResponse(drogon::k429TooManyRequests, "webhook_rate_limited"));
        return;
    }

    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [payload, transmissionId, certUrl, transmissionSig, transmissionTime, webhookId]() {
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");

        Json::Value event; std::string errs; std::istringstream is(payload);
        if (!::utils::parseFast(payload, event) || !event.isObject())
            return errorResponse(drogon::k400BadRequest, "invalid_json");

        Json::Value verify;
        verify["auth_algo"] = "SHA256withRSA";
        verify["cert_url"] = certUrl;
        verify["transmission_id"] = transmissionId;
        verify["transmission_sig"] = transmissionSig;
        verify["transmission_time"] = transmissionTime;
        verify["webhook_id"] = webhookId;
        verify["webhook_event"] = event;
        Json::StreamWriterBuilder wb; wb["indentation"] = "";
        auto vr = http.postJson(paypalBase() + "/v1/notifications/verify-webhook-signature",
                                Json::writeString(wb, verify), token, true);
        if (vr.code < 200 || vr.code >= 300) {
            try { LOG_ERROR << "PayPal webhook verify transport failure: HTTP " << vr.code; } catch (...) {}
            return errorResponse(drogon::k502BadGateway, "webhook_verification_failed");
        }
        Json::Value v; std::string verrs; std::istringstream vis(vr.body);
        if (!::utils::parseFast(vr.body, v) ||
            v.get("verification_status", "").asString() != "SUCCESS") {
            try { LOG_ERROR << "PayPal webhook signature REJECTED transmission=" << transmissionId; } catch (...) {}
            return errorResponse(drogon::k401Unauthorized, "invalid_webhook_signature");
        }

        const std::string eventId = event.get("id", "").asString();
        if (eventId.empty() || eventId.size() > 128) return errorResponse(drogon::k400BadRequest, "missing_event_id");
        const std::string eventType = event.get("event_type", "").asString();

        std::string orderId;
        const auto resource = event.get("resource", Json::Value(Json::objectValue));
        if (resource.isMember("supplementary_data") && resource["supplementary_data"].isMember("related_ids")) {
            orderId = resource["supplementary_data"]["related_ids"].get("order_id", "").asString();
        }
        if (orderId.empty()) orderId = resource.get("id", "").asString();
        if (!orderId.empty() && orderId.size() > 64) return drogon::HttpResponse::newHttpResponse();

        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");

        try {
            auto trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try { trx->execSqlSync("SET LOCAL statement_timeout='30s'"); } catch (...) {}

            const auto already = trx->execSqlSync("SELECT id FROM payments WHERE paypal_event_id=$1", eventId);
            if (!already.empty()) { try { trx->rollback(); } catch (...) {} return drogon::HttpResponse::newHttpResponse(); }

            std::string userId, planId;
            if (!orderId.empty()) {
                auto pending = trx->execSqlSync(
                    "SELECT user_id,plan_id FROM subscriptions WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1",
                    orderId);
                if (!pending.empty()) {
                    userId = pending[0]["user_id"].as<std::string>();
                    planId = pending[0]["plan_id"].as<std::string>();
                }
            }
            if (userId.empty() || orderId.empty()) {
                try { LOG_ERROR << "PayPal webhook unmatched: event=" << eventId
                                << " type=" << eventType << " ref=" << orderId; } catch (...) {}
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }

            if (eventType == "PAYMENT.CAPTURE.REFUNDED" || eventType == "PAYMENT.CAPTURE.REVERSED" ||
                eventType == "PAYMENT.CAPTURE.DENIED" || eventType == "CHECKOUT.ORDER.CANCELLED") {
                trx->execSqlSync("DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending')", userId);
                trx->execSqlSync(
                    "UPDATE merchants SET has_subscription=false, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
                trx->execSqlSync(
                    "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_event_id,paypal_order_id) "
                    "VALUES ($1,$2,'0.00',$3,'paypal','refunded',$4,$5) ON CONFLICT DO NOTHING",
                    drogon::utils::getUuid(), userId, env("PAYPAL_CURRENCY", "USD"), eventId, orderId);
                trx.reset();
                Json::Value ack; ack["ok"] = true;
                return HttpResponse::newHttpJsonResponse(ack);
            }

            if (eventType != "PAYMENT.CAPTURE.COMPLETED" && eventType != "CHECKOUT.ORDER.COMPLETED") {
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }

            long long amountCents = -1;
            std::string currencyVal = env("PAYPAL_CURRENCY", "USD");
            try {
                if (resource.isMember("amount") && resource["amount"].isObject()) {
                    amountCents = parseCents(resource["amount"].get("value", "").asString());
                    currencyVal = resource["amount"].get("currency_code", currencyVal).asString();
                } else if (resource.isMember("purchase_units") && resource["purchase_units"].isArray() &&
                           resource["purchase_units"].size() > 0) {
                    auto pu = resource["purchase_units"][0];
                    if (pu.isMember("amount")) {
                        amountCents = parseCents(pu["amount"].get("value", "").asString());
                        currencyVal = pu["amount"].get("currency_code", currencyVal).asString();
                    }
                }
            } catch (...) { amountCents = -1; }

            const long long expectedCents = parseCents(planAmount(planId));
            if (amountCents <= 0 || expectedCents <= 0 || amountCents != expectedCents) {
                try { LOG_ERROR << "PayPal amount mismatch REJECTED: plan=" << planId
                                << " got=" << amountCents << " expected=" << expectedCents; } catch (...) {}
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }
            const std::string configuredCurrency = env("PAYPAL_CURRENCY", "USD");
            if (currencyVal != configuredCurrency) {
                try { LOG_ERROR << "PayPal currency mismatch REJECTED: got=" << currencyVal
                                << " expected=" << configuredCurrency; } catch (...) {}
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }

            const auto existingPay = trx->execSqlSync(
                "SELECT id FROM payments WHERE paypal_order_id=$1 AND status='completed' LIMIT 1", orderId);
            if (!existingPay.empty()) {
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }

            trx->execSqlSync(
                "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_event_id,paypal_order_id) "
                "VALUES ($1,$2,$3,$4,'paypal','completed',$5,$6) ON CONFLICT DO NOTHING",
                drogon::utils::getUuid(), userId, centsToStr(amountCents), currencyVal, eventId, orderId);

            trx->execSqlSync("DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending')", userId);
            trx->execSqlSync(
                "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at,expires_at) "
                "VALUES ($1,$2,$3,$4,'active',NOW(),NOW()+make_interval(days=>$5))",
                drogon::utils::getUuid(), userId, planId, orderId, planDays(planId));
            trx->execSqlSync(
                "UPDATE merchants SET has_subscription=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);

            trx.reset();
        } catch (const std::exception& e) {
            try { LOG_ERROR << "PayPal webhook transaction failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
        } catch (...) {
            return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
        }
        return drogon::HttpResponse::newHttpResponse();
    }, std::move(cb));
}
