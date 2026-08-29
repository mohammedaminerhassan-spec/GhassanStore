#include "MediaController.h"
#include <drogon/drogon.h>
#include <drogon/MultiPart.h>
#include <json/json.h>
#include <filesystem>
#include <random>
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"

extern std::shared_ptr<::utils::JwtUtil> g_jwt;

void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P0 Fix: require JWT + file validation (whitelist, size, uuid name)
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    drogon::MultiPartParser parser;
    if (parser.parse(req) != 0) {
        Json::Value err; err["error"]="invalid multipart";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto files = parser.getFiles();
    if (files.empty()) {
        Json::Value err; err["error"]="no file";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // 20M nginx limit, but enforce 15M per file here (light RAM)
    const size_t MAX_FILE = 15 * 1024 * 1024;
    for (auto &f : files) if (f.fileLength() > MAX_FILE) { Json::Value e; e["error"]="file too large (15M max)"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    // Extra path-traversal guard + ext strict whitelist
    for (auto &f : files) {
        auto orig = f.getFileName();
        // Block path traversal attempts in original filename
        if (orig.find("..") != std::string::npos || orig.find('/') != std::string::npos || orig.find('\\') != std::string::npos) {
            Json::Value e; e["error"]="invalid filename"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }
    std::filesystem::create_directories("./uploads");
    std::string cdnUrl;
    for (auto &f : files) {
        std::string ext = ".bin";
        auto orig = f.getFileName();
        auto pos = orig.rfind('.');
        if (pos != std::string::npos) ext = orig.substr(pos);
        // whitelist + normalize to lower
        for (auto &c: ext) c = std::tolower(c);
        if (ext!=".jpg" && ext!=".jpeg" && ext!=".png" && ext!=".webp" && ext!=".mp4" && ext!=".mp3" && ext!=".aac" && ext!=".m4a" && ext!=".pdf") ext=".bin";
        if (ext==".bin") { Json::Value e; e["error"]="unsupported file type"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string newName = drogon::utils::getUuid() + ext;
        // savePath is generated via uuid only — no user input, prevents traversal
        std::string savePath = "./uploads/" + newName;
        f.saveAs(savePath);
        cdnUrl = "/uploads/" + newName;
        // Only first file for now
        break;
    }
    Json::Value out; out["cdn_url"]=cdnUrl; out["url"]=cdnUrl;
    cb(HttpResponse::newHttpJsonResponse(out));
}