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
#include <mutex>
#include <unordered_map>
#include <drogon/utils/Utilities.h>

extern std::shared_ptr<apputils::JwtUtil> g_jwt;

static std::mutex g_uploadMtx;
static std::unordered_map<std::string, std::pair<long,int>> g_uploadCounts; // userId -> (windowStartMs, count)

static std::string extractUserIdMedia(const drogon::HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) == 0) return g_jwt->verifyAccessToken(auth.substr(7));
    std::string token = req->getParameter("token");
    if (!token.empty()) return g_jwt->verifyAccessToken(token);
    return "";
}

void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // ── Auth required: prevent anonymous disk-filling ──
    std::string userId = extractUserIdMedia(req);
    if (userId.empty()) {
        Json::Value err; err["error"]="Unauthorized — Bearer token required";
        auto r = HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    // P2 fix: simple per-user rate limit — 20 uploads / 60s
    {
        long now = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count();
        std::lock_guard<std::mutex> lk(g_uploadMtx);
        auto it = g_uploadCounts.find(userId);
        if (it==g_uploadCounts.end() || now - it->second.first > 60000) {
            g_uploadCounts[userId]={now,1};
        } else {
            if (it->second.second >= 20) {
                Json::Value err; err["error"]="rate limit — 20 uploads per minute";
                auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k429TooManyRequests); cb(r); return;
            }
            it->second.second++;
        }
    }

    // Size limit 150 MB (reels videos compressed to 720p by FFmpeg on device)
    const size_t MAX_SIZE = 150 * 1024 * 1024;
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
        Json::Value err; err["error"] = "file too large — max 150MB";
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
    // Strip multipart boundary — we only want the base type (e.g. "video/mp4; boundary=..." → "video/mp4")
    size_t semi = ct.find(';');
    if (semi != std::string::npos) ct = ct.substr(0, semi);
    // Lowercase check
    std::string lowerCt = ct;
    std::transform(lowerCt.begin(), lowerCt.end(), lowerCt.begin(), ::tolower);
    if (lowerCt.find("jpeg") != std::string::npos || lowerCt.find("jpg") != std::string::npos) ext = ".jpg";
    else if (lowerCt.find("png")  != std::string::npos) ext = ".png";
    else if (lowerCt.find("mp4")  != std::string::npos) ext = ".mp4";
    else if (lowerCt.find("webm") != std::string::npos) ext = ".webm";
    else if (lowerCt.find("webp") != std::string::npos) ext = ".webp";
    // Optional filename query param overrides extension detection (?filename=reel.mp4)
    std::string fnParam = req->getParameter("filename");
    if (!fnParam.empty()) {
        size_t dot = fnParam.rfind('.');
        if (dot != std::string::npos && fnParam.size() - dot <= 7) {
            std::string e2 = fnParam.substr(dot);
            bool safeExt = true;
            for (char c : e2) { if (!(isalnum(static_cast<unsigned char>(c)) || c=='.')) { safeExt=false; break; } }
            if (safeExt) ext = e2;
        }
    }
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

    // Build public URL — P1 fix: sanitize Host to prevent poisoning (use whitelist, else default)
    std::string host = req->getHeader("Host");
    auto isAllowedHost = [](const std::string& h)->bool{
        if (h=="api.ghassanstore.ma" || h=="ghassanstore.ma" || h=="www.ghassanstore.ma") return true;
        if (h.find("localhost")!=std::string::npos || h.find("127.0.0.1")!=std::string::npos) return true;
        if (h.rfind("192.168.",0)==0 || h.rfind("10.",0)==0) return true;
        auto endsWith=[&h](const std::string& s){ return h.size()>=s.size() && h.compare(h.size()-s.size(),s.size(),s)==0; };
        if (endsWith(".trycloudflare.com") || endsWith(".ghassanstore.ma")) return true;
        return false;
    };
    if (host.empty() || !isAllowedHost(host)) host = "api.ghassanstore.ma";
    std::string proto = req->getHeader("X-Forwarded-Proto");
    if (proto.empty()) {
        proto = (host.find("localhost") != std::string::npos ||
                 host.find("127.0.0.1") != std::string::npos ||
                 host.find("192.168.") == 0 || host.find("10.0.") == 0) ? "http" : "https";
    }
    std::string cdnUrl = proto + "://" + host + "/uploads/" + newName;

    Json::Value out;
    out["cdn_url"] = cdnUrl;
    out["url"]     = cdnUrl;
    out["filename"] = newName;
    out["size"] = (int)body.size();
    cb(HttpResponse::newHttpJsonResponse(out));
}
