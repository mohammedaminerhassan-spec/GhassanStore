#include "MediaController.h"
#include <drogon/drogon.h>
#include <drogon/MultiPart.h>
#include <json/json.h>
#include <filesystem>
#include <exception>
#include <fstream>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdlib>
#include <mutex>
#include <unordered_map>
#include <drogon/utils/Utilities.h>
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/MediaCleanup.h"
#include "../utils/Cache.h"
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
struct Bucket {
    long long windowStart = 0;
    int count = 0;
};
std::mutex g_rlMutex;
std::unordered_map<std::string, Bucket> g_rlBuckets;
bool allowUploadBurst(const std::string& uid, int maxPerWindow, long long windowSec) {
    const long long now = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    std::lock_guard<std::mutex> lk(g_rlMutex);
    constexpr std::size_t kMaxLocalBuckets = 25000;
    if (g_rlBuckets.size() >= 20000) {
        for (auto it = g_rlBuckets.begin(); it != g_rlBuckets.end();) {
            if (now - it->second.windowStart > windowSec * 4) it = g_rlBuckets.erase(it);
            else ++it;
        }
    }
    if (g_rlBuckets.find(uid) == g_rlBuckets.end() && g_rlBuckets.size() >= kMaxLocalBuckets) {
        return false;
    }
    auto& b = g_rlBuckets[uid];
    if (now - b.windowStart >= windowSec) { b.windowStart = now; b.count = 0; }
    if (b.count >= maxPerWindow) return false;
    ++b.count;
    return true;
}
bool redisUploadBurst(const std::string& uid, int maxPerWindow, long long windowSec) {
    long long n = 0;
    const std::string key = "rl:upload:" + uid;
    if (::utils::RedisCache::instance().incrWithTtl(key, static_cast<int>(windowSec), n)) {
        return n <= maxPerWindow;
    }
    return allowUploadBurst(uid, maxPerWindow, windowSec);
}
constexpr int kMaxBurst = 30;
constexpr long long kBurstWindowSec = 60;
long long envQuotaMb() {
    long long quotaMb = 512;
    if (const char* qe = std::getenv("UPLOAD_DAILY_QUOTA_MB")) {
        try { quotaMb = std::stoll(qe); } catch (...) {}
    }
    return std::clamp(quotaMb, 16LL, 10240LL);
}
std::string safeExtFrom(const std::string& originalName) {
    std::string ext = ".bin";
    const auto pos = originalName.rfind('.');
    if (pos != std::string::npos) ext = originalName.substr(pos);
    for (auto& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    static const char* kAllowed[] = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".mp4", ".m4v", ".mov",
                                     ".webm", ".mkv", ".mp3", ".aac",
                                     ".m4a", ".ogg", ".oga", ".opus", ".3gp", ".3g2", ".wav", ".pdf"};
    for (const char* a : kAllowed) if (ext == a) return ext;
    return "";
}
}
void MediaController::periodicCleanup() {
    int retainDays = 7;
    if (const char* e = std::getenv("MEDIA_PURGE_RETAIN_DAYS")) { try { retainDays = std::stoi(e); } catch (...) {} }
    int orphanDays = 1;
    if (const char* e = std::getenv("MEDIA_ORPHAN_GRACE_DAYS")) { try { orphanDays = std::stoi(e); } catch (...) {} }
    try {
        ::utils::MediaCleanup::sweepExpired(retainDays, orphanDays, 300);
    } catch (...) {}
}
void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::mediaPool(),
        [req](auto&& workerCb) {
            uploadBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}
void MediaController::uploadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) {
        if (!g_jwt) { Json::Value e; e["error"]="service_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        uid = g_jwt->verifyAccessToken(auth.substr(7));
    }
    if (uid.empty()) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!redisUploadBurst(uid, kMaxBurst, kBurstWindowSec)) {
        Json::Value e; e["error"]="too_many_uploads";
        auto r = ::utils::jsonResponse(e);
        r->setStatusCode(k429TooManyRequests);
        r->addHeader("Retry-After", std::to_string(kBurstWindowSec));
        cb(r); return;
    }
    {
        const std::string cl = req->getHeader("Content-Length");
        if (!cl.empty()) {
            try {
                const auto v = static_cast<std::size_t>(std::stoull(cl));
                constexpr std::size_t kMaxWire = 17u * 1024u * 1024u;
                if (v > kMaxWire) {
                    Json::Value e; e["error"]="file too large (16M max)";
                    auto r=::utils::jsonResponse(e); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return;
                }
            } catch (...) {}
        }
    }
    drogon::MultiPartParser parser;
    if (parser.parse(req) != 0) {
        Json::Value err; err["error"]="invalid multipart";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto files = parser.getFiles();
    if (files.empty()) {
        Json::Value err; err["error"]="no file";
        auto r=::utils::jsonResponse(err); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (files.size() != 1) { Json::Value e; e["error"]="exactly one file is required"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    const size_t MAX_FILE = 16 * 1024 * 1024;
    for (auto &f : files) if (f.fileLength() > MAX_FILE) { Json::Value e; e["error"]="file too large (16M max)"; auto r=::utils::jsonResponse(e); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    for (auto &f : files) {
        auto orig = f.getFileName();
        if (orig.find("..") != std::string::npos || orig.find('/') != std::string::npos || orig.find('\\') != std::string::npos ||
            orig.find('\r') != std::string::npos || orig.find('\n') != std::string::npos || orig.find(':') != std::string::npos || orig.size() > 128) {
            Json::Value e; e["error"]="invalid filename"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }
    const std::string typeParam = req->getParameter("type");
    if (typeParam != "product" && typeParam != "private") {
        Json::Value e; e["error"]="invalid media type"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const bool isPrivate = (typeParam == "private");
    const ::utils::AssetKind assetKind = isPrivate ? ::utils::AssetKind::Private : ::utils::AssetKind::Product;
    const std::string base = ::utils::MediaCleanup::uploadBase();
    std::string subDir = base + (isPrivate ? "/private" : "/products");
    try {
        std::filesystem::create_directories(subDir);
    } catch (...) {}
    std::string cdnUrl;
    long long byteSize = 0;
    std::string mimeType;
    for (auto &f : files) {
        const std::string ext = safeExtFrom(f.getFileName());
        if (ext.empty()) { Json::Value e; e["error"]="unsupported file type"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        const long long fileLen = static_cast<long long>(f.fileLength());
        try {
            const auto sp = std::filesystem::space(subDir);
            constexpr std::uintmax_t kDiskReserveBytes = 128u * 1024u * 1024u;
            const auto incomingBytes = static_cast<std::uintmax_t>(std::max<long long>(fileLen, 0));
            if (sp.available < kDiskReserveBytes || sp.available - kDiskReserveBytes < incomingBytes) {
                LOG_WARN << "Upload rejected: insufficient disk headroom (available=" << sp.available
                         << ", incoming=" << incomingBytes << ")";
                Json::Value e; e["error"]="storage_unavailable";
                auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
        } catch (const std::exception& ex) {
            LOG_ERROR << "Upload rejected: unable to inspect storage capacity: " << ex.what();
            Json::Value e; e["error"] = "storage_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        } catch (...) {
            LOG_ERROR << "Upload rejected: unable to inspect storage capacity";
            Json::Value e; e["error"] = "storage_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }

        const long long quotaMb = envQuotaMb();
        auto quotaDb = g_db ? g_db : drogon::app().getDbClient();
        bool quotaReserved = false;
        long long reservedBytes = 0;
        auto releaseQuota = [&]() {
            if (!quotaReserved || !quotaDb || reservedBytes <= 0) return;
            try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(reservedBytes)); } catch (...) {}
            quotaReserved = false;
            reservedBytes = 0;
        };
        if (!quotaDb) {
            LOG_ERROR << "Upload rejected: database unavailable, quota cannot be enforced";
            Json::Value e; e["error"]="storage_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        try {
            auto qr = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint) AS total", uid, std::to_string(fileLen));
            if (qr.empty() || qr[0]["total"].isNull()) {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) {}
                LOG_ERROR << "Upload rejected: quota reservation returned no result";
                Json::Value e; e["error"] = "storage_unavailable";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
            const long long total = qr[0]["total"].as<long long>();
            if (total > quotaMb * 1024 * 1024) {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) {}
                Json::Value e; e["error"]="quota_exceeded"; auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
            }
            quotaReserved = true;
            reservedBytes = fileLen;
        } catch (...) {
            LOG_ERROR << "Upload rejected: upload quota store unavailable (apply 07_media_quota.sql)";
            Json::Value e; e["error"]="storage_unavailable"; auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        const std::string newName = drogon::utils::getUuid() + ext;
        const std::string savePath = subDir + "/" + newName;
        try {
            f.saveAs(savePath);
        } catch (...) {
            releaseQuota();
            Json::Value e; e["error"]="upload failed"; auto r=::utils::jsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        bool sizeOk = false;
        try {
            const auto sz = std::filesystem::file_size(savePath);
            byteSize = static_cast<long long>(sz);
            sizeOk = byteSize > 0;
        } catch (...) { sizeOk = false; }
        if (!sizeOk) {
            std::filesystem::remove(savePath); releaseQuota();
            Json::Value e; e["error"]="upload failed"; auto r=::utils::jsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        if (byteSize != fileLen && quotaReserved) {
            const long long delta = byteSize - fileLen;
            if (delta > 0) {
                bool overQuota = false;
                try {
                    auto ar = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint) AS total", uid, std::to_string(delta));
                    const long long total = ar.empty() ? 0 : ar[0]["total"].as<long long>();
                    overQuota = total > quotaMb * 1024 * 1024;
                    if (overQuota) { try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(delta)); } catch (...) {} }
                    else { reservedBytes = byteSize; }
                } catch (...) { overQuota = true; }
                if (overQuota) {
                    std::filesystem::remove(savePath); releaseQuota();
                    Json::Value e; e["error"]="quota_exceeded"; auto r=::utils::jsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
                }
            } else {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(-delta)); } catch (...) {}
                reservedBytes = byteSize;
            }
        }
        if (!::utils::MediaCleanup::validateFileSignature(savePath, ext, byteSize)) {
            std::filesystem::remove(savePath); releaseQuota();
            Json::Value e; e["error"]="invalid file content"; auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        mimeType = ::utils::MediaCleanup::mimeForExtension(ext);
        cdnUrl = isPrivate ? ::utils::MediaCleanup::privateUrlFor(newName) : ::utils::MediaCleanup::publicUrlFor(newName);
        if (!::utils::MediaCleanup::registerUpload(quotaDb, ::utils::StorageKind::Local, assetKind, uid, newName, "", byteSize, mimeType)) {
            std::filesystem::remove(savePath); releaseQuota();
            Json::Value e; e["error"]="upload failed"; auto r=::utils::jsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        break;
    }
    Json::Value out;
    out["cdn_url"]=cdnUrl; out["url"]=cdnUrl;
    out["file_name"] = ::utils::MediaCleanup::localRelativePath(cdnUrl);
    out["byte_size"] = Json::Int64(byteSize);
    out["file_size"] = Json::Int64(byteSize);
    out["mime_type"] = mimeType;
    out["is_private"] = isPrivate;
    cb(::utils::jsonResponse(out));
}
void MediaController::downloadPrivate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string filename) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    const std::string relative = ::utils::MediaCleanup::localRelativePath(::utils::MediaCleanup::privateUrlFor(filename));
    if (relative.empty()) {
        Json::Value e; e["error"] = "invalid filename";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest);
        cb(r); return;
    }
    const std::string mediaUrl = ::utils::MediaCleanup::privateUrlFor(filename);
    const std::string filePath = ::utils::MediaCleanup::uploadBase() + "/private/" + relative;
    ::utils::offloadResponse(::utils::WorkerPools::mediaPool(), [uid, mediaUrl, filePath, filename]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "service_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        if (!std::filesystem::exists(filePath)) {
            Json::Value e; e["error"] = "file_not_found";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k404NotFound); return r;
        }
        try {
            auto access = db->execSqlSync(
                "SELECT 1 FROM messages m JOIN conversations c ON c.id=m.conversation_id "
                "WHERE (m.media_url=$1 OR m.thumbnail_url=$1) AND (c.user1_id=$2 OR c.user2_id=$2) LIMIT 1", mediaUrl, uid);
            if (access.empty()) {
                Json::Value e; e["error"] = "forbidden";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k403Forbidden); return r;
            }
        } catch (...) {
            Json::Value e; e["error"] = "authorization_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        auto resp = HttpResponse::newHttpResponse();
        resp->setStatusCode(k200OK);
        ::utils::setContentType(resp, "application/octet-stream");
        resp->addHeader("X-Accel-Redirect", "/internal_private_media/" + filename);
        resp->addHeader("Cache-Control", "private, no-cache, no-store, must-revalidate");
        resp->addHeader("X-Content-Type-Options", "nosniff");
        return resp;
    }, std::move(cb));
}
