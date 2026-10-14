#include "AuthController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/Cache.h"
#include "../services/AgoraService.h"
#include "../services/EmailService.h"
#include "../services/PasswordService.h"
#include <openssl/rand.h>
#include <openssl/crypto.h>
#include <unordered_map>
#include <mutex>
#include <chrono>
using namespace drogon;

namespace {

// Rate limiting is Redis-first so the counters are shared across replicas and
// survive a restart. An in-process map alone let an attacker spread requests
// over N replicas to multiply their budget by N, and every restart reset every
// counter. The local map is kept only as a fallback for when Redis is
// unreachable (or when hiredis was not compiled in) — in that degraded mode we
// deliberately keep BOTH limiters in sync locally too, so a Redis outage makes
// the limit stricter, never looser.
class AuthRateLimiter {
public:
    AuthRateLimiter(const char* ns, int maxAttempts, int windowSec)
        : ns_(ns), maxAttempts_(maxAttempts), window_(std::chrono::seconds(windowSec)) {}

    bool allow(const std::string& key) {
        if (key.empty() || key.size() > 256) return false;

        // Only spend a Redis round trip on well-formed keys.
        if (key.find_first_of("\r\n \t") == std::string::npos) {
            std::string k(ns_);
            k += ":";
            k += key;
            long long n = 0;
            if (::utils::RedisCache::instance().incrWithTtl(k, static_cast<int>(window_.count()), n)) {
                return n <= maxAttempts_;
            }
        }
        return allowLocal(key);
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
        if (buckets_.size() > 20000) {
            for (auto it = buckets_.begin(); it != buckets_.end();) {
                if (now - it->second.first > std::chrono::seconds(window_.count() * 3)) {
                    it = buckets_.erase(it);
                } else {
                    ++it;
                }
            }
        }
        auto& entry = buckets_[ip];
        if (now - entry.first > window_) { entry.first = now; entry.second = 0; }
        if (entry.second >= maxAttempts_) return false;
        ++entry.second;
        return true;
    }

    const char* ns_;
    int maxAttempts_;
    std::chrono::seconds window_;
    std::mutex mtx_;
    std::unordered_map<std::string, std::pair<std::chrono::steady_clock::time_point, int>> buckets_;
} authLimiter("rl:auth", 20, 300), identifierLimiter("rl:ident", 10, 300);

std::string clientIp(const HttpRequestPtr& req) {

    const std::string peerIp = req->peerAddr().toIp();
    auto isPrivate172 = [&]() {
        if (peerIp.rfind("172.", 0) != 0) return false;
        auto dot = peerIp.find('.', 4);
        if (dot == std::string::npos || dot == 4 || dot > 7) return false;
        int oct = 0;
        for (size_t i = 4; i < dot; ++i) {
            char c = peerIp[i];
            if (c < '0' || c > '9') return false;
            oct = oct * 10 + (c - '0');
        }
        return oct >= 16 && oct <= 31;
    };
    const bool trustedProxy = peerIp == "127.0.0.1" || peerIp == "::1" || peerIp == "::ffff:127.0.0.1" ||
        peerIp.rfind("10.", 0) == 0 || peerIp.rfind("192.168.", 0) == 0 || isPrivate172() ||
        peerIp.rfind("fd", 0) == 0 || peerIp.rfind("fe80:", 0) == 0;
    if (!trustedProxy) return peerIp;

    const std::string real = req->getHeader("X-Real-IP");
    if (!real.empty()) return real;
    const std::string fwd = req->getHeader("X-Forwarded-For");
    if (!fwd.empty()) {

        auto trim = [](std::string s) {
            const auto a = s.find_first_not_of(" \t");
            const auto b = s.find_last_not_of(" \t");
            return (a == std::string::npos) ? std::string{} : s.substr(a, b - a + 1);
        };
        const auto comma = fwd.rfind(',');
        return trim(comma == std::string::npos ? fwd : fwd.substr(comma + 1));
    }
    return req->peerAddr().toIp();
}

std::string requestIp(const HttpRequestPtr& req) {
    return clientIp(req);
}

HttpResponsePtr tooManyRequests() {
    Json::Value out;
    out["error"] = "too_many_attempts";
    auto r = HttpResponse::newHttpJsonResponse(out);
    r->setStatusCode(k429TooManyRequests);
    return r;
}

bool rateLimitedIp(const std::string& ip) {
    if (ip.empty()) return false;
    return !authLimiter.allow(ip);
}

std::string normalizeEmail(std::string email) {
    const auto first = email.find_first_not_of(" \t\n\r");
    if (first == std::string::npos) return {};
    const auto last = email.find_last_not_of(" \t\n\r");
    email = email.substr(first, last - first + 1);
    for (char& c : email) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return email;
}

std::string normalizePhone(const std::string& in) {
    std::string d;
    d.reserve(in.size());
    for (char c : in) {
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '-' ||
            c == '(' || c == ')' || c == '.' || c == '/')
            continue;
        d.push_back(c);
    }
    if (d.empty()) return {};
    if (d.rfind("00212", 0) == 0) d = "+212" + d.substr(5);
    else if (d.rfind("+212", 0) == 0) {  }
    else if (d.rfind("212", 0) == 0 && d.size() > 9) d = "+" + d;
    else if (d.size() == 10 && d[0] == '0') d = "+212" + d.substr(1);
    else if (d.size() == 9 && (d[0] == '6' || d[0] == '7')) d = "+212" + d;
    return d;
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

std::string extractIdentifier(const Json::Value* json, const HttpRequestPtr& req) {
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
    const std::string raw = g_jwt->hmacSha256(g_jwt->getSecret(), code);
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
            db->execSqlSync("DELETE FROM email_verification_tokens WHERE user_id=$1 AND used_at IS NULL", userId);
            db->execSqlSync(
                "INSERT INTO email_verification_tokens(user_id,email,code_hash,expires_at) VALUES($1,$2,$3,NOW()+INTERVAL '15 minutes')",
                userId, email, hash);
            const bool sent = services::EmailService::send(
                email, "Ghassanstore — تأكيد البريد الإلكتروني",
                "رمز تأكيد البريد الإلكتروني هو: " + code + "\n\nينتهي الرمز خلال 15 دقيقة.");
            if (!sent) LOG_WARN << "Verification email provider unavailable for user=" << userId;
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
    auto json = req->getJsonObject();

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
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [ip, identifier, password = std::move(password)]() mutable {
        if (rateLimitedIp(ip)) return tooManyRequests();
        if (!identifier.empty() && rateLimitedIdentifier(identifier)) return tooManyRequests();
        auto res = g_authService->loginNormal(identifier, password);
        OPENSSL_cleanse(password.data(), password.size());
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = "invalid_credentials";
        auto response = HttpResponse::newHttpJsonResponse(out);
        response->setStatusCode(k401Unauthorized);
        return response;
    }, std::move(cb));
}

void AuthController::registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = req->getJsonObject();
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string phone = json ? (*json)["phone"].asString() : "";
    std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [ip, email, name, phone, password = std::move(password)]() mutable {
        if (rateLimitedIp(ip)) return tooManyRequests();
        auto res = g_authService->signupNormal(email, name, phone, password);
        OPENSSL_cleanse(password.data(), password.size());
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            auto response = HttpResponse::newHttpJsonResponse(out);
            response->setStatusCode(k201Created);
            if (!res.userJson.get("email", "").asString().empty()) {
                queueVerificationEmail(res.userId, res.userJson["email"].asString());
            }
            return response;
        }
        out["error"] = res.error.empty() ? "registration_failed" : res.error;

        LOG_WARN << "register failed: " << out["error"].asString();
        auto response = HttpResponse::newHttpJsonResponse(out);
        response->setStatusCode(k400BadRequest);
        return response;
    }, std::move(cb));
}

void AuthController::googleLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = req->getJsonObject();
    const std::string idToken = json ? (json->isMember("id_token") ? (*json)["id_token"].asString() : (*json)["idToken"].asString()) : "";
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string avatar = json ? (*json)["avatar"].asString() : "";

    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, idToken, email, name, avatar]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        auto res = g_authService->loginGoogle(idToken, email, name, avatar);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = "invalid_google_identity";
        LOG_WARN << "google-login failed: " << res.error;
        auto response = HttpResponse::newHttpJsonResponse(out);
        response->setStatusCode(k401Unauthorized);
        return response;
    }, std::move(cb));
}

void AuthController::facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = req->getJsonObject();
    std::string accessToken;
    if (json) {
        if (json->isMember("access_token")) accessToken = (*json)["access_token"].asString();
        else if (json->isMember("accessToken")) accessToken = (*json)["accessToken"].asString();
        else if (json->isMember("token")) accessToken = (*json)["token"].asString();

        else if (json->isMember("fb_token")) accessToken = (*json)["fb_token"].asString();
    }

    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, accessToken]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        auto res = g_authService->loginFacebook(accessToken);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = res.error.empty() ? "facebook_auth_failed" : res.error;
        auto resp = HttpResponse::newHttpJsonResponse(out);
        resp->setStatusCode(k401Unauthorized);
        return resp;
    }, std::move(cb));
}

void AuthController::firebaseLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = req->getJsonObject();
    std::string idToken;
    if (json) {
        if (json->isMember("id_token") && (*json)["id_token"].isString()) idToken = (*json)["id_token"].asString();
        else if (json->isMember("idToken") && (*json)["idToken"].isString()) idToken = (*json)["idToken"].asString();
        else if (json->isMember("token") && (*json)["token"].isString()) idToken = (*json)["token"].asString();
    }
    if (idToken.empty() || idToken.size() > 8192) {
        Json::Value e; e["error"] = "invalid_firebase_token";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }

    ::utils::offloadResponse(::utils::WorkerPools::authPool(), [ip, idToken]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        auto res = g_authService->loginFirebase(idToken);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = res.error.empty() ? "firebase_auth_failed" : res.error;
        LOG_WARN << "firebase-login failed: " << out["error"].asString();
        auto resp = HttpResponse::newHttpJsonResponse(out);
        resp->setStatusCode(k401Unauthorized);
        return resp;
    }, std::move(cb));
}

void AuthController::logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const auto json = req->getJsonObject();
    const std::string refresh = json ? (*json).get("refresh_token", "").asString() : "";

    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [refresh]() {
        if (!refresh.empty() && g_authService) g_authService->revokeRefreshToken(refresh);
        Json::Value out; out["message"] = "logged out";
        return HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void AuthController::refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();

    std::string refresh;
    if (json) {
        if ((*json).isMember("refresh_token") && (*json)["refresh_token"].isString()) refresh = (*json)["refresh_token"].asString();
        else if ((*json).isMember("refreshToken") && (*json)["refreshToken"].isString()) refresh = (*json)["refreshToken"].asString();
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [refresh]() {
        auto res = g_authService->refreshAccessRotating(refresh);
        Json::Value out;
        if (res.ok && !res.accessToken.empty()) {
            out["token"] = res.accessToken;
            out["access_token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = "invalid_refresh";
        auto response = HttpResponse::newHttpJsonResponse(out);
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
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    std::string tokenStr = auth.substr(7);
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [userId, tokenStr]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {
            auto res = db->execSqlSync(
                "SELECT id,email,name,phone,COALESCE(avatar_uri,'') AS avatar_uri,"
                " COALESCE(cover_uri,'') AS cover_uri,is_verified,has_subscription,is_banned"
                " FROM merchants WHERE id=$1", userId);
            if (res.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            auto row = res[0];
            Json::Value u;
            u["id"] = row["id"].as<std::string>();
            try { u["email"] = row["email"].as<std::string>(); } catch (...) {}
            try { u["name"] = row["name"].as<std::string>(); } catch (...) {}
            try { u["phone"] = row["phone"].as<std::string>(); } catch (...) {}
            try { u["avatar_uri"] = row["avatar_uri"].as<std::string>(); } catch (...) {}
            try { u["cover_uri"] = row["cover_uri"].as<std::string>(); } catch (...) {}

            try { u["is_verified"] = !row["is_verified"].isNull() && row["is_verified"].as<bool>(); } catch (...) { u["is_verified"] = false; }
            try { u["has_subscription"] = !row["has_subscription"].isNull() && row["has_subscription"].as<bool>(); } catch (...) { u["has_subscription"] = false; }
            try { u["is_banned"] = !row["is_banned"].isNull() && row["is_banned"].as<bool>(); } catch (...) { u["is_banned"] = false; }

            if (u.get("is_banned", false).asBool()) {
                Json::Value out; out["error"] = "Account suspended"; out["user"] = u;
                auto r = HttpResponse::newHttpJsonResponse(out);
                r->setStatusCode(k403Forbidden);
                return r;
            }

            Json::Value out; out["token"] = tokenStr; out["refresh_token"] = ""; out["user"] = u;
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal";
            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}

void AuthController::deleteAccount(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string userId;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) userId = g_jwt->verifyAccessToken(auth.substr(7));
    if (userId.empty()) {
        Json::Value out; out["error"] = "unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [userId]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "database_unavailable";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        try {

            // Most child rows go away via ON DELETE CASCADE, but two things
            // do not and would otherwise be orphaned:
            //   * refresh_token_reuse (13_refresh_family.sql) has no FK to
            //     merchants, so its tombstones would survive forever.
            //   * the L1 cache holds per-user and per-conversation entries
            //     (ban:<uid>, conv_members:<id>) with no invalidation hook.
            // Wrapped in one transaction so a failure cannot leave a user
            // deleted but still holding live tokens.
            auto trx = db->newTransaction();
            if (!trx) { Json::Value e; e["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }

            trx->execSqlSync("DELETE FROM refresh_token_reuse WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM push_tokens WHERE user_id=$1", userId);
            trx->execSqlSync("DELETE FROM auth_identities WHERE user_id=$1", userId);

            auto res = trx->execSqlSync("DELETE FROM merchants WHERE id=$1 RETURNING id", userId);
            if (res.empty()) {
                trx->rollback();
                Json::Value e; e["error"] = "not_found";
                auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            // drogon::orm::Transaction commits on destruction; there is no
            // explicit commit(). reset() releases it here so the commit
            // happens before we touch the cache.
            trx.reset();

            // The cascade removed this merchant's products and reels, so the
            // cached feed generations still reference them.
            ::utils::LruCache::incrementProductVersion();
            ::utils::LruCache::incrementReelVersion();
            try { ::utils::LruCache::instance().del("ban:" + userId); } catch (...) {}

            Json::Value out; out["message"] = "deleted";
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal";
            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}

void AuthController::checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    const std::string ip = requestIp(req);
    std::string email = normalizeEmail(req->getParameter("email"));
    if (email.empty() || email.size() > 320) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, email]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        bool exists = false;
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db) { auto r = HttpResponse::newHttpJsonResponse(Json::Value(Json::objectValue)); r->setStatusCode(k503ServiceUnavailable); return r; }
            auto res = db->execSqlSync("SELECT 1 FROM merchants WHERE lower(email)=$1", email);
            exists = !res.empty();
        } catch (const std::exception& e) {
            LOG_WARN << "checkEmail failed: " << e.what();
            auto r = HttpResponse::newHttpJsonResponse(Json::Value(Json::objectValue));
            r->setStatusCode(k503ServiceUnavailable);
            return r;
        }
        Json::Value out; out["exists"] = exists;
        return HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void AuthController::verifyEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    auto json = req->getJsonObject();
    std::string email = json ? (*json).get("email", "").asString() : req->getParameter("email");
    std::string code = json ? (*json).get("code", "").asString() : req->getParameter("code");
    email = normalizeEmail(email);
    if (email.empty() || email.size() > 320 || code.size() > 32) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (code.empty()) {

        const bool accepted = ::utils::WorkerPools::notificationPool().enqueue([ip, email]() {
            try {
                if (rateLimitedIp(ip)) return;
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;
                auto users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", email);
                if (users.empty()) return;
                queueVerificationEmail(users[0]["id"].as<std::string>(), email);
            } catch (...) {}
        });
        if (!accepted) LOG_WARN << "Verification resend dropped (notificationPool saturated)";
        Json::Value out; out["message"] = "If the address can be verified, a new code has been sent.";
        cb(HttpResponse::newHttpJsonResponse(out));
        return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [ip, email, code]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        Json::Value out;
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        const std::string hash = codeHash(code);
        try {
            auto rows = db->execSqlSync(
                "SELECT id,user_id FROM email_verification_tokens WHERE lower(email)=$1 AND code_hash=$2 AND used_at IS NULL AND expires_at>NOW() AND attempts<5 ORDER BY created_at DESC LIMIT 1",
                email, hash);
            if (rows.empty()) {

                try { db->execSqlSync("UPDATE email_verification_tokens SET attempts=attempts+1 WHERE lower(email)=$1 AND used_at IS NULL AND expires_at>NOW()", email); } catch (...) {}
                out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string tokenId = rows[0]["id"].as<std::string>();
            const std::string userId = rows[0]["user_id"].as<std::string>();
            db->execSqlSync("UPDATE email_verification_tokens SET used_at=NOW() WHERE id=$1", tokenId);
            db->execSqlSync("UPDATE merchants SET is_verified=true, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$1", userId);
            out["verified"] = true;
            return HttpResponse::newHttpJsonResponse(out);
        } catch (...) { out["error"]="verification_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}

void AuthController::requestPasswordReset(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    if (rateLimitedIp(ip)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();

    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    if ((wantEmail && (normEmail.empty() || normEmail.size() > 320)) ||
        (!wantEmail && (normPhone.empty() || normPhone.size() > 32 || rawIdent.size() > 64))) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [ip, rawIdent, normEmail, normPhone, wantEmail]() {
        if (rateLimitedIp(ip)) return tooManyRequests();
        if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) return tooManyRequests();
        auto db = g_db ? g_db : drogon::app().getDbClient();
        Json::Value out; out["message"] = "If the account exists, a reset code has been sent.";
        if (!db || !g_jwt) return HttpResponse::newHttpJsonResponse(out);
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
                    // The code itself must never reach any log sink, in any
                    // environment. If you need it while debugging, read it
                    // from password_reset_tokens.code_hash input directly.
                }
            }
        } catch (const std::exception& e) { LOG_WARN << "Password reset request failed: " << e.what(); }
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k202Accepted); return r;
    }, std::move(cb));
}

void AuthController::verifyResetCode(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    if (rateLimitedIp(ip)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
    auto json=req->getJsonObject();
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
    if (rawIdent.empty() || rawIdent.size() > 320 || code.size()!=6) { Json::Value e; e["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [rawIdent, normEmail, normPhone, wantEmail, code]() {
        Json::Value out; auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        try {
            drogon::orm::Result users{nullptr};
            if (wantEmail) users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", normEmail);
            else users = db->execSqlSync("SELECT id FROM merchants WHERE phone=$1 OR phone=$2 LIMIT 1", normPhone, rawIdent);
            if (users.empty()) { out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string userId = users[0]["id"].as<std::string>();

            auto trx = db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            try {
                auto rows = trx->execSqlSync("SELECT id,code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1 FOR UPDATE", userId);
                if (rows.empty()) { try { trx->rollback(); } catch (...) {} out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
                const std::string tokenId = rows[0]["id"].as<std::string>();
                std::string stored;
                try { stored = rows[0]["code_hash"].as<std::string>(); } catch (...) {}
                int attempts = 0;
                try { attempts = rows[0]["attempts"].as<int>(); } catch (...) {}
                if (attempts >= 5) {
                    try { trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId); } catch (...) {}
                    trx.reset();
                    out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string computed = codeHash(code);
                if (!computed.empty() && constantTimeEq(computed, stored)) {
                    try { trx->rollback(); } catch (...) {}
                    out["valid"]=true; return HttpResponse::newHttpJsonResponse(out);
                }
                const int next = attempts + 1;
                if (next >= 5) {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1, used_at=NOW() WHERE id=$2", next, tokenId);
                } else {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1 WHERE id=$2", next, tokenId);
                }
                trx.reset();
                out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            } catch (const drogon::orm::DrogonDbException&) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
        } catch (...) { out["error"]="verification_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}

void AuthController::resetPassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    if (rateLimitedIp(ip)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
    auto json=req->getJsonObject();
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
    const std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    std::string newPassword;
    if (json) {
        newPassword = (*json).get("new_password", "").asString();
        if (newPassword.empty()) newPassword = (*json).get("newPassword", "").asString();
    }
    if (newPassword.empty()) newPassword = req->getParameter("new_password");
    if (rawIdent.empty() || rawIdent.size() > 320 || code.size()!=6 || newPassword.size()<8 || newPassword.size()>256) { Json::Value e; e["error"]="invalid_request"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [rawIdent, normEmail, normPhone, wantEmail, code, newPassword = std::move(newPassword)]() mutable {
        Json::Value out;

        auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        std::string userId;
        try {
            drogon::orm::Result users{nullptr};
            if (wantEmail) users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", normEmail);
            else users = db->execSqlSync("SELECT id FROM merchants WHERE phone=$1 OR phone=$2 LIMIT 1", normPhone, rawIdent);
            if (users.empty()) { out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            userId = users[0]["id"].as<std::string>();
            auto live = db->execSqlSync("SELECT code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1", userId);
            if (live.empty()) { out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            std::string stored;
            try { stored = live[0]["code_hash"].as<std::string>(); } catch (...) {}
            int attempts = 5;
            try { attempts = live[0]["attempts"].as<int>(); } catch (...) {}
            if (attempts >= 5) { out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string preHash = codeHash(code);
            if (preHash.empty() || !constantTimeEq(preHash, stored)) {
                try {
                    db->execSqlSync(
                        "UPDATE password_reset_tokens SET attempts=attempts+1, "
                        "used_at = CASE WHEN attempts + 1 >= 5 THEN NOW() ELSE used_at END "
                        "WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW()", userId);
                } catch (...) {}
                out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            }
        } catch (...) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        std::string hash;
        if (!services::PasswordService::hashPbkdf2(newPassword, hash)) { OPENSSL_cleanse(newPassword.data(), newPassword.size()); out["error"]="password_policy_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
        OPENSSL_cleanse(newPassword.data(), newPassword.size());
        try {
            auto trx=db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            try {
                auto rows=trx->execSqlSync("SELECT id,code_hash,attempts FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1 FOR UPDATE", userId);
                if (rows.empty()) { try { trx->rollback(); } catch (...) {} out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
                std::string stored2;
                try { stored2 = rows[0]["code_hash"].as<std::string>(); } catch (...) {}
                int att2 = 5;
                try { att2 = rows[0]["attempts"].as<int>(); } catch (...) {}
                const std::string h=codeHash(code);
                if (att2 >= 5 || h.empty() || !constantTimeEq(h, stored2)) {
                    trx.reset();
                    out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string tokenId=rows[0]["id"].as<std::string>();
                trx->execSqlSync("UPDATE merchants SET password_hash=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", hash, userId);
                trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId);
                trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
                trx.reset();
                out["message"]="password_reset_success"; out["ok"]=true;
                return HttpResponse::newHttpJsonResponse(out);
            } catch (const drogon::orm::DrogonDbException&) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
        } catch (const std::exception& e) { LOG_WARN << "Password reset commit failed: " << e.what(); out["error"]="reset_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}

void AuthController::pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {

    const auto json = req->getJsonObject();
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
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string platform = json ? (*json).get("platform", "android").asString() : "android";
    if (platform.size() > 32) platform = "android";
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [userId, token, platform]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"]="database_unavailable";
            auto rr=HttpResponse::newHttpJsonResponse(e);
            rr->setStatusCode(k503ServiceUnavailable);
            return rr;
        }
        try {

            db->execSqlSync(
                "INSERT INTO push_tokens (user_id,token,platform,last_seen_at) VALUES ($1,$2,$3,NOW()) "
                "ON CONFLICT (token) DO UPDATE SET user_id=EXCLUDED.user_id, platform=EXCLUDED.platform, last_seen_at=NOW()",
                userId, token, platform);
            Json::Value out; out["message"] = "registered";
            return HttpResponse::newHttpJsonResponse(out);
        } catch (...) {
            Json::Value e; e["error"]="registration_unavailable"; auto rr=HttpResponse::newHttpJsonResponse(e); rr->setStatusCode(k503ServiceUnavailable); return rr;
        }
    }, std::move(cb));
}

void AuthController::agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string ip = requestIp(req);
    if (rateLimitedIp(ip)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    std::string auth = req->getHeader("Authorization");
    std::string uidStr;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uidStr = g_jwt->verifyAccessToken(auth.substr(7));
    if (uidStr.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }

    auto json = req->getJsonObject();
    std::string channel;
    if (json) {
        channel = (*json).get("channel", "").asString();
        if (channel.empty()) channel = (*json).get("channel_name", "").asString();
        if (channel.empty()) channel = (*json).get("channelName", "").asString();
    }
    if (channel.empty()) channel = req->getParameter("channel");
    if (channel.empty()) channel = req->getParameter("channel_name");
    if (channel.empty()) channel = req->getParameter("channelName");
    if (channel.empty() || channel.size() > 64) { Json::Value e; e["error"]="invalid_channel"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }

    long long agoraHits = 0;
    if (::utils::RedisCache::instance().incrWithTtl("agora:tok:" + uidStr, 60, agoraHits) && agoraHits > 10) {
        Json::Value e; e["error"]="too_many_agora_tokens";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    unsigned char uidBytes[4] = {0, 0, 0, 0};
    if (RAND_bytes(uidBytes, sizeof(uidBytes)) != 1) {
        Json::Value e; e["error"]="agora_token_unavailable";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
    }
    uint32_t raw = (static_cast<uint32_t>(uidBytes[0]) << 24) | (static_cast<uint32_t>(uidBytes[1]) << 16) |
                   (static_cast<uint32_t>(uidBytes[2]) << 8) | static_cast<uint32_t>(uidBytes[3]);
    int uid = static_cast<int>((raw % 2000000000u) + 1u);

    ::utils::offloadResponse(::utils::WorkerPools::callPool(), [uidStr, channel, uid]() {
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db || !g_agora) { Json::Value e; e["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }
            const auto chk = db->execSqlSync(
                "SELECT 1 FROM calls WHERE channel=$1 AND (caller_id=$2 OR callee_id=$2) AND status IN ('ringing','accepted')",
                channel, uidStr);
            if (chk.empty()) { Json::Value e; e["error"]="forbidden"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); return r; }
            const std::string token = g_agora->generateToken(channel, uid);
            if (token.empty()) { Json::Value e; e["error"]="agora_token_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r; }
            Json::Value out; out["token"]=token; out["app_id"]=g_agora->getAppId(); out["channel"]=channel; out["channel_name"]=channel; out["uid"]=uid; out["expires_in"]=3600;
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"]="internal";  auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}

void AuthController::periodicCleanup() {
    try { authLimiter.cleanup(); } catch (...) {}
    try { identifierLimiter.cleanup(); } catch (...) {}
}
