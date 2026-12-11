#include "PaymentController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/HttpClient.h"
#include "../utils/ClientIp.h"
#include "../utils/RequestOffload.h"
#include "../utils/WorkerPools.h"
#include <drogon/utils/Utilities.h>
#include <openssl/evp.h>
#include <cstdlib>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <ctime>
#include <mutex>
#include <future>
#include <limits>
#include <condition_variable>
#include <string>
#include <unordered_map>
#include <vector>
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
#include "../utils/Config.h"
using namespace drogon;
namespace {
std::string env(const char* k, const std::string& fallback = {}) {
    const char* v = std::getenv(k);
    return (v && *v) ? std::string(v) : fallback;
}
// Dev/test only: simulates PayPal create+capture with no charge so the
// subscription/AI unlock flow can be exercised end-to-end. Every fake call
// is logged at WARN. NEVER set this in a real production deployment.
bool paypalFakeMode() {
    const std::string v = env("PAYPAL_FAKE_MODE", "");
    const bool fake = v == "1" || v == "true" || v == "TRUE";
    if (!fake) return false;
    // Defense in depth (main.cc also refuses to boot with this in prod):
    // fake captures are only ever allowed in dev/staging — an unset or
    // production ENV, a live PayPal mode, a live API host, or a managed
    // cloud deployment all refuse, so a stray env file can never turn
    // real checkouts into free upgrades.
    const std::string envName = env("ENV", "prod");
    if (envName != "dev" && envName != "staging") return false;
    if (env("PAYPAL_MODE", "") == "live") return false;
    if (::utils::strictEnvBool("RENDER") || ::utils::strictEnvBool("ORACLE_CLOUD")) return false;
    if (env("PAYPAL_BASE_URL", "").find("api-m.paypal.com") != std::string::npos) return false;
    return true;
}
drogon::orm::DbClientPtr dbClient() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
// Commits via Drogon's async commit and blocks the (worker) thread until
// PostgreSQL confirms, so clients/PayPal are never told "done" before the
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
    const std::string def = mode == "live" ? "https://api-m.paypal.com"
                                           : "https://api-m.sandbox.paypal.com";
    std::string v = env("PAYPAL_BASE_URL", def);
    while (!v.empty() && v.back() == '/') v.pop_back();
    const bool ok = v == "https://api-m.paypal.com" || v == "https://api-m.sandbox.paypal.com" ||
                    v == "https://api.paypal.com" || v == "https://api.sandbox.paypal.com";
    if (!ok) {
        // A non-PayPal base (e.g. the app's own webhook URL copied in by
        // mistake) turns every token/order call into a self-request 404.
        // Ignore it and fall back to the mode default instead.
        static std::atomic<bool> warned{false};
        if (!warned.exchange(true)) {
            LOG_ERROR << "PAYPAL_BASE_URL is not a PayPal API host; ignoring it and using " << def;
        }
        return def;
    }
    return v;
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
    return ::utils::parseCents(v);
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
    bool allowByPeer(const std::string& peer) { return bucket(peer_, peer, kPeerCap, kPeerWindow); }
    bool allowTransmission(const std::string& tid) {
        if (tid.empty()) return true;
        return bucket(tid_, tid, 3, std::chrono::minutes(10));
    }
private:
    using clock = std::chrono::steady_clock;
    struct Entry {
        std::vector<clock::time_point> hits;
        clock::time_point lastSeen = clock::now();
    };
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
    std::string peer = ::utils::clientAddress(req);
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
            struct ScopeExit {
                std::mutex& mtx;
                std::condition_variable& cv;
                bool& flag;
                ~ScopeExit() {
                    {
                        std::lock_guard<std::mutex> wlk(mtx);
                        flag = false;
                    }
                    cv.notify_all();
                }
            } guard{refreshMtx, refreshCv, refreshing};
            std::string result;
            try {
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
                        if (const auto j = ::utils::JsonIn::parse(r.body)) {
                            const std::string token = (*j).get("access_token", "").asString();
                            long expiresIn = 0;
                            try {
                                if ((*j).isMember("expires_in")) {
                                    const auto ev = (*j)["expires_in"];
                                    if (ev.isIntegral())
                                        expiresIn = static_cast<long>(::utils::asInt64Clamped(ev, 0, 0, 86400));
                                    else
                                        expiresIn = std::stol(ev.asString());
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
            } catch (const std::exception& e) {
                LOG_ERROR << "paypalAccessToken exception: " << e.what();
            } catch (...) {
                LOG_ERROR << "paypalAccessToken unknown exception";
            }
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
bool tryAdmit(std::function<void(const drogon::HttpResponsePtr&)>&cb, ::utils::Governor::Ticket& ticket) {
    if (ticket.admitted()) return true;
    auto r = ::utils::errorResponse(drogon::k503ServiceUnavailable, "overloaded");
    r->addHeader("Retry-After", ::utils::retryAfterFor(ticket.cls()));
    cb(r);
    return false;
}
bool validPlanAmount(const std::string& price) {
    if (price.empty() || price.size() > 16) return false;
    size_t dots = 0;
    for (char c : price) {
        if (c == '.') {
            if (++dots > 1) return false;
        } else if (c < '0' || c > '9') {
            return false;
        }
    }
    try {
        return std::stod(price) > 0;
    } catch (...) {
        return false;
    }
}
std::string authUser(const drogon::HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
drogon::HttpResponsePtr errorResponse(int code, const std::string& msg) {
    auto r = ::utils::jsonError(msg);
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
    ::utils::JsonBuilder out;
    out.beginObj().key("plans").beginArr();
    auto add = [&](const char* id, const char* name, const std::string& price, const char* interval) {
        if (!validPlanAmount(price)) { LOG_ERROR << "Invalid PayPal amount for plan " << id; return; }
        double numericPrice = 0.0;
        try { numericPrice = std::stod(price); } catch (...) { LOG_ERROR << "Invalid PayPal numeric amount for plan " << id; return; }
        out.beginObj().strField("id", id).strField("name", name).numField("price", numericPrice).strField("currency", env("PAYPAL_CURRENCY", "USD")).strField("interval", interval)
           .key("features").beginArr().endArr().endObj();
    };
    add("premium_monthly", "Premium Monthly", planAmount("premium_monthly"), "month");
    add("premium_yearly", "Gold Yearly", planAmount("premium_yearly"), "year");
    out.endArr().endObj();
    cb(::utils::jsonResponse(std::move(out)));
}
void PaymentController::createOrder(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Normal};
    if (!tryAdmit(cb, admission)) return;
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    auto j = ::utils::JsonIn::parseBody(req);
    const std::string plan = j ? (*j).get("plan_id", "").asStringSafe() : "";
    const std::string amount = planAmount(plan);
    if (amount.empty() || !validPlanAmount(amount)) { cb(errorResponse(drogon::k400BadRequest, "invalid_plan")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, plan, amount]() {
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        {
            long long hits = 0;
            const bool counted = ::utils::RedisCache::instance().incrWithTtl("pay:create:" + uid, 3600, hits) ||
                                 ::utils::RedisCache::instance().incrLocalWithTtl("pay:create:" + uid, 3600, hits);
            if (!counted || hits > 20) return errorResponse(drogon::k429TooManyRequests, "paypal_rate_limited");
        }
        const bool fakeMode = paypalFakeMode();
        ::utils::HttpClient http;
        const auto token = fakeMode ? std::string("fake") : paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        auto joinUrl = [](const std::string& base, const std::string& path) {
            if (base.empty()) return path;
            return base.back() == '/' ? base + path : base + "/" + path;
        };
        ::utils::JsonBuilder payloadB;
        payloadB.beginObj().strField("intent", "CAPTURE")
            .key("purchase_units").beginArr().beginObj()
            .strField("reference_id", uid).strField("custom_id", uid)
            .key("amount").beginObj().strField("currency_code", env("PAYPAL_CURRENCY", "USD")).strField("value", amount).endObj()
            .endObj().endArr()
            .key("application_context").beginObj().strField("brand_name", "GhassanStore").strField("user_action", "PAY_NOW")
            .strField("return_url", env("PAYPAL_RETURN_URL", joinUrl(env("BASE_URL", ""), "payment/success")))
            .strField("cancel_url", env("PAYPAL_CANCEL_URL", joinUrl(env("BASE_URL", ""), "payment/cancel"))).endObj()
            .endObj();
        const std::string payloadStr = payloadB.take();
        std::string createdOrderId;
        std::string statusStr = "CREATED";
        std::string approval;
        if (fakeMode) {
            std::string uuidHex;
            for (char ch : drogon::utils::getUuid()) {
                if (ch != '-') uuidHex.push_back(static_cast<char>(std::toupper(static_cast<unsigned char>(ch))));
            }
            createdOrderId = "FAKE" + uuidHex;
            approval = "ghassanstore://payment/success?orderId=" + createdOrderId;
            LOG_WARN << "PAYPAL_FAKE_MODE: simulated PayPal order created (no charge)";
        } else {
            auto r = http.postJson(paypalBase() + "/v2/checkout/orders", payloadStr, token, true);
            if (r.code < 200 || r.code >= 300) {
                try { LOG_ERROR << "PayPal create-order failed: HTTP " << r.code; } catch (...) {}
                return errorResponse(drogon::k502BadGateway, "paypal_create_order_failed");
            }
            const auto doc = ::utils::JsonIn::parse(r.body);
            if (!doc) return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
            createdOrderId = (*doc).get("id", "").asString();
            if (!validPaypalOrderId(createdOrderId)) return errorResponse(drogon::k502BadGateway, "paypal_order_id_missing");
            statusStr = (*doc).get("status", "CREATED").asString();
            if (const auto links = (*doc).get("links"); links.isArray()) {
                for (const auto& link : links) {
                    if (link.get("rel", "").asString() == "approve") { approval = link.get("href", "").asString(); break; }
                }
            }
            if (approval.empty())
                return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
        }
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                trx->execSqlSync(
                    "DELETE FROM subscriptions WHERE user_id=$1 AND status='pending'", uid);
                trx->execSqlSync(
                    "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at) "
                    "VALUES ($1,$2,$3,$4,'pending',NOW())",
                    drogon::utils::getUuid(), uid, plan, createdOrderId);
                // Persist the quoted amount now: capture/webhook must compare
                // against what the buyer approved, not a later env change.
                trx->execSqlSync(
                    "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_order_id) "
                    "VALUES ($1,$2,$3,$4,'paypal','pending',$5) ON CONFLICT DO NOTHING",
                    drogon::utils::getUuid(), uid, amount,
                    env("PAYPAL_CURRENCY", "USD"), createdOrderId);
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            if (!commitAndWait(trx)) {
                LOG_ERROR << "PayPal create commit FAILED order=" << createdOrderId << " (PayPal order may be orphaned; reconcile)";
                return errorResponse(drogon::k503ServiceUnavailable, "commit_failed");
            }
        } catch (const std::exception& e) {
            try { LOG_ERROR << "PayPal subscription insert failed order=" << createdOrderId << ": " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
        ::utils::JsonBuilder out;
        out.beginObj().strField("order_id", createdOrderId).strField("status", statusStr).strField("approval_url", approval).endObj();
        return ::utils::jsonResponse(std::move(out));
    }, std::move(cb), std::move(admission));
}
void PaymentController::captureOrder(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Normal};
    if (!tryAdmit(cb, admission)) return;
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    auto j = ::utils::JsonIn::parseBody(req);
    const std::string orderId = j ? (*j).get("order_id", "").asStringSafe() : "";
    if (orderId.empty()) { cb(errorResponse(drogon::k400BadRequest, "missing_order_id")); return; }
    if (!validPaypalOrderId(orderId)) { cb(errorResponse(drogon::k400BadRequest, "invalid_order_id")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [uid, orderId]() {
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        {
            long long hits = 0;
            const bool counted = ::utils::RedisCache::instance().incrWithTtl("pay:capture:" + uid, 3600, hits) ||
                                 ::utils::RedisCache::instance().incrLocalWithTtl("pay:capture:" + uid, 3600, hits);
            if (!counted || hits > 60) return errorResponse(drogon::k429TooManyRequests, "paypal_rate_limited");
        }
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        std::string planId;
        {
            try {
                auto ownership = db->execSqlSync(
                    "SELECT plan_id FROM subscriptions WHERE user_id=$1 AND paypal_order_id=$2 "
                    "AND status IN ('pending','active') LIMIT 1", uid, orderId);
                if (ownership.empty()) return errorResponse(drogon::k403Forbidden, "order_not_owned");
                planId = ownership[0]["plan_id"].as<std::string>();
            } catch (const std::exception& e) {
                try { LOG_ERROR << "payments/capture ownership check failed: " << e.what(); } catch (...) {}
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            } catch (...) {
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            }
        }
        // Retry idempotency: a client retry after a successful capture must
        // not call PayPal again (a second capture fails at PayPal and would
        // surface as paypal_capture_failed instead of already_completed).
        try {
            auto done = db->execSqlSync(
                "SELECT 1 FROM payments WHERE paypal_order_id=$1 AND user_id=$2 AND status='completed' LIMIT 1",
                orderId, uid);
            if (!done.empty()) {
                ::utils::JsonBuilder out;
                out.beginObj().boolField("success", true).strField("status", "COMPLETED").boolField("authoritative", true).strField("message", "already_completed").strField("plan_id", planId).endObj();
                return ::utils::jsonResponse(std::move(out));
            }
        } catch (...) {
            // Do not fall through to a second PayPal capture on DB error:
            // the order may already be completed, and PayPal would answer
            // with a misleading capture failure instead of already_completed.
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
        // Newer-subscription guard BEFORE calling PayPal: if the buyer
        // already completed a NEWER order (an active subscription created
        // after this order's pending row), capturing this stale order
        // would charge them a second time for access they will not use —
        // the activation transaction below would record the payment but
        // leave the newer plan in force. Refuse the capture instead; the
        // PayPal authorization simply expires uncharged.
        {
            try {
                auto orderSub = db->execSqlSync(
                    "SELECT (EXTRACT(EPOCH FROM created_at)*1000)::bigint AS created_ms "
                    "FROM subscriptions WHERE user_id=$1 AND paypal_order_id=$2 "
                    "ORDER BY created_at DESC LIMIT 1", uid, orderId);
                if (!orderSub.empty() && !orderSub[0]["created_ms"].isNull()) {
                    const long long orderCreatedMs = orderSub[0]["created_ms"].as<long long>();
                    auto newer = db->execSqlSync(
                        "SELECT plan_id FROM subscriptions WHERE user_id=$1 AND status='active' "
                        "AND paypal_order_id<>$2 AND created_at > to_timestamp($3/1000.0) "
                        "ORDER BY created_at DESC LIMIT 1", uid, orderId, orderCreatedMs);
                    if (!newer.empty()) {
                        ::utils::JsonBuilder out;
                        out.beginObj().boolField("success", false).strField("status", "SUPERSEDED")
                           .boolField("authoritative", true)
                           .strField("message", "superseded_by_newer_subscription")
                           .strField("plan_id", newer[0]["plan_id"].isNull() ? planId : newer[0]["plan_id"].as<std::string>())
                           .endObj();
                        auto r = ::utils::jsonResponse(std::move(out));
                        r->setStatusCode(k409Conflict);
                        return r;
                    }
                }
            } catch (const std::exception& e) {
                try { LOG_ERROR << "payments/capture newer-subscription guard failed: " << e.what(); } catch (...) {}
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            } catch (...) {
                return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            }
        }
        const bool fakeMode = paypalFakeMode();
        std::shared_ptr<::utils::JsonIn> captureDoc;
        std::string status;
        long long capturedCents = -1;
        std::string capturedCurrency;
        bool shapeOk = false;
        if (fakeMode) {
            // Dev/test only: no PayPal call, no charge. Amounts come from
            // the plan quote, so the verification comparison below still
            // runs end-to-end against the persisted quote.
            LOG_WARN << "PAYPAL_FAKE_MODE: simulated capture (no charge)";
            status = "COMPLETED";
            capturedCents = parseCents(planAmount(planId));
            capturedCurrency = env("PAYPAL_CURRENCY", "USD");
            shapeOk = true;
        } else {
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        auto r = http.postJsonWithHeaders(paypalBase() + "/v2/checkout/orders/" + orderId + "/capture", "{}",
            {"Content-Type: application/json", "Authorization: Bearer " + token, "PayPal-Request-Id: capture-" + orderId});
        if (r.code < 200 || r.code >= 300) return errorResponse(drogon::k502BadGateway, "paypal_capture_failed");
        captureDoc = ::utils::JsonIn::parse(r.body);
        if (!captureDoc)
            return errorResponse(drogon::k502BadGateway, "paypal_invalid_response");
        status = (*captureDoc).get("status", "").asString();
        }
        auto makeCaptureOut = [&](bool success, const std::string& message, bool includePlan) {
            ::utils::JsonBuilder b;
            b.beginObj().boolField("success", success).strField("status", status).boolField("authoritative", true).strField("message", message);
            if (includePlan) b.strField("plan_id", planId);
            b.endObj();
            return ::utils::jsonResponse(std::move(b));
        };
        if (status != "COMPLETED") {
            // Must not be a 200 for the same reason as the verification failure
            // below: a client that only inspects the status code would treat an
            // uncaptured order as a successful purchase.
            auto r = makeCaptureOut(false, "paypal_order_not_completed", false);
            r->setStatusCode(k402PaymentRequired);
            return r;
        }
        if (!fakeMode) try {
            // Recorded PayPal capture shape:
            //   { status, purchase_units: [ { reference_id/custom_id, amount,
            //     payments: { captures: [ { status, amount:{value,currency_code} } ] } } ] }
            // The CAPTURED amount lives on captures[0].amount — pu.amount is
            // the order total the buyer approved, which differs from what was
            // actually captured when PayPal captured a partial/different sum.
            // Prefer the capture amount, fall back to pu.amount only when the
            // capture object is absent, and require the capture itself to be
            // COMPLETED (a top-level order COMPLETED with a PENDING/DENIED
            // capture must never activate a subscription).
            const auto units = (*captureDoc)["purchase_units"];
            if (units.isArray() && !units.empty()) {
                const auto pu = units[0];
                bool captureSeen = false;
                bool captureCompleted = false;
                if (pu.isMember("payments") && pu["payments"].isObject() &&
                    pu["payments"].isMember("captures") && pu["payments"]["captures"].isArray() &&
                    !pu["payments"]["captures"].empty()) {
                    const auto cap = pu["payments"]["captures"][0];
                    if (cap.isMember("amount") && cap["amount"].isObject()) {
                        capturedCents = parseCents(cap["amount"].get("value", "").asStringSafe());
                        capturedCurrency = cap["amount"].get("currency_code", "").asStringSafe();
                        captureSeen = capturedCents > 0;
                    }
                    captureCompleted = cap.get("status", "").asStringSafe() == "COMPLETED";
                }
                if (!captureSeen) {
                    capturedCents = parseCents(pu["amount"].get("value", "").asStringSafe());
                    capturedCurrency = pu["amount"].get("currency_code", "").asStringSafe();
                }
                const std::string ref = pu.get("reference_id", "").asStringSafe();
                shapeOk = (ref == uid);
                if (pu["custom_id"].isString() && pu["custom_id"].asStringSafe() == uid) shapeOk = true;
                // When a capture object exists its status is authoritative;
                // without one the top-level order status (checked above) is
                // the only signal available.
                if (pu.isMember("payments") && pu["payments"].isObject() &&
                    pu["payments"].isMember("captures") && pu["payments"]["captures"].isArray() &&
                    !pu["payments"]["captures"].empty()) {
                    shapeOk = shapeOk && captureCompleted;
                }
            }
        } catch (...) { shapeOk = false; }
        long long expectedCents = -1;
        std::string expectedCurrency = env("PAYPAL_CURRENCY", "USD");
        try {
            auto quote = db->execSqlSync(
                "SELECT ROUND(amount*100)::bigint AS cents, currency FROM payments "
                "WHERE paypal_order_id=$1 AND user_id=$2 ORDER BY created_at DESC LIMIT 1",
                orderId, uid);
            if (!quote.empty()) {
                expectedCents = quote[0]["cents"].as<long long>();
                expectedCurrency = quote[0]["currency"].as<std::string>();
            }
        } catch (...) {}
        if (expectedCents <= 0) {
            expectedCents = parseCents(planAmount(planId));
            expectedCurrency = env("PAYPAL_CURRENCY", "USD");
        }
        if (!shapeOk || capturedCents <= 0 || expectedCents <= 0 ||
            capturedCents != expectedCents || capturedCurrency != expectedCurrency) {
            try {
                LOG_ERROR << "PayPal capture rejected: order=" << orderId
                          << " amount=" << capturedCents << " expected=" << expectedCents
                          << " currency=" << capturedCurrency << " ref_ok=" << (shapeOk ? 1 : 0);
            } catch (...) {}
            {
                // A rejected capture must not be a 200: clients that only inspect
                // the status code would otherwise treat it as a successful purchase.
                auto r = makeCaptureOut(false, "capture_verification_failed", false);
                r->setStatusCode(k402PaymentRequired);
                return r;
            }
        }
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                // Serialize capture and webhook transitions for one PayPal order.
                // Both paths use the same transaction-scoped lock key.
                trx->execSqlSync(
                    "SELECT pg_advisory_xact_lock(hashtextextended($1::text, 0))",
                    orderId);
                const auto paymentWrite = trx->execSqlSync(
                    "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_order_id) "
                    "VALUES ($1,$2,$3,$4,'paypal','completed',$5) "
                    "ON CONFLICT (paypal_order_id) WHERE paypal_order_id IS NOT NULL DO UPDATE SET status='completed' "
                    "WHERE payments.user_id=EXCLUDED.user_id "
                    "AND ROUND(payments.amount*100)::bigint=ROUND(EXCLUDED.amount*100)::bigint "
                    "AND payments.currency=EXCLUDED.currency "
                    "AND payments.status IN ('pending','failed','cancelled') RETURNING id",
                    drogon::utils::getUuid(), uid, centsToStr(capturedCents), capturedCurrency, orderId);
                if (paymentWrite.empty()) {
                    const auto existing = trx->execSqlSync(
                        "SELECT user_id,ROUND(amount*100)::bigint AS amount_cents,currency,status "
                        "FROM payments WHERE paypal_order_id=$1 FOR UPDATE", orderId);
                    if (!existing.empty() &&
                        existing[0]["user_id"].as<std::string>() == uid &&
                        existing[0]["amount_cents"].as<long long>() == capturedCents &&
                        existing[0]["currency"].as<std::string>() == capturedCurrency &&
                        existing[0]["status"].as<std::string>() == "completed") {
                        trx.reset();
                        return makeCaptureOut(true, "already_completed", true);
                    }
                    try { trx->rollback(); } catch (...) {}
                    trx.reset();
                    return errorResponse(drogon::k409Conflict, "payment_conflict");
                }
                // Mirror the webhook's newer-subscription guard: supersede only
                // subscriptions not newer than this order, and never create a
                // second active row when a newer plan is already in force (a
                // late capture for an older order must not wipe the plan the
                // user bought afterwards, nor violate the one-active ux index).
                long long orderSubCreatedMs = 0;
                {
                    auto subRow = trx->execSqlSync(
                        "SELECT (EXTRACT(EPOCH FROM created_at)*1000)::bigint AS created_ms "
                        "FROM subscriptions WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1", orderId);
                    if (!subRow.empty() && !subRow[0]["created_ms"].isNull())
                        orderSubCreatedMs = subRow[0]["created_ms"].as<long long>();
                }
                trx->execSqlSync(
                    "DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending') "
                    "AND created_at <= to_timestamp($2/1000.0)",
                    uid, orderSubCreatedMs);
                auto newerActive = trx->execSqlSync(
                    "SELECT 1 FROM subscriptions WHERE user_id=$1 AND status='active' LIMIT 1", uid);
                if (newerActive.empty()) {
                    trx->execSqlSync(
                        "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at,expires_at) "
                        "VALUES ($1,$2,$3,$4,'active',NOW(),NOW()+make_interval(days=>$5))",
                        drogon::utils::getUuid(), uid, planId, orderId, planDays(planId));
                    trx->execSqlSync(
                        "UPDATE merchants SET has_subscription=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", uid);
                } else {
                    LOG_WARN << "PayPal capture: order " << orderId
                             << " completed but a newer active subscription exists; "
                             << "payment recorded, access left to the newer plan (reconcile for possible double charge)";
                }
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            if (!commitAndWait(trx)) {
                auto r = makeCaptureOut(false, "activation_failed", false);
                r->setStatusCode(k503ServiceUnavailable);
                return r;
            }
        } catch (const std::exception& e) {
            try { LOG_ERROR << "PayPal capture activation failed: " << e.what(); } catch (...) {}
            { auto r = makeCaptureOut(false, "activation_failed", false); r->setStatusCode(k503ServiceUnavailable); return r; }
        } catch (...) {
            { auto r = makeCaptureOut(false, "activation_failed", false); r->setStatusCode(k503ServiceUnavailable); return r; }
        }
        return makeCaptureOut(true, "payment_completed", true);
    }, std::move(cb), std::move(admission));
}
void PaymentController::subscriptionStatus(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Normal};
    if (!tryAdmit(cb, admission)) return;
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        try {
            auto r = db->execSqlSync(
                "SELECT plan_id,status,expires_at FROM subscriptions WHERE user_id=$1 AND status='active' "
                "AND (expires_at IS NULL OR expires_at > NOW()) ORDER BY expires_at DESC NULLS LAST LIMIT 1", uid);
            ::utils::JsonBuilder out;
            out.beginObj();
            if (!r.empty()) {
                out.boolField("active", true).strField("plan_id", r[0]["plan_id"].as<std::string>())
                   .strField("status", r[0]["status"].as<std::string>())
                   .strField("current_period_end", r[0]["expires_at"].isNull() ? "" : r[0]["expires_at"].as<std::string>());
            } else {
                out.boolField("active", false).strField("plan_id", "").strField("status", "inactive").strField("current_period_end", "");
            }
            out.endObj();
            return ::utils::jsonResponse(std::move(out));
        } catch (const std::exception& e) {
            try { LOG_ERROR << "payments/subscription/status failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
    }, std::move(cb), std::move(admission));
}
void PaymentController::cancelSubscription(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Normal};
    if (!tryAdmit(cb, admission)) return;
    const std::string uid = authUser(req);
    if (uid.empty()) { cb(errorResponse(drogon::k401Unauthorized, "unauthorized")); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uid]() {
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try {
                trx->execSqlSync("SET LOCAL statement_timeout='30s'");
                trx->execSqlSync(
                    "UPDATE subscriptions SET status='cancelled', expires_at=LEAST(COALESCE(expires_at, NOW()), NOW()) "
                    "WHERE user_id=$1 AND status IN ('active','pending')", uid);
                trx->execSqlSync(
                    "UPDATE merchants SET has_subscription=false, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", uid);
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
            if (!commitAndWait(trx)) {
                return errorResponse(drogon::k503ServiceUnavailable, "commit_failed");
            }
        } catch (const std::exception& e) {
            try { LOG_ERROR << "payments/subscription/cancel failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        } catch (...) {
            return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        }
        ::utils::JsonBuilder out;
        out.beginObj().boolField("active", false).strField("status", "cancelled").strField("plan_id", "").endObj();
        return ::utils::jsonResponse(std::move(out));
    }, std::move(cb), std::move(admission));
}
void PaymentController::webhook(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Normal};
    if (!tryAdmit(cb, admission)) return;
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
    // Rate limiting (mutex + sweep) runs on the webhook worker, not the I/O thread.
    ::utils::offloadResponse(::utils::WorkerPools::webhookPool(), [payload, transmissionId, certUrl, transmissionSig, transmissionTime, webhookId, req]() {
        if (!webhookRateLimit(req)) return errorResponse(drogon::k429TooManyRequests, "webhook_rate_limited");
        ::utils::HttpClient http;
        const auto token = paypalAccessToken(http);
        if (token.empty()) return errorResponse(drogon::k503ServiceUnavailable, "paypal_unavailable");
        const auto event = ::utils::JsonIn::parse(payload);
        if (!event || !event->isObject())
            return errorResponse(drogon::k400BadRequest, "invalid_json");
        ::utils::JsonBuilder verifyB;
        verifyB.beginObj().strField("auth_algo", "SHA256withRSA")
            .strField("cert_url", certUrl)
            .strField("transmission_id", transmissionId)
            .strField("transmission_sig", transmissionSig)
            .strField("transmission_time", transmissionTime)
            .strField("webhook_id", webhookId)
            // payload was just validated as a JSON object above; embed it
            // verbatim instead of a sorted-key tree re-serialization.
            .rawField("webhook_event", payload)
            .endObj();
        auto vr = http.postJson(paypalBase() + "/v1/notifications/verify-webhook-signature",
                                verifyB.take(), token, true);
        if (vr.code < 200 || vr.code >= 300) {
            try { LOG_ERROR << "PayPal webhook verify transport failure: HTTP " << vr.code; } catch (...) {}
            return errorResponse(drogon::k502BadGateway, "webhook_verification_failed");
        }
        const auto vdoc = ::utils::JsonIn::parse(vr.body);
        if (!vdoc ||
            (*vdoc).get("verification_status", "").asString() != "SUCCESS") {
            try { LOG_ERROR << "PayPal webhook signature REJECTED transmission=" << transmissionId; } catch (...) {}
            return errorResponse(drogon::k401Unauthorized, "invalid_webhook_signature");
        }
        const std::string eventId = (*event).get("id", "").asString();
        if (eventId.empty() || eventId.size() > 128) return errorResponse(drogon::k400BadRequest, "missing_event_id");
        const std::string eventType = (*event).get("event_type", "").asString();
        std::string orderId;
        const auto resource = (*event)["resource"];
        if (resource.isMember("supplementary_data") && resource["supplementary_data"].isMember("related_ids")) {
            orderId = resource["supplementary_data"]["related_ids"].get("order_id", "").asString();
        }
        if (orderId.empty()) orderId = resource.get("id", "").asString();
        if (!orderId.empty() && orderId.size() > 64) return drogon::HttpResponse::newHttpResponse();
        auto db = dbClient();
        if (!db) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db->newTransaction();
            if (!trx) return errorResponse(drogon::k503ServiceUnavailable, "database_unavailable");
            try { trx->execSqlSync("SET LOCAL statement_timeout='30s'"); } catch (...) {}
            if (!orderId.empty()) {
                // Use the same transaction lock as the capture endpoint so
                // late/out-of-order events cannot race the payment state transition.
                trx->execSqlSync(
                    "SELECT pg_advisory_xact_lock(hashtextextended($1::text, 0))",
                    orderId);
            }
            const auto already = trx->execSqlSync("SELECT id FROM payments WHERE paypal_event_id=$1", eventId);
            if (!already.empty()) { try { trx->rollback(); } catch (...) {} return drogon::HttpResponse::newHttpResponse(); }
            std::string userId, planId;
            long long orderSubCreatedMs = 0;
            if (!orderId.empty()) {
                auto pending = trx->execSqlSync(
                    "SELECT user_id,plan_id,(EXTRACT(EPOCH FROM created_at)*1000)::bigint AS created_ms "
                    "FROM subscriptions WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1",
                    orderId);
                if (!pending.empty()) {
                    userId = pending[0]["user_id"].as<std::string>();
                    planId = pending[0]["plan_id"].as<std::string>();
                    orderSubCreatedMs = pending[0]["created_ms"].as<long long>();
                }
            }
            // A later capture deletes older subscription rows. The payments row
            // still records the buyer, so a refund/chargeback for an older order
            // must still be recorded instead of being silently acknowledged.
            if (userId.empty() && !orderId.empty()) {
                auto pay = trx->execSqlSync(
                    "SELECT user_id FROM payments WHERE paypal_order_id=$1 AND user_id IS NOT NULL "
                    "ORDER BY created_at DESC LIMIT 1", orderId);
                if (!pay.empty()) userId = pay[0]["user_id"].as<std::string>();
            }
            // Dead-letter sink for signed events we cannot act on: the event
            // is durably recorded (table created lazily in this shard until a
            // migration owns it) instead of being silently acknowledged and
            // lost. Returns false only when the dead-letter commit itself
            // fails, in which case the caller answers 500 so PayPal retries.
            auto deadLetter = [&](const std::string& reason) -> bool {
                try {
                    trx->execSqlSync(
                        "CREATE TABLE IF NOT EXISTS paypal_webhook_dead_letter ("
                        "id TEXT PRIMARY KEY, event_id TEXT UNIQUE, "
                        "event_type TEXT NOT NULL DEFAULT '', order_id TEXT NOT NULL DEFAULT '', "
                        "reason TEXT NOT NULL DEFAULT '', payload TEXT NOT NULL DEFAULT '', "
                        "created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())");
                    trx->execSqlSync(
                        "INSERT INTO paypal_webhook_dead_letter (id,event_id,event_type,order_id,reason,payload) "
                        "VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT (event_id) DO NOTHING",
                        drogon::utils::getUuid(), eventId, eventType, orderId, reason, payload);
                    return commitAndWait(trx);
                } catch (...) {
                    try { trx->rollback(); } catch (...) {}
                    return false;
                }
            };
            if (userId.empty() || orderId.empty()) {
                try { LOG_ERROR << "PayPal webhook unmatched: event=" << eventId
                                << " type=" << eventType << " ref=" << orderId; } catch (...) {}
                if (!deadLetter("unmatched_user_or_order"))
                    return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
                return drogon::HttpResponse::newHttpResponse();
            }
            // Webhook deliveries may arrive out of order. A late denial/cancel
            // must not revoke access once this same order has a completed capture.
            if (eventType == "PAYMENT.CAPTURE.DENIED" || eventType == "CHECKOUT.ORDER.CANCELLED") {
                const auto captured = trx->execSqlSync(
                    "SELECT id FROM payments WHERE paypal_order_id=$1 AND status='completed' LIMIT 1 FOR UPDATE",
                    orderId);
                if (!captured.empty()) {
                    try { trx->rollback(); } catch (...) {}
                    return drogon::HttpResponse::newHttpResponse();
                }
            }
            if (eventType == "PAYMENT.CAPTURE.REFUNDED" || eventType == "PAYMENT.CAPTURE.REVERSED" ||
                eventType == "PAYMENT.CAPTURE.DENIED" || eventType == "CHECKOUT.ORDER.CANCELLED") {
                // Revoke ONLY the subscription this order granted. Deleting by
                // user_id removed a newer, still-valid subscription whenever a
                // late or replayed event for an older order arrived: an old
                // order's refund wiped the subscription the user had just
                // bought with a second order.
                trx->execSqlSync(
                    "DELETE FROM subscriptions WHERE user_id=$1 AND paypal_order_id=$2 "
                    "AND status IN ('active','pending')",
                    userId, orderId);
                // has_subscription may only go false when nothing else still
                // grants the user access.
                auto stillActive = trx->execSqlSync(
                    "SELECT 1 FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending') LIMIT 1",
                    userId);
                if (stillActive.empty()) {
                    trx->execSqlSync(
                        "UPDATE merchants SET has_subscription=false, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
                }
                // A denied capture and a cancelled order are not refunds.
                const std::string payStatus =
                    (eventType == "PAYMENT.CAPTURE.REFUNDED" || eventType == "PAYMENT.CAPTURE.REVERSED")
                        ? "refunded"
                        : (eventType == "PAYMENT.CAPTURE.DENIED") ? "failed" : "cancelled";
                // ux_payments_order allows one row per order, so update the
                // existing row instead of inserting a second one (ON CONFLICT
                // DO NOTHING would have silently discarded the refund record).
                auto updatedPay = trx->execSqlSync(
                    "UPDATE payments SET status=$1, paypal_event_id=COALESCE(paypal_event_id,$3) "
                    "WHERE paypal_order_id=$2 AND status<>'refunded' RETURNING id",
                    payStatus, orderId, eventId);
                if (updatedPay.empty()) {
                    trx->execSqlSync(
                        "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_event_id,paypal_order_id) "
                        "VALUES ($1,$2,'0.00',$3,'paypal',$4,$5,$6) ON CONFLICT DO NOTHING",
                        drogon::utils::getUuid(), userId, env("PAYPAL_CURRENCY", "USD"), payStatus, eventId, orderId);
                }
                if (!commitAndWait(trx)) {
                    return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
                }
                return ::utils::jsonResponseStr("{\"ok\":true}");
            }
            if (eventType != "PAYMENT.CAPTURE.COMPLETED" && eventType != "CHECKOUT.ORDER.COMPLETED") {
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }
            if (planId.empty()) {
                // The subscription row that carried plan_id was deleted by a
                // later capture. Recover the plan from history only when the
                // persisted quote matches exactly ONE plan amount; otherwise
                // refuse activation (never guess a plan to grant access) and
                // dead-letter the event for reconciliation instead of acking
                // it into oblivion as an amount mismatch.
                std::string recoveredPlan;
                try {
                    auto quote = trx->execSqlSync(
                        "SELECT ROUND(amount*100)::bigint AS cents, currency FROM payments "
                        "WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1", orderId);
                    if (!quote.empty() && !quote[0]["cents"].isNull()) {
                        const long long quotedCents = quote[0]["cents"].as<long long>();
                        for (const char* candidate : {"premium_monthly", "premium_yearly"}) {
                            if (parseCents(planAmount(candidate)) == quotedCents && quotedCents > 0) {
                                if (!recoveredPlan.empty()) { recoveredPlan.clear(); break; }
                                recoveredPlan = candidate;
                            }
                        }
                    }
                } catch (...) {}
                if (!recoveredPlan.empty()) {
                    planId = recoveredPlan;
                    try { LOG_WARN << "PayPal webhook: recovered plan_id from quote history order=" << orderId << " plan=" << planId; } catch (...) {}
                } else {
                    try { LOG_ERROR << "PayPal webhook: refusing activation, empty plan_id order=" << orderId; } catch (...) {}
                    if (!deadLetter("missing_plan_id"))
                        return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
                    return drogon::HttpResponse::newHttpResponse();
                }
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
            long long expectedCents = -1;
            std::string configuredCurrency = env("PAYPAL_CURRENCY", "USD");
            try {
                auto quote = trx->execSqlSync(
                    "SELECT ROUND(amount*100)::bigint AS cents, currency FROM payments "
                    "WHERE paypal_order_id=$1 ORDER BY created_at DESC LIMIT 1", orderId);
                if (!quote.empty()) {
                    expectedCents = quote[0]["cents"].as<long long>();
                    configuredCurrency = quote[0]["currency"].as<std::string>();
                }
            } catch (...) {}
            if (expectedCents <= 0) expectedCents = parseCents(planAmount(planId));
            if (amountCents <= 0 || expectedCents <= 0 || amountCents != expectedCents) {
                try { LOG_ERROR << "PayPal amount mismatch REJECTED: plan=" << planId
                                << " got=" << amountCents << " expected=" << expectedCents; } catch (...) {}
                try { trx->rollback(); } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }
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
            const auto paymentWrite = trx->execSqlSync(
                "INSERT INTO payments (id,user_id,amount,currency,provider,status,paypal_event_id,paypal_order_id) "
                "VALUES ($1,$2,$3,$4,'paypal','completed',$5,$6) "
                "ON CONFLICT (paypal_order_id) WHERE paypal_order_id IS NOT NULL DO UPDATE SET "
                "status='completed', paypal_event_id=COALESCE(payments.paypal_event_id, EXCLUDED.paypal_event_id) "
                "WHERE payments.user_id=EXCLUDED.user_id "
                "AND ROUND(payments.amount*100)::bigint=ROUND(EXCLUDED.amount*100)::bigint "
                "AND payments.currency=EXCLUDED.currency "
                "AND payments.status IN ('pending','failed','cancelled') "
                "RETURNING id",
                drogon::utils::getUuid(), userId, centsToStr(amountCents), currencyVal, eventId, orderId);
            if (paymentWrite.empty()) {
                try { trx->rollback(); } catch (...) {}
                try { LOG_WARN << "PayPal webhook: payment conflict, refusing subscription activation for order=" << orderId; } catch (...) {}
                return drogon::HttpResponse::newHttpResponse();
            }
            // Supersede only the subscriptions that are not newer than this
            // order. ux_one_active_subscription_per_user allows a single active
            // row per user, so something has to give way - but a late
            // COMPLETED event for an older order must not cancel the plan the
            // user already bought with a newer order.
            trx->execSqlSync(
                "DELETE FROM subscriptions WHERE user_id=$1 AND status IN ('active','pending') "
                "AND created_at <= to_timestamp($2/1000.0)",
                userId, orderSubCreatedMs);
            // If a newer subscription survived, it stays in force and this
            // order must not create a second active row (partial unique index).
            auto newerActive = trx->execSqlSync(
                "SELECT 1 FROM subscriptions WHERE user_id=$1 AND status='active' LIMIT 1", userId);
            if (newerActive.empty()) {
                trx->execSqlSync(
                    "INSERT INTO subscriptions (id,user_id,plan_id,paypal_order_id,status,started_at,expires_at) "
                    "VALUES ($1,$2,$3,$4,'active',NOW(),NOW()+make_interval(days=>$5))",
                    drogon::utils::getUuid(), userId, planId, orderId, planDays(planId));
                trx->execSqlSync(
                    "UPDATE merchants SET has_subscription=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
            } else {
                try { LOG_WARN << "PayPal webhook: order " << orderId << " completed but a newer active subscription exists; "
                                << "payment recorded, access left to the newer plan (reconcile for possible double charge)"; } catch (...) {}
            }
            if (!commitAndWait(trx)) {
                return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
            }
        } catch (const std::exception& e) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            try { LOG_ERROR << "PayPal webhook transaction failed: " << e.what(); } catch (...) {}
            return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
        } catch (...) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            return errorResponse(drogon::k500InternalServerError, "webhook_processing_failed");
        }
        return drogon::HttpResponse::newHttpResponse();
    }, std::move(cb), std::move(admission));
}
