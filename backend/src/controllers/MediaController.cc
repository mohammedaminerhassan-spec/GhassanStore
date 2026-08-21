#include "MediaController.h"
#include "../utils/JwtUtil.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <filesystem>
#include <chrono>
#include <cstdlib>
#include <fstream>
#include <algorithm>
#include <cctype>
#include <drogon/utils/Utilities.h>

extern std::shared_ptr<apputils::JwtUtil> g_jwt;

static std::string extractUserIdMedia(const drogon::HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    std::string token = req->getParameter("token");
    if (!token.empty()) return g_jwt->verifyAccessToken(token);
    return "";
}

void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // ── Optional auth: require token but allow anonymous for testing if needed ──
    // Uncomment to enforce auth:
    // std::string userId = extractUserIdMedia(req);
    // if (userId.empty()) {
    //     Json::Value err; err["error"]="Unauthorized — Bearer token required";
    //     auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    // }

    // Size limit 10 MB
    const size_t MAX_SIZE = 10 * 1024 * 1024;
    std::string body(req->body());
    if (body.empty()) {
        // Try drogon multipart API if available (fallback)
        // For now, require raw body
        Json::Value err; err["error"] = "no file uploaded — send raw bytes or multipart";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    if (body.size() > MAX_SIZE) {
        Json::Value err; err["error"] = "file too large — max 10MB";
        auto r = HttpResponse::newHttpJsonResponse(err);
        r->setStatusCode(k413RequestEntityTooLarge);
        cb(r);
        return;
    }

    // Ensure uploads directory via filesystem (secure path)
    std::filesystem::create_directories("./uploads");

    long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();

    // Guess extension from Content-Type strictly
    std::string ext = ".bin";
    std::string ct = req->getHeader("Content-Type");
    // Lowercase check
    std::string lowerCt = ct;
    std::transform(lowerCt.begin(), lowerCt.end(), lowerCt.begin(), ::tolower);
    if (lowerCt.find("jpeg") != std::string::npos || lowerCt.find("jpg") != std::string::npos) ext = ".jpg";
    else if (lowerCt.find("png")  != std::string::npos) ext = ".png";
    else if (lowerCt.find("mp4")  != std::string::npos) ext = ".mp4";
    else if (lowerCt.find("webm") != std::string::npos) ext = ".webm";
    else if (lowerCt.find("webp") != std::string::npos) ext = ".webp";
    else if (lowerCt.find("pdf")  != std::string::npos) ext = ".pdf";

    // Use UUID for filename — prevent collisions and path traversal
    std::string uuid = drogon::utils::getUuid();
    std::string newName  = std::to_string(nowMs) + "_" + uuid.substr(0,8) + ext;
    std::string savePath = "./uploads/" + newName;

    // Prevent directory traversal — ensure filename has no slashes
    if (newName.find('/') != std::string::npos || newName.find('\\') != std::string::npos) {
        Json::Value err; err["error"]="invalid filename";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }

    std::ofstream ofs(savePath, std::ios::binary);
    if (!ofs) {
        Json::Value err; err["error"]="failed to save file";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k500InternalServerError); cb(r); return;
    }
    ofs.write(body.data(), static_cast<std::streamsize>(body.size()));
    ofs.close();

    const char* baseEnv = std::getenv("BASE_URL");
    std::string base = baseEnv ? std::string(baseEnv) : "https://api.ghassanstore.ma";
    // Ensure base ends without slash
    if (!base.empty() && base.back() == '/') base.pop_back();
    std::string cdnUrl = base + "/uploads/" + newName;

    Json::Value out;
    out["cdn_url"] = cdnUrl;
    out["url"]     = cdnUrl;
    out["filename"] = newName;
    out["size"] = (int)body.size();
    cb(HttpResponse::newHttpJsonResponse(out));
}
