#include "AuthController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../services/AgoraService.h"
#include "../services/EmailService.h"
#include "../services/PasswordService.h"
#include <openssl/rand.h>
#include <openssl/crypto.h>
#include <unordered_map>
#include <mutex>
#include <chrono>
using namespace drogon;

// P1 FIX: g_db/g_authService/g_agora/g_jwt declared in utils/Globals.h — no per-file re-extern.

namespace {
// Lightweight fixed-window limiter for CPU-heavy auth endpoints (PBKDF2 runs on
// the small cpuPool). Bounds per-IP attempts to prevent brute-force and CPU-pool
// saturation. Entries are pruned on access to keep memory bounded.
class AuthRateLimiter {
public:
    bool allow(const std::string& ip) {
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        if (window_.size() > 20000) {
            for (auto it = window_.begin(); it != window_.end();) {
                if (now - it->second.first > std::chrono::minutes(15)) {
                    it = window_.erase(it);
                } else {
                    ++it;
                }
            }
        }
        auto& [stamp, count] = window_[ip];
        if (now - stamp > std::chrono::minutes(5)) { stamp = now; count = 0; }
        if (count >= kMaxAttempts) return false;
        ++count;
        return true;
    }
private:
    static constexpr int kMaxAttempts = 20;
    std::mutex mtx_;
    std::unordered_map<std::string, std::pair<std::chrono::steady_clock::time_point, int>> window_;
} authLimiter, identifierLimiter;

std::string clientIp(const HttpRequestPtr& req) {
    // P0 FIX: X-Real-IP/X-Forwarded-For are client-controlled unless the peer
    // is our own nginx/docker gateway. Only trust proxy headers from loopback
    // or private ranges; otherwise use the direct peer address.
    const std::string peerIp = req->peerAddr().toIp();
    auto isPrivate172 = [&]() {
        if (peerIp.rfind("172.", 0) != 0) return false;
        auto dot = peerIp.find('.', 4);
        if (dot == std::string::npos) return false;
        try { int oct = std::stoi(peerIp.substr(4, dot - 4)); return oct >= 16 && oct <= 31; }
        catch (...) { return false; }
    };
    const bool trustedProxy = peerIp == "127.0.0.1" || peerIp == "::1" || peerIp == "::ffff:127.0.0.1" ||
        peerIp.rfind("10.", 0) == 0 || peerIp.rfind("192.168.", 0) == 0 || isPrivate172() ||
        peerIp.rfind("fd", 0) == 0 || peerIp.rfind("fe80:", 0) == 0;
    if (!trustedProxy) return peerIp;
    // Prefer nginx-provided X-Real-IP (set via set_real_ip_from in nginx.conf).
    // X-Forwarded-For is client-controlled: only use its LAST entry trimmed,
    // and never trust the first entry blindly (spoofable).
    const std::string real = req->getHeader("X-Real-IP");
    if (!real.empty()) return real;
    const std::string fwd = req->getHeader("X-Forwarded-For");
    if (!fwd.empty()) {
        // Take the last entry (closest proxy) and trim whitespace.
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

bool rateLimited(const HttpRequestPtr& req) {
    const std::string ip = clientIp(req);
    if (ip.empty()) return false; // no peer info: do not block on metadata absence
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

// Unified phone normalization: strip spaces/dashes/parens/dots, 06/07 -> +212.
// Accepts 06XXXXXXXX, +2126XXXXXXXX, 00212..., 212... (all stripped first).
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
    else if (d.rfind("+212", 0) == 0) { /* already canonical */ }
    else if (d.rfind("212", 0) == 0 && d.size() > 9) d = "+" + d;
    else if (d.size() == 10 && d[0] == '0') d = "+212" + d.substr(1);
    else if (d.size() == 9 && (d[0] == '6' || d[0] == '7')) d = "+212" + d;
    return d;
}

inline bool isEmailIdent(const std::string& s) { return s.find('@') != std::string::npos; }

// Per-identifier key: lowercased email or canonical +212 phone.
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

// Extract unified identifier: `identifier` wins, then `email`, then `phone`
// (body first, query params as fallback for legacy clients).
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
    // Root-cause fix: hmacSha256 returns 32 RAW bytes (may contain NUL) which
    // PostgreSQL TEXT truncates/compares unreliably. Hex-encode so the stored
    // value is deterministic ASCII. NOTE: previously-issued codes stored as raw
    // bytes will not match; users simply re-request a code (15-min TTL).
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
    // P1 FIX: راقب إرجاع enqueue — عند تشبع notificationPool كان الإيميل يُفقد
    // بصمت. الرفض يُسجل الآن (المسار best-effort بطبيعته: العميل يطلب إعادة).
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
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();
    // Unified login: identifier = email OR phone (phone normalized server-side).
    std::string identifier;
    if (json) {
        identifier = (*json).get("identifier", "").asString();
        if (identifier.empty()) identifier = (*json).get("email", "").asString();
        if (identifier.empty()) identifier = (*json).get("phone", "").asString();
    }
    if (!identifier.empty() && rateLimitedIdentifier(identifier)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [identifier, password = std::move(password)]() mutable {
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
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string phone = json ? (*json)["phone"].asString() : "";
    std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [email, name, phone, password = std::move(password)]() mutable {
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
        // No PII: log only the error code so phone-side 400s are diagnosable.
        LOG_WARN << "register failed: " << out["error"].asString();
        auto response = HttpResponse::newHttpJsonResponse(out);
        response->setStatusCode(k400BadRequest);
        return response;
    }, std::move(cb));
}

void AuthController::googleLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();
    const std::string idToken = json ? (json->isMember("id_token") ? (*json)["id_token"].asString() : (*json)["idToken"].asString()) : "";
    const std::string email = json ? (*json)["email"].asString() : "";
    const std::string name = json ? (*json)["name"].asString() : "";
    const std::string avatar = json ? (*json)["avatar"].asString() : "";
    // P1: Google verify does sync HTTPS (JWKS/certs fetch, up to ~15s) + DB —
    // must run on aiPool, never cpuPool (PBKDF2 pool starvation).
    ::utils::offloadResponse(::utils::WorkerPools::aiPool(), [idToken, email, name, avatar]() {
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
    auto json = req->getJsonObject();
    std::string accessToken;
    if (json) {
        if (json->isMember("access_token")) accessToken = (*json)["access_token"].asString();
        else if (json->isMember("accessToken")) accessToken = (*json)["accessToken"].asString();
        else if (json->isMember("token")) accessToken = (*json)["token"].asString();
        // P0-6 FIX: كان هنا شرط مكرر accessToken لا يُنفَّذ أبداً — استبدلناه بـ fb_token
        else if (json->isMember("fb_token")) accessToken = (*json)["fb_token"].asString();
    }
    // P1: Facebook verify does sync HTTPS (Graph API, up to ~15s) + DB —
    // must run on aiPool, never cpuPool (PBKDF2 pool starvation).
    ::utils::offloadResponse(::utils::WorkerPools::aiPool(), [accessToken]() {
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
    // Firebase verification does sync HTTPS (cert fetch, rare) + DB — aiPool.
    ::utils::offloadResponse(::utils::WorkerPools::aiPool(), [idToken]() {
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
    // Token revocation touches PostgreSQL. Keep it outside the reactor and make
    // logout idempotent: an already-revoked refresh token still yields success.
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [refresh]() {
        if (!refresh.empty() && g_authService) g_authService->revokeRefreshToken(refresh);
        Json::Value out; out["message"] = "logged out";
        return HttpResponse::newHttpJsonResponse(out);
    }, std::move(cb));
}

void AuthController::refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();
    // Malformed-type guard: asString() on array/object throws Json::LogicError
    // before offload (Drogon 500). Fail 400 instead.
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
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [userId]() {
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
            // P0 FIX: previously SELECTed is_verified/has_subscription/is_banned then
            // silently dropped them — Android could never gate unverified/banned UX.
            try { u["is_verified"] = !row["is_verified"].isNull() && row["is_verified"].as<bool>(); } catch (...) { u["is_verified"] = false; }
            try { u["has_subscription"] = !row["has_subscription"].isNull() && row["has_subscription"].as<bool>(); } catch (...) { u["has_subscription"] = false; }
            try { u["is_banned"] = !row["is_banned"].isNull() && row["is_banned"].as<bool>(); } catch (...) { u["is_banned"] = false; }
            // LoginResponseDto-compatible envelope used by Android fetchMe()
            Json::Value out; out["token"] = ""; out["refresh_token"] = ""; out["user"] = u;
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal"; /* internal exception detail intentionally not returned to clients */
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
            // FK ON DELETE CASCADE wipes products/reels/messages/tokens/subscriptions.
            auto res = db->execSqlSync("DELETE FROM merchants WHERE id=$1 RETURNING id", userId);
            if (res.empty()) {
                Json::Value e; e["error"] = "not_found";
                auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); return r;
            }
            try { db->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId); } catch (...) {}
            Json::Value out; out["message"] = "deleted";
            return HttpResponse::newHttpJsonResponse(out);
        } catch (const std::exception& e) {
            Json::Value err; err["error"] = "internal"; /* internal exception detail intentionally not returned to clients */
            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}

void AuthController::checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P1 enumeration guard: require a valid session — unauthenticated callers
    // get a generic message instead of an existence oracle. Rate-limit below
    // stays as defense-in-depth.
    // TODO: if product needs anonymous pre-register UX, add CAPTCHA-gated
    // anonymous path instead of reopening this endpoint.
    {
        std::string auth = req->getHeader("Authorization");
        std::string uid;
        if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
        if (uid.empty()) {
            Json::Value out; out["exists"] = false; out["message"] = "check requires auth";
            auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k401Unauthorized); cb(r); return;
        }
    }
    // Rate-limited: prevents authenticated user enumeration sweeps.
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    std::string email = req->getParameter("email");
    email.erase(0, email.find_first_not_of(" \t\n\r"));
    email.erase(email.find_last_not_of(" \t\n\r") + 1);
    for (auto &c : email) c = std::tolower((unsigned char)c);
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [email]() {
        bool exists = false;
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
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
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();
    std::string email = json ? (*json).get("email", "").asString() : req->getParameter("email");
    std::string code = json ? (*json).get("code", "").asString() : req->getParameter("code");
    email = normalizeEmail(email);
    if (email.empty() || email.size() > 320 || code.size() > 32) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (code.empty()) {
        // Resend path used by Android. Do not reveal account existence.
        const bool accepted = ::utils::WorkerPools::notificationPool().enqueue([email]() {
            try {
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
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [email, code]() {
        Json::Value out;
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        const std::string hash = codeHash(code);
        try {
            auto rows = db->execSqlSync(
                "SELECT id,user_id FROM email_verification_tokens WHERE lower(email)=$1 AND code_hash=$2 AND used_at IS NULL AND expires_at>NOW() AND attempts<5 ORDER BY created_at DESC LIMIT 1",
                email, hash);
            if (rows.empty()) {
                // Root-cause fix: count the failed attempt so codes cannot be
                // brute-forced indefinitely within the 15-min window.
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
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();
    // Unified: identifier = email OR phone (legacy email/phone keys accepted).
    const std::string rawIdent = extractIdentifier(json ? json.get() : nullptr, req);
    if (!rawIdent.empty() && rateLimitedIdentifier(rawIdent)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    const bool wantEmail = isEmailIdent(rawIdent);
    const std::string normEmail = wantEmail ? normalizeEmail(rawIdent) : std::string{};
    const std::string normPhone = wantEmail ? std::string{} : normalizePhone(rawIdent);
    if ((wantEmail && (normEmail.empty() || normEmail.size() > 320)) ||
        (!wantEmail && (normPhone.empty() || normPhone.size() > 32 || rawIdent.size() > 64))) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [rawIdent, normEmail, normPhone, wantEmail]() {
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
                    LOG_INFO << "Password reset code issued for user=" << userId << " (dev builds: see server log)";
                    if (isDevEnvironment()) LOG_INFO << "DEV reset code for user=" << userId << " code=" << code;
                }
            }
        } catch (const std::exception& e) { LOG_WARN << "Password reset request failed: " << e.what(); }
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k202Accepted); return r;
    }, std::move(cb));
}

void AuthController::verifyResetCode(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (rateLimited(req)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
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
            // FOR UPDATE inside transaction: lock the live row while comparing
            // in constant time and burning an attempt. Commit-on-destruct via reset().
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
                    trx.reset(); // commit invalidation
                    out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string computed = codeHash(code);
                if (!computed.empty() && constantTimeEq(computed, stored)) {
                    try { trx->rollback(); } catch (...) {} // read-only: release lock
                    out["valid"]=true; return HttpResponse::newHttpJsonResponse(out);
                }
                const int next = attempts + 1;
                if (next >= 5) {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1, used_at=NOW() WHERE id=$2", next, tokenId);
                } else {
                    trx->execSqlSync("UPDATE password_reset_tokens SET attempts=$1 WHERE id=$2", next, tokenId);
                }
                trx.reset(); // commit attempt burn
                out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
            } catch (const drogon::orm::DrogonDbException&) {
                try { trx->rollback(); } catch (...) {}
                throw;
            }
        } catch (...) { out["error"]="verification_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}

void AuthController::resetPassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (rateLimited(req)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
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
        // CPU-DoS guard: constant-time code pre-check BEFORE ~150ms PBKDF2 so
        // random codes cannot burn cpuPool. Transactional FOR UPDATE below is
        // authoritative (pre-check best-effort, TOCTOU-safe). Per-identifier
        // 20/5min above bounds residual saturation.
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
                    if (attempts + 1 >= 5) db->execSqlSync("UPDATE password_reset_tokens SET attempts=attempts+1, used_at=NOW() WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW()", userId);
                    else db->execSqlSync("UPDATE password_reset_tokens SET attempts=attempts+1 WHERE user_id=$1 AND used_at IS NULL AND expires_at>NOW()", userId);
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
                    try {
                        if (att2 + 1 >= 5) trx->execSqlSync("UPDATE password_reset_tokens SET attempts=attempts+1, used_at=NOW() WHERE id=$1", rows[0]["id"].as<std::string>());
                        else trx->execSqlSync("UPDATE password_reset_tokens SET attempts=attempts+1 WHERE id=$1", rows[0]["id"].as<std::string>());
                    } catch (...) {}
                    trx.reset(); // commit attempt burn + invalidation
                    out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
                }
                const std::string tokenId=rows[0]["id"].as<std::string>();
                trx->execSqlSync("UPDATE merchants SET password_hash=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", hash, userId);
                trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId);
                trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
                trx.reset(); // commit (Drogon commits on successful destruction)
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
    const std::string token = [&]() {
        auto json = req->getJsonObject();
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
    const auto json = req->getJsonObject();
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
            // Multi-device source of truth. Never fall back to the pre-migration
            // schema where id == user_id; that silently destroys other devices.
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

    // P0.8 FIX: Deterministic UID server-owned — client cannot choose Agora UID (prevents impersonation)
    // Use crc32(userId) % 2000000000 + 1 as stable numeric UID (Agora requires uint32 >0)
    auto uidFromUser = [](const std::string& userId)->int {
        uint32_t crc = 0xFFFFFFFF;
        for (unsigned char c : userId) { crc ^= c; for(int i=0;i<8;i++) crc = (crc>>1) ^ (0xEDB88320 & -(crc & 1)); }
        crc = ~crc;
        return (int)((crc % 1999999999) + 1);
    };
    int uid = uidFromUser(uidStr);

    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [uidStr, channel, uid]() {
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
            Json::Value err; err["error"]="internal"; /* internal exception intentionally not returned to client */ auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); return r;
        }
    }, std::move(cb));
}