#include "AuthController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <cctype>
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/HttpClient.h"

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
// Mobile sends: { access_token } — frontend FacebookLoginRequestDto
// Legacy also supports { fb_user_id, email, name, avatar }
void AuthController::facebookLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json = req->getJsonObject();
    std::string accessToken = json ? (*json)["access_token"].asString() : "";
    if (accessToken.empty()) accessToken = json ? (*json)["accessToken"].asString() : "";
    std::string fbId  = json ? (*json)["fb_user_id"].asString() : "";
    if (fbId.empty())  fbId = json ? (*json)["user_id"].asString() : "";
    std::string email  = json ? (*json)["email"].asString()  : "";
    std::string name   = json ? (*json)["name"].asString()   : "";
    std::string avatar = json ? (*json)["avatar"].asString() : "";
    if (avatar.empty()) avatar = json ? (*json)["photo_url"].asString() : "";

    // ── Verify access_token with Facebook Graph API if provided ──
    if (!accessToken.empty()) {
        try {
            apputils::HttpClient http;
            std::string url = "https://graph.facebook.com/me?access_token=" + accessToken + "&fields=id,name,email,picture";
            auto resp = http.getSimple(url);
            if (resp.code == 200 && !resp.body.empty()) {
                Json::Value fbJson; std::string errs;
                std::istringstream iss(resp.body);
                if (Json::parseFromStream(Json::CharReaderBuilder(), iss, &fbJson, &errs)) {
                    std::string verifiedId = fbJson.get("id", "").asString();
                    if (!verifiedId.empty()) {
                        // Token is valid — use verified data
                        if (!fbId.empty() && fbId != verifiedId) {
                            LOG_WARN << "Facebook token id mismatch: claimed=" << fbId << " verified=" << verifiedId;
                            Json::Value err; err["error"]="Facebook token verification failed — id mismatch";
                            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
                        }
                        fbId = verifiedId;
                        if (email.empty()) email = fbJson.get("email", "").asString();
                        if (name.empty()) name = fbJson.get("name", "").asString();
                        try {
                            std::string pic = fbJson["picture"]["data"]["url"].asString();
                            if (!pic.empty() && avatar.empty()) avatar = pic;
                        } catch (...) {}
                        LOG_INFO << "Facebook token verified for id=" << fbId;
                    } else {
                        LOG_WARN << "Facebook token verification failed — no id in response: " << resp.body.substr(0,200);
                        Json::Value err; err["error"]="Invalid Facebook access token";
                        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
                    }
                } else {
                    LOG_WARN << "Facebook token verification parse failed";
                    Json::Value err; err["error"]="Facebook token verification failed";
                    auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
                }
            } else {
                LOG_WARN << "Facebook token verification HTTP " << resp.code << " body=" << resp.body.substr(0,200);
                Json::Value err; err["error"]="Facebook token verification failed";
                auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
            }
        } catch (const std::exception& e) {
            LOG_WARN << "Facebook verification exception: " << e.what();
            Json::Value err; err["error"]="Facebook token verification failed";
            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
        }
    } else if (fbId.empty()) {
        Json::Value err; err["error"]="access_token required for Facebook login";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    } else {
        Json::Value err; err["error"]="access_token required — legacy fb_user_id without verification is not allowed";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }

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
// Mobile sends: { x_user_id, email, name, avatar } or { access_token }
void AuthController::xLogin(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    auto json         = req->getJsonObject();
    std::string accessToken = json ? (*json)["access_token"].asString() : "";
    if (accessToken.empty()) accessToken = json ? (*json)["accessToken"].asString() : "";
    std::string xId   = json ? (*json)["x_user_id"].asString() : "";
    if (xId.empty())   xId = json ? (*json)["user_id"].asString() : "";
    std::string email  = json ? (*json)["email"].asString()  : "";
    std::string name   = json ? (*json)["name"].asString()   : "";
    std::string avatar = json ? (*json)["avatar"].asString() : "";
    // Optional verification via Twitter API v2 if access_token provided
    if (!accessToken.empty()) {
        try {
            apputils::HttpClient http;
            // Twitter API v2 — verify token: GET https://api.twitter.com/2/users/me
            auto resp = http.get("https://api.twitter.com/2/users/me", accessToken);
            if (resp.code == 200 && !resp.body.empty()) {
                Json::Value twJson; std::string errs; std::istringstream iss(resp.body);
                if (Json::parseFromStream(Json::CharReaderBuilder(), iss, &twJson, &errs)) {
                    std::string verifiedId = twJson["data"]["id"].asString();
                    if (!verifiedId.empty()) {
                        if (!xId.empty() && xId != verifiedId) {
                            LOG_WARN << "X token id mismatch: claimed=" << xId << " verified=" << verifiedId;
                            Json::Value err; err["error"]="X token verification failed — id mismatch";
                            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
                        }
                        xId = verifiedId;
                        LOG_INFO << "X token verified for id=" << xId;
                    }
                }
            } else {
                LOG_WARN << "X token verification HTTP " << resp.code;
                Json::Value err; err["error"]="X token verification failed";
                auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
            }
        } catch (...) {
            Json::Value err; err["error"]="X token verification failed";
            auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
        }
    } else {
        Json::Value err; err["error"]="access_token required for X login";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (xId.empty() && accessToken.empty()) {
        Json::Value err; err["error"]="x_user_id or access_token required";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (xId.empty()) {
        Json::Value err; err["error"]="X token verification did not return user id";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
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

// ── POST /api/v1/agora/token ── now requires Bearer auth (P0 fix)
void AuthController::agoraToken(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string userId = extractUserId(req);
    if (userId.empty()) {
        Json::Value err; err["error"] = "Unauthorized — Bearer token required";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    auto json       = req->getJsonObject();
    std::string channel = json ? (*json)["channel"].asString() : "";
    int uid         = json ? (*json)["uid"].asInt() : 0;
    if (channel.empty()) channel = req->getParameter("channel");
    if (channel.empty()) {
        Json::Value err; err["error"] = "channel required";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k400BadRequest);
        cb(r); return;
    }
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
    // P2 fix: length/format validation
    if (name.size()>100 || phone.size()>30 || avatar.size()>2048 || cover.size()>2048 || bio.size()>500) {
        Json::Value e; e["error"]="field too long (name<=100 phone<=30 avatar/cover<=2048 bio<=500)";
        auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (!phone.empty()) {
        bool ok=true; for(char c: phone) if(!(isdigit((unsigned char)c) || c=='+' || c==' ' || c=='-' )){ ok=false; break; }
        if (!ok) { Json::Value e; e["error"]="invalid phone format"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    }
    try {
        auto db = g_db;
        // Only update fields that are provided (non-empty)
        if (!name.empty()) db->execSqlSync("UPDATE merchants SET name=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", name, userId);
        if (!phone.empty()) db->execSqlSync("UPDATE merchants SET phone=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", phone, userId);
        if (!avatar.empty()) db->execSqlSync("UPDATE merchants SET avatar_uri=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", avatar, userId);
        if (!cover.empty()) db->execSqlSync("UPDATE merchants SET cover_uri=$1, updated_at=EXTRACT(EPOCH FROM NOW())*1000 WHERE id=$2", cover, userId);
        if (!bio.empty()) {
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

// ── PUT/POST /api/v1/auth/password — change password (JWT required) ──
void AuthController::changePassword(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string userId = extractUserId(req);
    if (userId.empty()) {
        Json::Value err; err["error"] = "Unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    try {
        auto j = req->getJsonObject();
        std::string newPassword = j ? (*j).get("new_password", "").asString() : "";
        if (newPassword.size() < 6) {
            Json::Value err; err["error"] = "Password too short (min 6 chars)";
            auto r = HttpResponse::newHttpJsonResponse(err);
            r->setStatusCode(k400BadRequest);
            cb(r); return;
        }
        bool ok = g_authService->changePassword(userId, newPassword);
        Json::Value out;
        if (ok) {
            out["success"] = true; out["message"] = "Password updated";
            cb(HttpResponse::newHttpJsonResponse(out));
        } else {
            Json::Value err; err["error"] = "Failed to update password";
            auto r = HttpResponse::newHttpJsonResponse(err);
            r->setStatusCode(k500InternalServerError);
            cb(r);
        }
    } catch (const std::exception& e) {
        Json::Value err; err["error"] = "Invalid request";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k400BadRequest);
        cb(r);
    }
}
