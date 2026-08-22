#include "AuthController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"

extern std::shared_ptr<services::AuthService>  g_authService;
extern std::shared_ptr<services::AgoraService> g_agora;
extern std::shared_ptr<apputils::JwtUtil>      g_jwt;

// ── Helper: extract JWT user id from Authorization header ──
static std::string extractUserId(const drogon::HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0)
        return g_jwt->verifyAccessToken(auth.substr(7));
    return "";
}

// ── POST /api/v1/auth/login ──
void AuthController::login(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json     = req->getJsonObject();
    std::string email    = json ? (*json)["email"].asString()    : "";
    std::string password = json ? (*json)["password"].asString() : "";
    auto res = g_authService->loginNormal(email, password);
    Json::Value out;
    if (res.ok) {
        out["token"]         = res.accessToken;
        out["refresh_token"] = res.refreshToken;
        out["user"]          = res.userJson;
        cb(HttpResponse::newHttpJsonResponse(out));
    } else {
        out["error"] = res.error;
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k401Unauthorized);
        cb(r);
    }
}

// ── POST /api/v1/auth/register ──
void AuthController::registerUser(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json         = req->getJsonObject();
    std::string email    = json ? (*json)["email"].asString()    : "";
    std::string name     = json ? (*json)["name"].asString()     : "";
    std::string phone    = json ? (*json)["phone"].asString()    : "";
    std::string password = json ? (*json)["password"].asString() : "";
    auto res = g_authService->signupNormal(email, name, phone, password);
    Json::Value out;
    if (res.ok) {
        out["token"]         = res.accessToken;
        out["refresh_token"] = res.refreshToken;
        out["user"]          = res.userJson;
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k201Created);
        cb(r);
    } else {
        out["error"] = res.error;
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k400BadRequest);
        cb(r);
    }
}

// ── POST /api/v1/auth/facebook-login ──
// Mobile sends: { fb_user_id, email, name, avatar } from Facebook SDK
void AuthController::facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json         = req->getJsonObject();
    std::string fbId  = json ? (*json)["fb_user_id"].asString() : "";
    if (fbId.empty())  fbId = json ? (*json)["user_id"].asString() : "";
    std::string email  = json ? (*json)["email"].asString()  : "";
    std::string name   = json ? (*json)["name"].asString()   : "";
    std::string avatar = json ? (*json)["avatar"].asString() : "";
    if (avatar.empty()) avatar = json ? (*json)["photo_url"].asString() : "";
    auto res = g_authService->loginFacebook(fbId, email, name, avatar);
    Json::Value out;
    if (res.ok) {
        out["token"]         = res.accessToken;
        out["refresh_token"] = res.refreshToken;
        out["user"]          = res.userJson;
        cb(HttpResponse::newHttpJsonResponse(out));
    } else {
        out["error"] = res.error;
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k401Unauthorized);
        cb(r);
    }
}

// ── POST /api/v1/auth/x-login  (Twitter / X) ──
// Mobile sends: { x_user_id, email, name, avatar } from X SDK
void AuthController::xLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json         = req->getJsonObject();
    std::string xId   = json ? (*json)["x_user_id"].asString() : "";
    if (xId.empty())   xId = json ? (*json)["user_id"].asString() : "";
    std::string email  = json ? (*json)["email"].asString()  : "";
    std::string name   = json ? (*json)["name"].asString()   : "";
    std::string avatar = json ? (*json)["avatar"].asString() : "";
    auto res = g_authService->loginX(xId, email, name, avatar);
    Json::Value out;
    if (res.ok) {
        out["token"]         = res.accessToken;
        out["refresh_token"] = res.refreshToken;
        out["user"]          = res.userJson;
        cb(HttpResponse::newHttpJsonResponse(out));
    } else {
        out["error"] = res.error;
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k401Unauthorized);
        cb(r);
    }
}

// ── POST /api/v1/auth/logout ──
void AuthController::logout(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();
    std::string refresh = json ? (*json)["refresh_token"].asString() : "";
    if (!refresh.empty()) g_authService->revokeRefreshToken(refresh);
    Json::Value out; out["message"] = "logged out";
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── POST /api/v1/auth/refresh ──
void AuthController::refresh(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();
    std::string refreshTok = json ? (*json)["refresh_token"].asString() : "";
    std::string newAccess  = g_authService->refreshAccess(refreshTok);
    Json::Value out;
    if (!newAccess.empty()) {
        out["token"] = newAccess;
        cb(HttpResponse::newHttpJsonResponse(out));
    } else {
        out["error"] = "invalid or expired refresh token";
        auto r = HttpResponse::newHttpJsonResponse(out);
        r->setStatusCode(k401Unauthorized);
        cb(r);
    }
}

// ── GET /api/v1/auth/check-email?email=... ──
void AuthController::checkEmail(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string email = req->getParameter("email");
    bool exists = false;
    try {
        auto db  = g_db;
        auto res = db->execSqlSync("SELECT 1 FROM merchants WHERE email=$1", email);
        exists   = !res.empty();
    } catch (...) {}
    Json::Value out; out["exists"] = exists;
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── POST /api/v1/auth/verify-email ──
void AuthController::verifyEmail(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    Json::Value out; out["message"] = "verified";
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── POST /api/v1/auth/request-password-reset ──
void AuthController::requestPasswordReset(const HttpRequestPtr&, std::function<void(const HttpResponsePtr&)>&& cb) {
    Json::Value out; out["message"] = "reset email sent if exists";
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── POST /api/v1/auth/push/register ──
void AuthController::pushRegister(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json      = req->getJsonObject();
    std::string token = json ? (*json)["token"].asString() : "";
    if (token.empty()) token = json ? (*json)["fcm_token"].asString() : "";
    std::string userId = extractUserId(req);
    if (!userId.empty() && !token.empty()) {
        try {
            auto db = g_db;
            db->execSqlSync(
                "INSERT INTO push_tokens (id,token,platform) VALUES ($1,$2,'android') "
                "ON CONFLICT (id) DO UPDATE SET token=$2, updated_at=NOW()",
                userId, token);
        } catch (...) {}
    }
    Json::Value out; out["message"] = "registered";
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── POST /api/v1/agora/token ──
void AuthController::agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json       = req->getJsonObject();
    std::string channel = json ? (*json)["channel"].asString() : "";
    int uid         = json ? (*json)["uid"].asInt() : 0;
    if (channel.empty()) channel = req->getParameter("channel");
    std::string token = g_agora->generateToken(channel, uid);
    Json::Value out;
    out["token"]   = token;
    out["app_id"]  = g_agora->getAppId();
    out["channel"] = channel;
    cb(HttpResponse::newHttpJsonResponse(out));
}

// ── GET /api/v1/auth/me ── returns current user info from JWT
void AuthController::getMe(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string userId = extractUserId(req);
    if (userId.empty()) {
        Json::Value err; err["error"] = "Unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    try {
        auto db = g_db;
        // Use COALESCE for bio to handle old DB without column (migration will add)
        auto res = db->execSqlSync(
            "SELECT id,name,email,phone,avatar_uri,cover_uri, COALESCE(bio,'') as bio FROM merchants WHERE id=$1",
            userId);
        if (res.empty()) {
            Json::Value err; err["error"] = "User not found";
            auto r = HttpResponse::newHttpJsonResponse(err);
            r->setStatusCode(k404NotFound);
            cb(r); return;
        }
        Json::Value u;
        u["id"]         = res[0]["id"].as<std::string>();
        u["name"]       = res[0]["name"].as<std::string>();
        u["email"]      = res[0]["email"].as<std::string>();
        u["phone"]      = res[0]["phone"].as<std::string>();
        u["avatar_uri"] = res[0]["avatar_uri"].as<std::string>();
        u["cover_uri"]  = res[0]["cover_uri"].as<std::string>();
        try { u["bio"] = res[0]["bio"].as<std::string>(); } catch (...) { u["bio"] = ""; }
        cb(HttpResponse::newHttpJsonResponse(u));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k500InternalServerError);
        cb(r);
    }
}

// ── PUT /api/v1/auth/me ── update current user profile
void AuthController::updateMe(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string userId = extractUserId(req);
    if (userId.empty()) {
        Json::Value err; err["error"] = "Unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    auto j = req->getJsonObject();
    if (!j) { Json::Value e; e["error"]="invalid json"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string name = (*j).get("name","").asString();
    std::string phone = (*j).get("phone","").asString();
    std::string avatar = (*j).get("avatar_uri","").asString();
    std::string cover = (*j).get("cover_uri","").asString();
    std::string bio = (*j).get("bio","").asString();
    try {
        auto db = g_db;
        // Only update fields that are provided (non-empty)
        if (!name.empty()) db->execSqlSync("UPDATE merchants SET name=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", name, userId);
        if (!phone.empty()) db->execSqlSync("UPDATE merchants SET phone=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", phone, userId);
        if (!avatar.empty()) db->execSqlSync("UPDATE merchants SET avatar_uri=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", avatar, userId);
        if (!cover.empty()) db->execSqlSync("UPDATE merchants SET cover_uri=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", cover, userId);
        if (!bio.empty()) {
            // handle bio column missing on old DB gracefully
            try { db->execSqlSync("UPDATE merchants SET bio=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", bio, userId); } catch (...) {}
        }
        // Return updated user
        auto res = db->execSqlSync("SELECT id,name,email,phone,avatar_uri,cover_uri, COALESCE(bio,'') as bio FROM merchants WHERE id=$1", userId);
        Json::Value u;
        u["id"] = res[0]["id"].as<std::string>();
        u["name"] = res[0]["name"].as<std::string>();
        u["email"] = res[0]["email"].as<std::string>();
        u["phone"] = res[0]["phone"].as<std::string>();
        u["avatar_uri"] = res[0]["avatar_uri"].as<std::string>();
        u["cover_uri"] = res[0]["cover_uri"].as<std::string>();
        try { u["bio"] = res[0]["bio"].as<std::string>(); } catch (...) { u["bio"] = ""; }
        cb(HttpResponse::newHttpJsonResponse(u));
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = e.what();
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k500InternalServerError);
        cb(r);
    }
}

