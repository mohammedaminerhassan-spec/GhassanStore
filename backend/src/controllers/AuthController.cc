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
#include <unordered_map>
#include <mutex>
#include <chrono>
using namespace drogon;

extern std::shared_ptr<drogon::orm::DbClient> g_db;
extern std::shared_ptr<services::AuthService> g_authService;
extern std::shared_ptr<services::AgoraService> g_agora;
extern std::shared_ptr<::utils::JwtUtil> g_jwt;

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
} authLimiter;

std::string clientIp(const HttpRequestPtr& req) {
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
    ::utils::WorkerPools::notificationPool().enqueue([userId, email]() {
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
}
}

void AuthController::login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (rateLimited(req)) {
        Json::Value out; out["error"] = "too_many_attempts";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k429TooManyRequests); cb(r); return;
    }
    auto json = req->getJsonObject();
    const std::string identifier = json ? ( (*json).get("identifier", (*json).get("email", "")) ).asString() : "";
    const std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [identifier, password]() {
        auto res = g_authService->loginNormal(identifier, password);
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
    const std::string password = json ? (*json)["password"].asString() : "";
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [email, name, phone, password]() {
        auto res = g_authService->signupNormal(email, name, phone, password);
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
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [idToken, email, name, avatar]() {
        auto res = g_authService->loginGoogle(idToken, email, name, avatar);
        Json::Value out;
        if (res.ok) {
            out["token"] = res.accessToken;
            out["refresh_token"] = res.refreshToken;
            out["user"] = res.userJson;
            return HttpResponse::newHttpJsonResponse(out);
        }
        out["error"] = "invalid_google_identity";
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
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [accessToken]() {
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
    const std::string refresh = json ? ((*json).isMember("refresh_token") ? (*json)["refresh_token"].asString() : (*json).get("refreshToken", "").asString()) : "";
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
    // Rate-limited: prevents unauthenticated user enumeration sweeps.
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
        ::utils::WorkerPools::notificationPool().enqueue([email]() {
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                if (!db) return;
                auto users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", email);
                if (users.empty()) return;
                queueVerificationEmail(users[0]["id"].as<std::string>(), email);
            } catch (...) {}
        });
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
    std::string email = json ? (*json).get("email", "").asString() : req->getParameter("email");
    email = normalizeEmail(email);
    if (email.empty() || email.size() > 320) {
        Json::Value out; out["error"] = "invalid_request";
        auto r = HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    ::utils::offloadResponse(::utils::WorkerPools::notificationPool(), [email]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        Json::Value out; out["message"] = "If the account exists, a reset code has been sent.";
        if (!db || !g_jwt) return HttpResponse::newHttpJsonResponse(out);
        try {
            auto users = db->execSqlSync("SELECT id FROM merchants WHERE lower(email)=$1 LIMIT 1", email);
            if (!users.empty()) {
                const std::string userId = users[0]["id"].as<std::string>();
                const std::string code = randomSixDigitCode();
                const std::string hash = codeHash(code);
                if (!code.empty() && !hash.empty()) {
                    db->execSqlSync("DELETE FROM password_reset_tokens WHERE user_id=$1 AND used_at IS NULL", userId);
                    db->execSqlSync(
                        "INSERT INTO password_reset_tokens(user_id,email,code_hash,expires_at) VALUES($1,$2,$3,NOW()+INTERVAL '15 minutes')",
                        userId, email, hash);
                    const bool sent = services::EmailService::send(
                        email, "Ghassanstore — استعادة كلمة المرور",
                        "رمز استعادة كلمة المرور هو: " + code + "\\n\\nينتهي الرمز خلال 15 دقيقة.");
                    if (!sent) LOG_WARN << "Password reset email provider unavailable for user=" << userId;
                    // P0 FIX: never return the reset code in the API response — even in dev.
                    // Previous `out["dev_code"]=code` leaked the credential whenever a dev
                    // build was exposed publicly. Devs read it from server logs instead.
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
    std::string email=json ? (*json).get("email","").asString() : req->getParameter("email");
    std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    email=normalizeEmail(email);
    if (email.empty() || code.size()!=6) { Json::Value e; e["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    ::utils::offloadResponse(::utils::WorkerPools::criticalPool(), [email, code]() {
        Json::Value out; auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        try {
            auto rows=db->execSqlSync("SELECT id FROM password_reset_tokens WHERE lower(email)=$1 AND code_hash=$2 AND used_at IS NULL AND expires_at>NOW() AND attempts<5 ORDER BY created_at DESC LIMIT 1", email, codeHash(code));
            if (!rows.empty()) { out["valid"]=true; return HttpResponse::newHttpJsonResponse(out); }
            // Root-cause fix: only burn attempts on the rows that could have
            // matched (same email+code window is impossible here since the exact
            // code missed) — increment ONLY the latest live row for this email so
            // an attacker cannot lock out the legitimate user with 5 random codes
            // while still bounding brute force. Cap: latest row only.
            db->execSqlSync("UPDATE password_reset_tokens SET attempts=attempts+1 WHERE id IN (SELECT id FROM password_reset_tokens WHERE lower(email)=$1 AND used_at IS NULL AND expires_at>NOW() ORDER BY created_at DESC LIMIT 1)", email);
            out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r;
        } catch (...) { out["error"]="verification_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
    }, std::move(cb));
}

void AuthController::resetPassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (rateLimited(req)) { Json::Value e; e["error"]="too_many_attempts"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return; }
    auto json=req->getJsonObject();
    const std::string email=normalizeEmail(json ? (*json).get("email","").asString() : req->getParameter("email"));
    const std::string code=json ? (*json).get("code","").asString() : req->getParameter("code");
    const std::string newPassword=json ? (*json).get("new_password", json->get("newPassword", "")).asString() : req->getParameter("new_password");
    if (email.empty() || code.size()!=6 || newPassword.size()<8 || newPassword.size()>256) { Json::Value e; e["error"]="invalid_request"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    ::utils::offloadResponse(::utils::WorkerPools::cpuPool(), [email, code, newPassword]() {
        Json::Value out;
        std::string hash;
        if (!services::PasswordService::hashPbkdf2(newPassword, hash)) { out["error"]="password_policy_failed"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
        auto db=g_db ? g_db : drogon::app().getDbClient();
        if (!db || !g_jwt) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
        try {
            auto trx=db->newTransaction();
            if (!trx) { out["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k503ServiceUnavailable); return r; }
            const std::string h=codeHash(code);
            auto rows=trx->execSqlSync("SELECT id,user_id FROM password_reset_tokens WHERE lower(email)=$1 AND code_hash=$2 AND used_at IS NULL AND expires_at>NOW() AND attempts<5 ORDER BY created_at DESC LIMIT 1 FOR UPDATE", email, h);
            if (rows.empty()) { out["error"]="invalid_code"; auto r=HttpResponse::newHttpJsonResponse(out); r->setStatusCode(k400BadRequest); return r; }
            const std::string tokenId=rows[0]["id"].as<std::string>(); const std::string userId=rows[0]["user_id"].as<std::string>();
            trx->execSqlSync("UPDATE merchants SET password_hash=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", hash, userId);
            trx->execSqlSync("UPDATE password_reset_tokens SET used_at=NOW() WHERE id=$1", tokenId);
            // Invalidate all active sessions after password reset.
            trx->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId);
            out["message"]="password_reset_success"; out["ok"]=true;
            return HttpResponse::newHttpJsonResponse(out);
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