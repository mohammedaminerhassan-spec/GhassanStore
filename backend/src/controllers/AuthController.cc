#include "AuthController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/Cache.h"
#include "../utils/MediaCleanup.h"
#include "../utils/ClientIp.h"
#include "../utils/ApiUtil.h"
#include "../utils/AuthGuard.h"
#include "../utils/TextUtil.h"
#include "../utils/JsonIn.h"
#include "../services/AgoraService.h"
#include "../services/EmailService.h"
#include "../services/PasswordService.h"
#include <openssl/rand.h>
#include <openssl/crypto.h>
#include <unordered_map>
#include <mutex>
#include <chrono>
#include <vector>
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
// All social-login failures used to become 401. A suspended account, a DB
// outage or a conflicting identity then looked like bad credentials to the
// client, which cleared the local session and logged the user out.
static HttpResponsePtr socialLoginErrorResponse(std::string error, const char* fallback) {
    if (error.empty()) error = fallback;
    Json::Value out;
    out["error"] = error;
    auto r = ::utils::jsonResponse(out);
    if (error == "Account suspended" || error == "account_suspended") {
        out["error"] = "account_suspended";
        r = ::utils::jsonResponse(out);
        r->setStatusCode(k403Forbidden);
    } else if (error == "account_exists") {
        r->setStatusCode(k409Conflict);
    } else if (error == "internal_error" || error == "Database error" ||
               error == "service_unavailable" || error == "session_persistence_failed") {
        out["error"] = "service_unavailable";
        r = ::utils::jsonResponse(out);
        r->setStatusCode(k503ServiceUnavailable);
    } else {
        r->setStatusCode(k401Unauthorized);
    }
    return r;
}
class AuthRateLimiter {
public:
    AuthRateLimiter(const char* ns, int maxAttempts, int windowSec)
        : ns_(ns), maxAttempts_(maxAttempts), window_(std::chrono::seconds(windowSec)) {}
    bool allow(const std::string& key) {
        if (key.empty() || key.size() > 256) return false;
        // Sanitise rather than trust the input shape: a key containing whitespace
        // used to silently skip the shared Redis bucket and fall through to the
        // per-process map, which let a caller ("victim @gmail.com") bypass the
        // distributed limit on login / password-reset entirely.
        std::string clean;
        clean.reserve(key.size());
        for (unsigned char ch : key) {
            if (ch <= 0x20 || ch == 0x7F) continue;  // drop spaces + control chars
            clean.push_back(static_cast<char>(ch));
        }
        if (clean.empty()) clean = "_";
        const std::string& k = clean;
        std::string nsKey(ns_);
        nsKey += ":";
        nsKey += k;
        long long n = 0;
        if (::utils::RedisCache::instance().incrWithTtl(nsKey, static_cast<int>(window_.count()), n)) {
            return n <= maxAttempts_;
        }
        return allowLocal(k);
    }
    void cleanup() {
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        for (auto it = buckets_.begin(); it != buckets_.end();) {
            if (now - it->second.first > std::chrono::seconds(window_.count() * 3)) it = buckets_.erase(it);
            else ++it;
        }
    }
private:
    bool allowLocal(const std::string& ip) {
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        // Redis outage fallback: sweep a large key map periodically, not
        // on every login/reset request, and reject new keys at a hard cap.
        if (buckets_.size() > 20000 && (++sweepTicks_ % 64U == 0U)) {
            for (auto it = buckets_.begin(); it != buckets_.end();) {
                if (now - it->second.first > std::chrono::seconds(window_.count() * 3)) {
                    it = buckets_.erase(it);
                } else {
                    ++it;
                }
            }
        }
        if (buckets_.find(ip) == buckets_.end() && buckets_.size() >= kMaxLocalBuckets_)
            return false;
        auto& entry = buckets_[ip];
        if (now - entry.first > window_) { entry.first = now; entry.second = 0; }
        if (entry.second >= maxAttempts_) return false;
        ++entry.second;
        return true;
    }
    static constexpr std::size_t kMaxLocalBuckets_ = 25000;
    const char* ns_;
    int maxAttempts_;
    std::chrono::seconds window_;
    std::mutex mtx_;
    std::size_t sweepTicks_{0};
    std::unordered_map<std::string, std::pair<std::chrono::steady_clock::time_point, int>> buckets_;
};
AuthRateLimiter registerLimiter("rl:register", 6, 300);
AuthRateLimiter loginLimiter("rl:login", 10, 300);
AuthRateLimiter providerLimiter("rl:provider", 12, 300);
AuthRateLimiter refreshLimiter("rl:refresh", 30, 300);
AuthRateLimiter checkEmailLimiter("rl:checkemail", 20, 300);
// Account-enumeration hardening for /auth/check-email.
//
// The per-IP limit alone does not bound a botnet: 1000 source addresses
// multiplied by 20 probes per 5 minutes is 66 lookups per second. Two extra
// buckets bound the aggregate throughput and the per-address throughput, so a
// leaked address list cannot be harvested quickly even from a distributed
// scan. The budgets stay comfortably above a realistic sign-up rate.
AuthRateLimiter checkEmailGlobalLimiter("rl:checkemail:all", 3000, 60);
AuthRateLimiter checkEmailTargetLimiter("rl:checkemail:target", 5, 300);
AuthRateLimiter verifyEmailLimiter("rl:verifyemail", 12, 300);
AuthRateLimiter verifyEmailTargetLimiter("rl:verifyemail:target", 5, 300);
AuthRateLimiter resetRequestLimiter("rl:resetreq", 6, 300);
AuthRateLimiter resetVerifyLimiter("rl:resetver", 12, 300);
AuthRateLimiter resetApplyLimiter("rl:resetapply", 6, 300);
AuthRateLimiter accountLimiter("rl:account", 6, 300);
AuthRateLimiter pushLimiter("rl:push", 20, 300);
AuthRateLimiter agoraLimiter("rl:agora", 30, 60);
AuthRateLimiter identifierLimiter("rl:ident", 10, 300);
std::vector<AuthRateLimiter*> allLimiters() {
    return {&registerLimiter, &loginLimiter, &providerLimiter, &refreshLimiter,
            &checkEmailLimiter, &checkEmailGlobalLimiter, &checkEmailTargetLimiter,
            &verifyEmailLimiter, &verifyEmailTargetLimiter, &resetRequestLimiter,
            &resetVerifyLimiter, &resetApplyLimiter, &accountLimiter,
            &pushLimiter, &agoraLimiter, &identifierLimiter};
}
inline std::string requestIp(const HttpRequestPtr& req) {
    return ::utils::clientAddress(req);
}
HttpResponsePtr tooManyRequests() {
    Json::Value out;
    out["error"] = "too_many_attempts";
    auto r = ::utils::jsonResponse(out);
    r->setStatusCode(k429TooManyRequests);
    r->addHeader("Retry-After", "60");
    return r;
}
bool rateLimitedIp(const std::string& ip, AuthRateLimiter& limiter) {
    if (ip.empty()) return false;
    return !limiter.allow(ip);
}
std::string normalizeEmail(std::string email) {
    const auto first = email.find_first_not_of(" \t\n\r");
    if (first == std::string::npos) return {};
    const auto last = email.find_last_not_of(" \t\n\r");
    email = email.substr(first, last - first + 1);
    for (char& c : email) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return email;
}
inline std::string normalizePhone(const std::string& in) {
    return ::utils::normalizePhone(in);
}
inline bool isEmailIdent(const std::string& s) { return s.find('@') != std::string::npos; }
std::string identifierRateKey(const std::string& raw) {
    std::string t = normalizeEmail(raw);
    if (t.empty()) return {};
    if (isEmailIdent(t)) return "e:" + t;
    std::string p = normalizePhone(raw);
    if (!p.empty()) return "p:" + p;
    return "e:" + t;
}
bool rateLimitedIdentifier(const std::string& rawIdent) {
    const std::string key = identifierRateKey(rawIdent);
    if (key.empty()) return false;
    return !identifierLimiter.allow(key);
}
inline bool constantTimeEq(const std::string& a, const std::string& b) {
    if (a.size() != b.size()) return false;
    if (a.empty()) return false;
    return CRYPTO_memcmp(a.data(), b.data(), a.size()) == 0;
}
std::string extractIdentifier(const ::utils::JsonIn* json, const HttpRequestPtr& req) {
    std::string v;
    if (json) {
        v = (*json).get("identifier", "").asString();
        if (v.empty()) v = (*json).get("email", "").asString();
        if (v.empty()) v = (*json).get("phone", "").asString();
    }
    if (v.empty()) v = req->getParameter("identifier");
    if (v.empty()) v = req->getParameter("email");
    if (v.empty()) v = req->getParameter("phone");
    const auto first = v.find_first_not_of(" \t\n\r");
    if (first == std::string::npos) return {};
    const auto last = v.find_last_not_of(" \t\n\r");
    return v.substr(first, last - first + 1);
}
std::string randomSixDigitCode() {
    unsigned char bytes[4]{};
    if (RAND_bytes(bytes, sizeof(bytes)) != 1) return {};
    const uint32_t value = (static_cast<uint32_t>(bytes[0]) << 24) | (static_cast<uint32_t>(bytes[1]) << 16) |
                           (static_cast<uint32_t>(bytes[2]) << 8) | static_cast<uint32_t>(bytes[3]);
    return std::to_string(100000u + (value % 900000u));
}
std::string codeHash(const std::string& code) {
    if (!g_jwt) return {};
    const std::string raw = g_jwt->hmacSha256(g_jwt->getSecret() + "|email-verify", code);
    static const char* hexd = "0123456789abcdef";
    std::string out; out.reserve(raw.size() * 2);
    for (unsigned char c : raw) { out.push_back(hexd[c >> 4]); out.push_back(hexd[c & 15]); }
    return out;
}
bool isDevEnvironment() {
    const char* env = std::getenv("ENV");
    return env && std::string(env) == "dev";
}
void queueVerificationEmail(const std::string& userId, const std::string& email) {
    const bool accepted = ::utils::WorkerPools::notificationPool().enqueue([userId, email]() {
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db || email.empty()) return;
            const std::string code = randomSixDigitCode();
            const std::string hash = codeHash(code);
            if (code.empty() || hash.empty()) return;
            // Insert the new code BEFORE sending, and retire the old one only
            // after the provider accepted the mail: a failed send must not
            // invalidate the code the user already has.
            auto ins = db->execSqlSync(
                "INSERT INTO email_verification_tokens(user_id,email,code_hash,expires_at) "
                "VALUES($1,$2,$3,NOW()+INTERVAL '15 minutes') RETURNING id",
                userId, email, hash);
            if (ins.empty()) return;
            const std::string newTokenId = ins[0]["id"].as<std::string>();
            const bool sent = services::EmailService::send(
                email, "Ghassanstore — تأكيد البريد الإلكتروني",
                "رمز تأكيد البريد الإلكتروني هو: " + code + "\n\nينتهي الرمز خلال 15 دقيقة.");
            if (sent) {
                db->execSqlSync(
                    "DELETE FROM email_verification_tokens WHERE user_id=$1 AND used_at IS NULL AND id<>$2",
                    userId, newTokenId);
            } else {
                db->execSqlSync("DELETE FROM email_verification_tokens WHERE id=$1", newTokenId);
                LOG_WARN << "Verification email provider unavailable for user=" << userId;
            }
            if (isDevEnvironment()) LOG_INFO << "DEV verification code issued for user=" << userId;
        } catch (const std::exception& e) {
            LOG_WARN << "Verification email failed for user=" << userId << ": " << e.what();
        }
    });
    if (!accepted) LOG_WARN << "Verification email dropped (notificationPool saturated) for user=" << userId;
}
}
void AuthController::login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    std::string identifier;
    if (json) {
        identifier = (*json).get("identifier", "").asString();
        if (identifier.empty()) identifier = (*json).get("email", "").asString();
        if (identifier.empty()) identifier = (*json).get("phone", "").asString();
    }
    std::string password = json ? (*json)["password"].asString() : "";
    if (password.size() > 256) {
        OPENSSL_cleanse(password.data(), password.size());
        Json::Value out; out["error"] = "invalid_credentials";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [ip, identifier, password = std::move(password)]() mutable {
        if (rateLimitedIp(ip, loginLimiter)) return tooManyRequests();
        if (!identifier.empty() && rateLimitedIdentifier(identifier)) return tooManyRequests();
        auto res = g_authService->loginNormal(identifier, password);
        OPENSSL_cleanse(password.data(), password.size());
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return ::utils::jsonResponse(out);
        }
        // Do not report a suspended account or an outage as bad credentials:
        // the client used to log the user out on every 401, so a DB hiccup
        // looked like "login sometimes does not work".
        if (res.error == "Account suspended") {
            out["error"] = "account_suspended";
            auto response = ::utils::jsonResponse(out);
            response->setStatusCode(k403Forbidden);
            return response;
        }
        if (res.error == "internal_error" || res.error == "session_persistence_failed") {
            out["error"] = "service_unavailable";
            auto response = ::utils::jsonResponse(out);
            response->setStatusCode(k503ServiceUnavailable);
            return response;
        }
        out["error"] = "invalid_credentials";
        auto response = ::utils::jsonResponse(out);
        response->setStatusCode(k401Unauthorized);
        return response;
    }, std::move(cb));
}
void AuthController::registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string phone = json ? (*json)["phone"].asString() : "";
    std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [ip, email, name, phone, password = std::move(password)]() mutable {
        if (rateLimitedIp(ip, registerLimiter)) return tooManyRequests();
        auto res = g_authService->signupNormal(email, name, phone, password);
        OPENSSL_cleanse(password.data(), password.size());
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            auto response = ::utils::jsonResponse(out);
            response->setStatusCode(k201Created);
            if (!res.userJson.get("email", "").asString().empty()) {
                queueVerificationEmail(res.userId, res.userJson["email"].asString());
            }
            return response;
        }
        out["error"] = res.error.empty() ? "registration_failed" : res.error;
        LOG_WARN << "register failed: " << out["error"].asString();
        auto response = ::utils::jsonResponse(out);
        response->setStatusCode(k400BadRequest);
        return response;
    }, std::move(cb));
}
void AuthController::googleLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    const std::string idToken = json ? (json->isMember("id_token") ? (*json)["id_token"].asString() : (*json)["idToken"].asString()) : "";
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string avatar = json ? (*json)["avatar"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, idToken, email, name, avatar]() {
        if (rateLimitedIp(ip, providerLimiter)) return tooManyRequests();
        auto res = g_authService->loginGoogle(idToken, email, name, avatar);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return ::utils::jsonResponse(out);
        }
        LOG_WARN << "google-login failed: " << res.error;
        return socialLoginErrorResponse(res.error, "invalid_google_identity");
    }, std::move(cb));
}
void AuthController::facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    std::string accessToken;
    if (json) {
        if (json->isMember("access_token")) accessToken = (*json)["access_token"].asString();
        else if (json->isMember("accessToken")) accessToken = (*json)["accessToken"].asString();
        else if (json->isMember("token")) accessToken = (*json)["token"].asString();
        else if (json->isMember("fb_token")) accessToken = (*json)["fb_token"].asString();
    }
    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, accessToken]() {
        if (rateLimitedIp(ip, providerLimiter)) return tooManyRequests();
        auto res = g_authService->loginFacebook(accessToken);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return ::utils::jsonResponse(out);
        }
        return socialLoginErrorResponse(res.error, "facebook_auth_failed");
    }, std::move(cb));
}
void AuthController::firebaseLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    std::string idToken;
    if (json) {
        if (json->isMember("id_token") && (*json)["id_token"].isString()) idToken = (*json)["id_token"].asString();
        else if (json->isMember("idToken") && (*json)["idToken"].isString()) idToken = (*json)["idToken"].asString();
        else if (json->isMember("token") && (*json)["token"].isString()) idToken = (*json)["token"].asString();
    }
    if (idToken.empty() || idToken.size() > 8192) {
        Json::Value e; e["error"] = "invalid_firebase_token";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, idToken]() {
        if (rateLimitedIp(ip, providerLimiter)) return tooManyRequests();
        auto res = g_authService->loginFirebase(idToken);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return ::utils::jsonResponse(out);
        }
        LOG_WARN << "firebase-login failed: " << res.error;
        return socialLoginErrorResponse(res.error, "firebase_auth_failed");
    }, std::move(cb));
}
void AuthController::logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const auto json = ::utils::JsonIn::parseBody(req);
    const std::string refresh = json ? (*json).get("refresh_token", "").asString() : "";
    std::string pushToken;
    if (json) {
        if ((*json).isMember("push_token") && (*json)["push_token"].isString()) pushToken = (*json)["push_token"].asString();
        else if ((*json).isMember("token") && (*json)["token"].isString()) pushToken = (*json)["token"].asString();
        else if ((*json).isMember("fcm_token") && (*json)["fcm_token"].isString()) pushToken = (*json)["fcm_token"].asString();
    }
    // The caller identity comes from the access token, never from the body.
    // push_tokens.token is UNIQUE across all users, so deleting by token
    // alone let an unauthenticated request remove another user's device
    // registration and silently stop their notifications (including calls).
    std::string callerId;
    {
        const std::string auth = req->getHeader("Authorization");
        if (auth.rfind("Bearer ", 0) == 0 && g_jwt) callerId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [refresh, pushToken, callerId]() {
        if (!refresh.empty() && g_authService) g_authService->revokeRefreshToken(refresh);
        if (!pushToken.empty() && !callerId.empty()) {
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (db) db->execSqlSync("DELETE FROM push_tokens WHERE token=$1 AND user_id=$2", pushToken, callerId);
            } catch (...) {}
        }
        Json::Value out; out["message"] = "logged out";
        return ::utils::jsonResponse(out);
    }, std::move(cb));
}
void AuthController::refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = ::utils::JsonIn::parseBody(req);
    const std::string ip = requestIp(req);
    std::string refresh;
    if (json) {
        if ((*json).isMember("refresh_token") && (*json)["refresh_token"].isString()) refresh = (*json)["refresh_token"].asString();
        else if ((*json).isMember("refreshToken") && (*json)["refreshToken"].isString()) refresh = (*json)["refreshToken"].asString();
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, refresh]() {
        if (rateLimitedIp(ip, refreshLimiter)) return tooManyRequests();
        auto res = g_authService->refreshAccessRotating(refresh);
        Json::Value out;
        if (res.ok && !res.accessToken.empty()) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            try {
                // uid comes straight from the refresh result — no need to
                // re-verify the token we just minted. Throttle the write:
                // push-token liveness only needs day-level freshness.
                if (!res.userId.empty()) {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    if (db) {
                        db->execSqlSync("UPDATE push_tokens SET last_seen_at=NOW() WHERE user_id=$1 AND last_seen_at < NOW() - INTERVAL '1 day'", res.userId);
                    }
                }
            } catch (...) {}
            return ::utils::jsonResponse(out);
        }
        out["error"] = "invalid_refresh";
        auto response = ::utils::jsonResponse(out);
        response->setStatusCode(k401Unauthorized);
        return response;
    }, std::move(cb));
}
void AuthController::me(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) {
        Json::Value out; out["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [userId]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {
            auto res = db->execSqlSync(
                "SELECT id,email,name,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
                " COALESCE(cover_uri,'') AS cover_uri,is_verified,has_subscription,is_banned,"
                " COALESCE(is_google_account,false) AS is_google_account,"
                " COALESCE(account_type,'personal') AS account_type,"
                " COALESCE(store_description,'') AS store_description,"
                " COALESCE(store_address,'') AS store_address"
                " FROM merchants WHERE id=$1", userId);
            if (res.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            auto row = res[0];
            Json::Value u;
            u["id"] = row["id"].as<std::string>();
            try { u["email"] = row["email"].as<std::string>(); } catch (...) {}
            try { u["name"] = row["name"].as<std::string>(); } catch (...) {}
            try { u["phone"] = row["phone"].as<std::string>(); } catch (...) {}
            try { u["avatar_uri"] = row["avatar_uri"].as<std::string>(); } catch (...) {}
            u["avatar_url"] = u.get("avatar_uri", "").asString();
            try { u["cover_uri"] = row["cover_uri"].as<std::string>(); } catch (...) {}
            try { u["is_verified"] = !row["is_verified"].isNull() && row["is_verified"].as<bool>(); } catch (...) { u["is_verified"] = false; }
            try { u["has_subscription"] = !row["has_subscription"].isNull() && row["has_subscription"].as<bool>(); } catch (...) { u["has_subscription"] = false; }
            try { u["is_banned"] = !row["is_banned"].isNull() && row["is_banned"].as<bool>(); } catch (...) { u["is_banned"] = false; }
            try { u["is_google_account"] = !row["is_google_account"].isNull() && row["is_google_account"].as<bool>(); } catch (...) { u["is_google_account"] = false; }
            try { u["account_type"] = row["account_type"].isNull() ? "personal" : row["account_type"].as<std::string>(); } catch (...) { u["account_type"] = "personal"; }
            try { u["store_description"] = row["store_description"].isNull() ? "" : row["store_description"].as<std::string>(); } catch (...) { u["store_description"] = ""; }
            try { u["store_address"] = row["store_address"].isNull() ? "" : row["store_address"].as<std::string>(); } catch (...) { u["store_address"] = ""; }
            u["auth_provider"] = u.get("is_google_account", false).asBool() ? "google" : "local";
            if (u.get("is_banned", false).asBool()) {
                Json::Value out; out["error"] = "Account suspended"; out["user"] = u;
                auto r = ::utils::jsonResponse(out);
                r->setStatusCode(k403Forbidden);
                return r;
            }
            Json::Value out;
            // The bearer token is deliberately NOT echoed back. The client
            // already holds it and only consumes `user` from this response;
            // returning the token would push a live credential into access
            // logs, APM traces and any telemetry that records bodies.
            // Do NOT return refresh_token from /me either — the client should
            // use /auth/refresh instead.
            out["user"] = u;
            return ::utils::jsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal";
            auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}
void AuthController::deleteAccount(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) {
        Json::Value out; out["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    std::string providedPassword;
    if (auto j = ::utils::JsonIn::parseBody(req)) {
        providedPassword = (*j).get("password", "").asString();
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [userId, ip, providedPassword]() {
        // Blocking Redis round-trip - must stay off the Drogon I/O thread.
        if (rateLimitedIp(ip, accountLimiter)) return tooManyRequests();
        if (rateLimitedIp("user:" + userId, accountLimiter)) return tooManyRequests();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        // Step-up authentication for password accounts: a leaked 15-minute
        // bearer token alone must not irreversibly delete the account.
        // Social-only accounts have no password_hash and skip this check.
        try {
            auto pw = db->execSqlSync("SELECT COALESCE(password_hash,'') AS password_hash FROM merchants WHERE id=$1", userId);
            if (pw.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            const std::string storedHash = pw[0]["password_hash"].as<std::string>();
            if (!storedHash.empty()) {
                if (providedPassword.empty()) {
                    Json::Value e; e["error"] = "password_required";
                    auto r = ::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); return r;
                }
                if (!services::PasswordService::verify(providedPassword, storedHash)) {
                    Json::Value e; e["error"] = "invalid_password";
                    auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); return r;
                }
            }
        } catch (const std::exception&) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {
            auto trx = db->newTransaction();
            if (!trx) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }
            trx->execSqlSync("DELETE FROM refresh_token_reuse WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM push_tokens WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM auth_identities WHERE user_id=$1", userId);
            auto res = trx->execSqlSync("DELETE FROM merchants WHERE id=$1 RETURNING id", userId);
            if (res.empty()) {
                trx->rollback();
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            trx.reset();
            ::utils::LruCache::incrementProductVersion();
            ::utils::LruCache::incrementReelVersion();
            // Invalidate the ban cache under the shared key so that both the
            // HTTP guard and the WebSocket guard observe the deletion.
            try { ::utils::LruCache::instance().del(::utils::banCacheKey(userId)); } catch (...) {}
            try { ::utils::RedisCache::instance().del(::utils::banCacheKey(userId)); } catch (...) {}
            Json::Value out; out["message"] = "deleted";
            return ::utils::jsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal";
            auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}
void AuthController::checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    std::string email = normalizeEmail(req->getParameter("email"));
    if (email.empty() || email.size() > 320) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, email]() {
        if (rateLimitedIp(ip, checkEmailLimiter)) return tooManyRequests();
        // Bound the aggregate and the per-address probing rate as well: the
        // per-IP bucket alone can be multiplied away by a botnet.
        if (rateLimitedIp("__global__", checkEmailGlobalLimiter)) return tooManyRequests();
        if (rateLimitedIp("target:" + email, checkEmailTargetLimiter)) return tooManyRequests();
        bool exists = false;
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db) { auto r = ::utils::jsonResponse(Json::Value(Json::objectValue)); r->setStatusCode(k503ServiceUnavailable); return r; }
            auto res = db->execSqlSync("SELECT 1 FROM merchants WHERE lower(email)=$1", email);
            exists = !res.empty();
        } catch (const std::exception& e) {
            LOG_WARN << "checkEmail failed: " << e.what();
            auto r = ::utils::jsonResponse(Json::Value(Json::objectValue));
            r->setStatusCode(k503ServiceUnavailable);
            return r;
        }
        Json::Value out; out["exists"] = exists;
        return ::utils::jsonResponse(out);
    }, std::move(cb));
}
void AuthController::verifyEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    std::string email = json ? (*json).get("email", "").asString() : req->getParameter("email");
    std::string code = json ? (*json).get("code", "").asString() : req->getParameter("code");
    email = normalizeEmail(email);
    if (email.empty() || email.size() > 320 || code.size() > 32) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (code.empty()) {
        const bool accepted = ::utils::WorkerPools::notificationPool().enqueue([ip, email]() {
            try {
                if (rateLimitedIp(ip, verifyEmailLimiter)) return;
                // Per-address bucket: the per-IP limit alone lets a botnet mail
                // a victim repeatedly and invalidate their outstanding code.
                if (rateLimitedIp("target:" + email, verifyEmailTargetLimiter)) return;
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;
                auto users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", email);
                if (users.empty()) return;
                queueVerificationEmail(users[0]["id"].as<std::string>(), email);
            } catch (...) {}
        });
        if (!accepted) LOG_WARN << "Verification resend dropped (notificationPool saturated)";
        Json::Value out; out["message"] = "If the address can be verified, a new code has been sent.";
        cb(::utils::jsonResponse(out));
        return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, email, code]() {
        if (rateLimitedIp(ip, verifyEmailLimiter)) return tooManyRequests();
        Json::Value out;
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        const std::string hash = codeHash(code);
        // Declared outside the try: Drogon COMMITS a transaction destroyed
        // during stack unwinding, which used to burn the verification code
        // (used_at set, uncommitted on paper) when the merchant UPDATE below
        // threw — the account stayed unverified with a consumed code.
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            auto rows = trx->execSqlSync(
                "UPDATE email_verification_tokens SET used_at=NOW() "
                "WHERE id = ("
                "    SELECT id FROM email_verification_tokens "
                "    WHERE lower(email)=$1 AND code_hash=$2 AND used_at IS NULL AND expires_at>NOW() AND attempts<5 "
                "    ORDER BY created_at DESC LIMIT 1 FOR UPDATE"
                ") RETURNING user_id",
                email, hash);
            if (rows.empty()) {
                // The counter must be clamped. The column has a
                // CHECK (attempts >= 0 AND attempts <= 5) constraint, so an
                // unbounded `attempts = attempts + 1` raises a constraint
                // violation once the counter is already at 5. The statement
                // then failed inside a swallowed catch block, the counter
                // never advanced and the OTP could be guessed indefinitely.
                try {
                    trx->execSqlSync(
                        "UPDATE email_verification_tokens SET attempts=LEAST(attempts+1,5) "
                        "WHERE lower(email)=$1 AND used_at IS NULL AND expires_at>NOW() AND attempts<5",
                        email);
                } catch (...) {}
                out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            }
            const std::string userId = rows[0]["user_id"].as<std::string>();
            trx->execSqlSync("UPDATE merchants SET is_verified=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
            out["verified"] = true;
            trx.reset();  // explicit commit before responding
            return ::utils::jsonResponse(out);
        } catch (...) {
            if (trx) { try { trx->rollback(); } catch (...) {} }
            out["error"]="verification_failed"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r;
        }
    }, std::move(cb));
}
void AuthController::requestPasswordReset(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = ::utils::JsonIn::parseBody(req);
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    if ((wantEmail && (normEmail.empty() || normEmail.size() > 320)) ||
        (!wantEmail && (normPhone.empty() || normPhone.size() > 32 || rawIdent.size() > 64))) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [ip, rawIdent, normEmail, normPhone, wantEmail]() {
        if (rateLimitedIp(ip, resetRequestLimiter)) return tooManyRequests();
        if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) return tooManyRequests();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        Json::Value out; out["message"] = "If the account exists, a reset code has been sent.";
        if (!db || !g_jwt) return ::utils::jsonResponse(out);
        try {
            drogon::orm::Result users{nullptr};
            if (wantEmail) {
                users = db->execSqlSync("SELECT id,email FROM merchants WHERE lower(email)=$1 LIMIT 1", normEmail);
            } else {
                users = db->execSqlSync("SELECT id,email FROM merchants WHERE phone=$1 OR phone=$2 LIMIT 1", normPhone, rawIdent);
            }
            if (!users.empty()) {
                const std::string userId = users[0]["id"].as<std::string>();
                std::string userEmail;
                try { userEmail = users[0]["email"].as<std::string>(); } catch (...) {}
                const std::string code = randomSixDigitCode();
                const std::string hash = codeHash(code);
                if (!code.empty() && !hash.empty() && !userEmail.empty()) {
                    db->execSqlSync("DELETE FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL", userId);
                    db->execSqlSync(
                        "INSERT INTO password_reset_tokens(user_id,email,code_hash,expires_at) VALUES($1,$2,$3,NOW()+INTERVAL '10 minutes')",
                        userId, userEmail, hash);
                    const bool sent = services::EmailService::send(
                        userEmail, "Ghassanstore — استعادة كلمة المرور",
                        "رمز استعادة كلمة المرور هو: " + code + "\n\nينتهي الرمز خلال 10 دقائق.");
                    if (!sent) LOG_WARN << "Password reset email provider unavailable for user=" << userId;
                    LOG_INFO << "Password reset code issued for user=" << userId;
                }
            }
        } catch (const std::exception& e) { LOG_WARN << "Password reset request failed: " << e.what(); }
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k202Accepted); return r;
    }, std::move(cb));
}
void AuthController::verifyResetCode(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json=::utils::JsonIn::parseBody(req);
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    if (rawIdent.empty() || rawIdent.size() > 320 || code.size()!=6) { Json::Value e; e["error"]="invalid_code"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    if ((wantEmail && normEmail.empty()) || (!wantEmail && normPhone.empty())) {
        Json::Value e; e["error"]="invalid_code"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, rawIdent, normEmail, normPhone, wantEmail, code]() {
        if (rateLimitedIp(ip, resetVerifyLimiter)) return tooManyRequests();
        if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) return tooManyRequests();
        Json::Value out; auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        try {
            drogon::orm::Result users{nullptr};
            if (wantEmail) users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", normEmail);
            else users = db->execSqlSync("SELECT id FROM merchants WHERE phone=NULLIF($1,'') OR phone=NULLIF($2,'') LIMIT 1", normPhone, rawIdent);
            if (users.empty()) { out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string userId = users[0]["id"].as<std::string>();
            auto trx = db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            try {
                auto rows = trx->execSqlSync("SELECT id,code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1 FOR UPDATE", userId);
                if (rows.empty()) { try { trx->rollback(); } catch (...) {} out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
                const std::string tokenId = rows[0]["id"].as<std::string>();
                std::string stored;
                try { stored = rows[0]["code_hash"].as<std::string>(); } catch (...) {}
                int attempts = 0;
                try { attempts = rows[0]["attempts"].as<int>(); } catch (...) {}
                if (attempts >= 5) {
                    try { trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId); } catch (...) {}
                    trx.reset();
                    out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string computed = codeHash(code);
                if (!computed.empty() && constantTimeEq(computed, stored)) {
                    try { trx->rollback(); } catch (...) {}
                    out["valid"]=true; return ::utils::jsonResponse(out);
                }
                const int next = attempts + 1;
                if (next >= 5) {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1, used_at=NOW() WHERE id=$2", next, tokenId);
                } else {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1 WHERE id=$2", next, tokenId);
                }
                trx.reset();
                out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            } catch (const drogon::orm::DrogonDbException&) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
        } catch (...) { out["error"]="verification_failed"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}
void AuthController::resetPassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json=::utils::JsonIn::parseBody(req);
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    const std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    std::string newPassword;
    if (json) {
        newPassword = (*json).get("new_password", "").asString();
        if (newPassword.empty()) newPassword = (*json).get("newPassword", "").asString();
    }
    if (newPassword.empty()) newPassword = req->getParameter("new_password");
    if (rawIdent.empty() || rawIdent.size() > 320 || code.size()!=6 || newPassword.size()<8 || newPassword.size()>256) { Json::Value e; e["error"]="invalid_request"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    if ((wantEmail && normEmail.empty()) || (!wantEmail && normPhone.empty())) {
        Json::Value e; e["error"]="invalid_request"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [ip, rawIdent, normEmail, normPhone, wantEmail, code, newPassword = std::move(newPassword)]() mutable {
        if (rateLimitedIp(ip, resetApplyLimiter)) return tooManyRequests();
        if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) return tooManyRequests();
        Json::Value out;
        auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        std::string userId;
        try {
            drogon::orm::Result users{nullptr};
            if (wantEmail) users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", normEmail);
            else users = db->execSqlSync("SELECT id FROM merchants WHERE phone=NULLIF($1,'') OR phone=NULLIF($2,'') LIMIT 1", normPhone, rawIdent);
            if (users.empty()) { out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            userId = users[0]["id"].as<std::string>();
            auto live = db->execSqlSync("SELECT code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1", userId);
            if (live.empty()) { out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            std::string stored;
            try { stored = live[0]["code_hash"].as<std::string>(); } catch (...) {}
            int attempts = 5;
            try { attempts = live[0]["attempts"].as<int>(); } catch (...) {}
            if (attempts >= 5) { out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string preHash = codeHash(code);
            if (preHash.empty() || !constantTimeEq(preHash, stored)) {
                try {
                    db->execSqlSync(
                        "UPDATE password_reset_tokens SET attempts=attempts+1, "
                        "used_at = CASE WHEN attempts + 1 >= 5 THEN NOW() ELSE used_at END "
                        "WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW()", userId);
                } catch (...) {}
                out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            }
        } catch (...) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        std::string hash;
        if (!services::PasswordService::hash(newPassword, hash)) { OPENSSL_cleanse(newPassword.data(), newPassword.size()); out["error"]="password_policy_failed"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
        OPENSSL_cleanse(newPassword.data(), newPassword.size());
        try {
            auto trx=db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            try {
                auto rows=trx->execSqlSync("SELECT id,code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1 FOR UPDATE", userId);
                if (rows.empty()) { try { trx->rollback(); } catch (...) {} out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
                std::string stored2;
                try { stored2 = rows[0]["code_hash"].as<std::string>(); } catch (...) {}
                int att2 = 5;
                try { att2 = rows[0]["attempts"].as<int>(); } catch (...) {}
                const std::string h=codeHash(code);
                if (att2 >= 5 || h.empty() || !constantTimeEq(h, stored2)) {
                    trx.reset();
                    out["error"]="invalid_code"; auto r=::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string tokenId=rows[0]["id"].as<std::string>();
                trx->execSqlSync("UPDATE merchants SET password_hash=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", hash, userId);
                trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId);
                trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
                trx.reset();
                out["message"]="password_reset_success"; out["ok"]=true;
                return ::utils::jsonResponse(out);
            } catch (const drogon::orm::DrogonDbException&) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
        } catch (const std::exception& e) { LOG_WARN << "Password reset commit failed: " << e.what(); out["error"]="reset_failed"; auto r=::utils::jsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}
void AuthController::pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    const auto json = ::utils::JsonIn::parseBody(req);
    const std::string token = [&]() {
        if (!json) return std::string{};
        const auto direct = (*json).get("token", "").asString();
        return direct.empty() ? (*json).get("fcm_token", "").asString() : direct;
    }();
    const std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty() || token.empty() || token.size() > 4096) {
        Json::Value out; out["error"] = "invalid_push_registration";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string platform = json ? (*json).get("platform", "android").asString() : "android";
    if (platform.size() > 32) platform = "android";
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [userId, token, platform, ip]() {
        if (!::utils::callerActive(userId)) return ::utils::accountSuspendedResponse();
        // Rate limiting hits Redis, which is a blocking network round-trip.
        // It must never run on a Drogon I/O thread, so it lives here and not
        // before offloadResponse.
        if (rateLimitedIp(ip, pushLimiter)) return tooManyRequests();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"]="database_unavailable";
            auto rr=::utils::jsonResponse(e);
            rr->setStatusCode(k503ServiceUnavailable);
            return rr;
        }
        try {
            db->execSqlSync(
                "INSERT INTO push_tokens (user_id,token,platform,last_seen_at) VALUES ($1,$2,$3,NOW()) "
                "ON CONFLICT (token) DO UPDATE SET user_id=EXCLUDED.user_id, platform=EXCLUDED.platform, last_seen_at=NOW()",
                userId, token, platform);
            Json::Value out; out["message"] = "registered";
            return ::utils::jsonResponse(out);
        } catch (...) {
            Json::Value e; e["error"]="registration_unavailable"; auto rr=::utils::jsonResponse(e); rr->setStatusCode(k503ServiceUnavailable); return rr;
        }
    }, std::move(cb));
}
void AuthController::agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    std::string auth = req->getHeader("Authorization");
    std::string uidStr;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uidStr = g_jwt->verifyAccessToken(auth.substr(7));
    if (uidStr.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    auto json = ::utils::JsonIn::parseBody(req);
    std::string channel;
    if (json) {
        channel = (*json).get("channel", "").asString();
        if (channel.empty()) channel = (*json).get("channel_name", "").asString();
        if (channel.empty()) channel = (*json).get("channelName", "").asString();
    }
    if (channel.empty()) channel = req->getParameter("channel");
    if (channel.empty()) channel = req->getParameter("channel_name");
    if (channel.empty()) channel = req->getParameter("channelName");
    if (channel.empty() || channel.size() > 64) { Json::Value e; e["error"]="invalid_channel"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    // The RTC uid is derived server-side from the authenticated user: a
    // client-chosen uid let a participant mint tokens as the peer (or any
    // third uid) in the channel. Deterministic per user also keeps re-joins
    // (voice<->video handoff) on the same RTC identity. The client already
    // joins with the uid returned in this response, so ignoring the
    // request's uid field is contract-compatible.
    int uid = 0;
    {
        const std::string digest = ::utils::JwtUtil::hmacSha256("agora-uid", uidStr);
        uint32_t raw = (static_cast<uint32_t>(static_cast<unsigned char>(digest[0])) << 24) |
                       (static_cast<uint32_t>(static_cast<unsigned char>(digest[1])) << 16) |
                       (static_cast<uint32_t>(static_cast<unsigned char>(digest[2])) << 8) |
                       static_cast<uint32_t>(static_cast<unsigned char>(digest[3]));
        uid = static_cast<int>((raw % 2000000000u) + 1u);
    }
    ::utils::offloadResponse(::utils::WorkerPools::callPool(), [ip, uidStr, channel, uid]() {
        if (!::utils::callerActive(uidStr)) return ::utils::accountSuspendedResponse();
        if (rateLimitedIp(ip, agoraLimiter)) return tooManyRequests();
        long long agoraHits = 0;
        if (::utils::RedisCache::instance().incrWithTtl("agora:tok:" + uidStr, 60, agoraHits) && agoraHits > 10) {
            Json::Value e; e["error"]="too_many_agora_tokens";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); return r;
        }
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db || !g_agora) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }
            const auto chk = db->execSqlSync(
                "SELECT 1 FROM calls WHERE channel=$1 AND (caller_id=$2 OR callee_id=$2) AND status IN ('ringing','accepted')",
                channel, uidStr);
            if (chk.empty()) { Json::Value e; e["error"]="forbidden"; auto r=::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); return r; }
            const std::string token = g_agora->generateToken(channel, uid);
            if (token.empty()) { Json::Value e; e["error"]="agora_token_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }
            Json::Value out; out["token"]=token; out["app_id"]=g_agora->getAppId(); out["channel"]=channel; out["channel_name"]=channel; out["uid"]=uid; out["expires_in"]=3600;
            return ::utils::jsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"]="internal"; auto r=::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}
void AuthController::activateProfessionalMode(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && auth.size() > 7 && g_jwt) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (userId.empty()) {
        Json::Value out; out["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    auto json = ::utils::JsonIn::parseBody(req);
    if (!json || !json->isObject()) {
        Json::Value e; e["error"] = "invalid_json";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto trimCopy = [](std::string s) {
        const auto f = s.find_first_not_of(" \t\n\r");
        if (f == std::string::npos) return std::string{};
        const auto l = s.find_last_not_of(" \t\n\r");
        return s.substr(f, l - f + 1);
    };
    std::string storeName = trimCopy((*json).get("store_name", (*json).get("name", "")).asString());
    std::string storeDesc = trimCopy((*json).get("store_description", "").asString());
    std::string storeAddress = trimCopy((*json).get("store_address", "").asString());
    std::string avatarUri = trimCopy((*json).get("avatar_uri", "").asString());
    std::string coverUri = trimCopy((*json).get("cover_uri", "").asString());
    if (storeName.size() < 2 || storeName.size() > 120) {
        Json::Value e; e["error"] = "invalid_store_name";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (storeDesc.size() > 1000) storeDesc = ::utils::truncateUtf8(storeDesc, 1000);
    if (storeAddress.size() > 300) storeAddress = ::utils::truncateUtf8(storeAddress, 300);
    if (avatarUri.size() > 2048 || coverUri.size() > 2048) {
        Json::Value e; e["error"] = "invalid_media_uri";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),
        [userId, storeName, storeDesc, storeAddress, avatarUri, coverUri]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {
            auto chk = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", userId);
            if (chk.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            bool banned = false;
            try { banned = !chk[0]["is_banned"].isNull() && chk[0]["is_banned"].as<bool>(); } catch (...) {}
            if (banned) {
                Json::Value e; e["error"] = "Account suspended";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); return r;
            }
            auto res = db->execSqlSync(
                "UPDATE merchants SET "
                "account_type='professional', "
                "name=$2, "
                "store_description=$3, "
                "store_address=$4, "
                "avatar_uri=CASE WHEN $5 <> '' THEN $5 ELSE avatar_uri END, "
                "cover_uri=CASE WHEN $6 <> '' THEN $6 ELSE cover_uri END, "
                "professional_activated_at=COALESCE(professional_activated_at, NOW()), "
                "updated_at=EXTRACT(EPOCH FROM NOW())*1000 "
                "WHERE id=$1 "
                "RETURNING id,email,name,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
                "COALESCE(cover_uri,'') AS cover_uri,is_verified,has_subscription,is_banned,"
                "COALESCE(is_google_account,false) AS is_google_account,"
                "COALESCE(account_type,'professional') AS account_type,"
                "COALESCE(store_description,'') AS store_description,"
                "COALESCE(store_address,'') AS store_address",
                userId, storeName, storeDesc, storeAddress, avatarUri, coverUri);
            if (res.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            try {
                db->execSqlSync("UPDATE products SET merchant_name=$1 WHERE merchant_id=$2 AND is_deleted=false", storeName, userId);
                db->execSqlSync("UPDATE reels SET merchant_name=$1 WHERE merchant_id=$2 AND is_deleted=false", storeName, userId);
                ::utils::LruCache::incrementProductVersion();
                ::utils::LruCache::incrementReelVersion();
            } catch (...) {}
            const auto& row = res[0];
            Json::Value u;
            u["id"] = row["id"].as<std::string>();
            try { u["email"] = row["email"].as<std::string>(); } catch (...) {}
            try { u["name"] = row["name"].as<std::string>(); } catch (...) {}
            try { u["phone"] = row["phone"].as<std::string>(); } catch (...) {}
            try { u["avatar_uri"] = row["avatar_uri"].as<std::string>(); } catch (...) {}
            u["avatar_url"] = u.get("avatar_uri", "").asString();
            try { u["cover_uri"] = row["cover_uri"].as<std::string>(); } catch (...) {}
            try { u["is_verified"] = !row["is_verified"].isNull() && row["is_verified"].as<bool>(); } catch (...) { u["is_verified"] = false; }
            try { u["has_subscription"] = !row["has_subscription"].isNull() && row["has_subscription"].as<bool>(); } catch (...) { u["has_subscription"] = false; }
            try { u["is_banned"] = !row["is_banned"].isNull() && row["is_banned"].as<bool>(); } catch (...) { u["is_banned"] = false; }
            try { u["is_google_account"] = !row["is_google_account"].isNull() && row["is_google_account"].as<bool>(); } catch (...) { u["is_google_account"] = false; }
            u["account_type"] = row["account_type"].isNull() ? "professional" : row["account_type"].as<std::string>();
            u["store_description"] = row["store_description"].isNull() ? "" : row["store_description"].as<std::string>();
            u["store_address"] = row["store_address"].isNull() ? "" : row["store_address"].as<std::string>();
            u["auth_provider"] = u.get("is_google_account", false).asBool() ? "google" : "local";
            Json::Value out;
            out["ok"] = true;
            out["user"] = u;
            return ::utils::jsonResponse(out);
        } catch (const std::exception& e) {
            LOG_ERROR << "activateProfessionalMode failed: " << e.what();
            Json::Value err; err["error"] = "internal";
            auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}
void AuthController::updateProfile(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && auth.size() > 7 && g_jwt) {
        userId = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (userId.empty()) {
        Json::Value out; out["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    auto json = ::utils::JsonIn::parseBody(req);
    if (!json || !json->isObject()) {
        Json::Value e; e["error"] = "invalid_json";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto trimCopy = [](std::string s) {
        const auto f = s.find_first_not_of(" \t\n\r");
        if (f == std::string::npos) return std::string{};
        const auto l = s.find_last_not_of(" \t\n\r");
        return s.substr(f, l - f + 1);
    };
    const bool hasName = (*json).isMember("name");
    const bool hasPhone = (*json).isMember("phone");
    const bool hasAvatar = (*json).isMember("avatar_uri") || (*json).isMember("avatarUri");
    const bool hasCover = (*json).isMember("cover_uri") || (*json).isMember("coverUri");
    auto getStr = [&](const char* snake, const char* camel) {
        if ((*json).isMember(snake)) return trimCopy((*json).get(snake, "").asString());
        if (camel && (*json).isMember(camel)) return trimCopy((*json).get(camel, "").asString());
        return std::string{};
    };
    const std::string name = getStr("name", nullptr);
    const std::string phone = getStr("phone", nullptr);
    const std::string avatarUri = getStr("avatar_uri", "avatarUri");
    const std::string coverUri = getStr("cover_uri", "coverUri");
    if (hasName && (name.size() < 2 || name.size() > 120)) {
        Json::Value e; e["error"] = "invalid_name";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (hasPhone && phone.size() > 32) {
        Json::Value e; e["error"] = "invalid_phone";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if ((hasAvatar && avatarUri.size() > 2048) || (hasCover && coverUri.size() > 2048) ||
        (hasAvatar && !avatarUri.empty() && !::utils::MediaCleanup::isAllowedPublicMediaReference(avatarUri, false)) ||
        (hasCover && !coverUri.empty() && !::utils::MediaCleanup::isAllowedPublicMediaReference(coverUri, false))) {
        Json::Value e; e["error"] = "invalid_media_uri";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(),
        [userId, hasName, name, hasPhone, phone, hasAvatar, avatarUri, hasCover, coverUri]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {
            auto chk = db->execSqlSync(
                "SELECT is_banned, COALESCE(name,'') AS name, COALESCE(phone,'') AS phone, "
                "COALESCE(avatar_uri,'') AS avatar_uri, COALESCE(cover_uri,'') AS cover_uri "
                "FROM merchants WHERE id=$1 LIMIT 1", userId);
            if (chk.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            bool banned = false;
            try { banned = !chk[0]["is_banned"].isNull() && chk[0]["is_banned"].as<bool>(); } catch (...) {}
            if (banned) {
                Json::Value e; e["error"] = "Account suspended";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); return r;
            }
            const auto& cur = chk[0];
            const std::string curName = cur["name"].isNull() ? "" : cur["name"].as<std::string>();
            const std::string newName = hasName ? name : curName;
            const std::string newPhone = hasPhone ? phone : (cur["phone"].isNull() ? "" : cur["phone"].as<std::string>());
            const std::string newAvatar = (hasAvatar && !avatarUri.empty()) ? avatarUri
                : (cur["avatar_uri"].isNull() ? "" : cur["avatar_uri"].as<std::string>());
            const std::string newCover = (hasCover && !coverUri.empty()) ? coverUri
                : (cur["cover_uri"].isNull() ? "" : cur["cover_uri"].as<std::string>());
            auto res = db->execSqlSync(
                "UPDATE merchants SET name=$2, phone=$3, avatar_uri=$4, cover_uri=$5, "
                "updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1 "
                "RETURNING id,email,name,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
                "COALESCE(cover_uri,'') AS cover_uri,is_verified,has_subscription,is_banned,"
                "COALESCE(is_google_account,false) AS is_google_account,"
                "COALESCE(account_type,'personal') AS account_type,"
                "COALESCE(store_description,'') AS store_description,"
                "COALESCE(store_address,'') AS store_address",
                userId, newName, newPhone, newAvatar, newCover);
            if (res.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            if (hasName && newName != curName) {
                try {
                    db->execSqlSync("UPDATE products SET merchant_name=$1 WHERE merchant_id=$2 AND is_deleted=false", newName, userId);
                    db->execSqlSync("UPDATE reels SET merchant_name=$1 WHERE merchant_id=$2 AND is_deleted=false", newName, userId);
                    ::utils::LruCache::incrementProductVersion();
                    ::utils::LruCache::incrementReelVersion();
                } catch (...) {}
            }
            const auto& row = res[0];
            Json::Value u;
            u["id"] = row["id"].as<std::string>();
            try { u["email"] = row["email"].as<std::string>(); } catch (...) {}
            try { u["name"] = row["name"].as<std::string>(); } catch (...) {}
            try { u["phone"] = row["phone"].as<std::string>(); } catch (...) {}
            try { u["avatar_uri"] = row["avatar_uri"].as<std::string>(); } catch (...) {}
            u["avatar_url"] = u.get("avatar_uri", "").asString();
            try { u["cover_uri"] = row["cover_uri"].as<std::string>(); } catch (...) {}
            try { u["is_verified"] = !row["is_verified"].isNull() && row["is_verified"].as<bool>(); } catch (...) { u["is_verified"] = false; }
            try { u["has_subscription"] = !row["has_subscription"].isNull() && row["has_subscription"].as<bool>(); } catch (...) { u["has_subscription"] = false; }
            try { u["is_banned"] = !row["is_banned"].isNull() && row["is_banned"].as<bool>(); } catch (...) { u["is_banned"] = false; }
            try { u["is_google_account"] = !row["is_google_account"].isNull() && row["is_google_account"].as<bool>(); } catch (...) { u["is_google_account"] = false; }
            u["account_type"] = row["account_type"].isNull() ? "personal" : row["account_type"].as<std::string>();
            u["store_description"] = row["store_description"].isNull() ? "" : row["store_description"].as<std::string>();
            u["store_address"] = row["store_address"].isNull() ? "" : row["store_address"].as<std::string>();
            u["auth_provider"] = u.get("is_google_account", false).asBool() ? "google" : "local";
            Json::Value out;
            out["ok"] = true;
            out["user"] = u;
            return ::utils::jsonResponse(out);
        } catch (const std::exception& e) {
            const std::string what = e.what();
            if (what.find("phone") != std::string::npos &&
                (what.find("unique") != std::string::npos || what.find("duplicate") != std::string::npos)) {
                Json::Value err; err["error"] = "phone_in_use";
                auto r = ::utils::jsonResponse(err); r->setStatusCode(k409Conflict); return r;
            }
            LOG_ERROR << "updateProfile failed: " << e.what();
            Json::Value err; err["error"] = "internal";
            auto r = ::utils::jsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}
void AuthController::periodicCleanup() {
    for (auto* limiter : allLimiters()) {
        try { limiter->cleanup(); } catch (...) {}
    }
}
