#include "MediaController.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <filesystem>
#include <random>

void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Drogon handles multipart via getUploadFiles
    auto files = req->getUploadFiles();
    if (files.empty()) {
        // Also try raw body as fallback (for Retrofit)
        Json::Value err; err["error"]="no file";
        auto r=HttpResponse::newHttpJsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Ensure uploads dir
    std::filesystem::create_directories("./uploads");
    std::string cdnUrl;
    for (auto &f : files) {
        std::string ext = ".bin";
        auto orig = f.getFileName();
        auto pos = orig.rfind('.');
        if (pos != std::string::npos) ext = orig.substr(pos);
        std::string newName = std::to_string(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch()).count())
                         + "_" + std::to_string(rand()%10000) + ext;
        std::string savePath = "./uploads/" + newName;
        f.saveAs(savePath);
        // In production, upload to S3/CDN and return CDN URL. For VPS, return /uploads/...
        std::string base = std::getenv("BASE_URL") ? std::getenv("BASE_URL") : "https://api.ghassanstore.ma";
        cdnUrl = std::string(base) + "/uploads/" + newName;
        // Only first file for now
        break;
    }
    Json::Value out; out["cdn_url"]=cdnUrl; out["url"]=cdnUrl;
    cb(HttpResponse::newHttpJsonResponse(out));
}
