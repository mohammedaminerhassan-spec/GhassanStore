#include "MediaController.h"
#include <drogon/drogon.h>
#include <drogon/MultiPart.h>
#include <filesystem>
#include <exception>
#include <fstream>
#include <algorithm>
#include <atomic>
#include <charconv>
#include <cctype>
#include <chrono>
#include <cstdlib>
#include <ctime>
#include <mutex>
#include <unordered_map>
#include <drogon/utils/Utilities.h>
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/JwtUtil.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/MediaCleanup.h"
#include "../utils/Cache.h"
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
#include "../utils/Presign.h"
#include "../utils/HttpClient.h"
#include "../utils/Governor.h"
using namespace drogon;
namespace {
struct Bucket {
    long long windowStart = 0;
    int count = 0;
};
std::mutex g_rlMutex;
std::unordered_map<std::string, Bucket> g_rlBuckets;
std::size_t g_rlSweepTicks = 0;
bool allowUploadBurst(const std::string& uid, int maxPerWindow, long long windowSec) {
    const long long now = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    std::lock_guard<std::mutex> lk(g_rlMutex);
    constexpr std::size_t kMaxLocalBuckets = 25000;
    // FIX #4: sweep expired entries on every 64th call regardless of map size.
    // The old guard (size >= 20000) meant servers with < 20k uploaders never evicted
    // expired rate-limit buckets, leaking RSS memory indefinitely.
    if ((++g_rlSweepTicks % 64U) == 0U) {
        for (auto it = g_rlBuckets.begin(); it != g_rlBuckets.end();) {
            if (now - it->second.windowStart > windowSec * 4) it = g_rlBuckets.erase(it);
            else ++it;
        }
    }
    if (g_rlBuckets.find(uid) == g_rlBuckets.end() && g_rlBuckets.size() >= kMaxLocalBuckets) {
        // At cap: sweep expired windows, then evict the stalest bucket
        // instead of failing closed for every new uploader until restart.
        for (auto it = g_rlBuckets.begin(); it != g_rlBuckets.end();) {
            if (now - it->second.windowStart > windowSec * 4) it = g_rlBuckets.erase(it);
            else ++it;
        }
        if (g_rlBuckets.size() >= kMaxLocalBuckets) {
            auto stalest = g_rlBuckets.begin();
            for (auto it = g_rlBuckets.begin(); it != g_rlBuckets.end(); ++it) {
                if (it->second.windowStart < stalest->second.windowStart) stalest = it;
            }
            g_rlBuckets.erase(stalest);
        }
    }
    auto& b = g_rlBuckets[uid];
    if (now - b.windowStart >= windowSec) { b.windowStart = now; b.count = 0; }
    if (b.count >= maxPerWindow) return false;
    ++b.count;
    return true;
}
bool redisUploadBurst(const std::string& uid, int maxPerWindow, long long windowSec,
                      const std::string& keyPrefix = "rl:upload:") {
    long long n = 0;
    const std::string key = keyPrefix + uid;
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
// The extension that goes with a content type. The client sends the content
// type of the bytes it is about to upload and the backend derives the
// extension from it, so a client cannot claim a video and store a script.
std::string extForContentType(const std::string& contentType) {
    std::string ct = contentType;
    const auto semi = ct.find(';');
    if (semi != std::string::npos) ct = ct.substr(0, semi);
    while (!ct.empty() && (ct.back() == ' ' || ct.back() == '\t')) ct.pop_back();
    for (auto& c : ct) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    static const char* kMap[][2] = {
        {"image/jpeg", ".jpg"}, {"image/jpg", ".jpg"}, {"image/png", ".png"},
        {"image/webp", ".webp"}, {"image/gif", ".gif"},
        {"video/mp4", ".mp4"}, {"video/quicktime", ".mov"}, {"video/webm", ".webm"},
        {"video/x-matroska", ".mkv"}, {"video/3gpp", ".3gp"},
        {"audio/mpeg", ".mp3"}, {"audio/aac", ".aac"}, {"audio/mp4", ".m4a"},
        {"audio/ogg", ".ogg"}, {"audio/opus", ".opus"}, {"audio/wav", ".wav"},
        {"application/pdf", ".pdf"},
    };
    for (const auto& row : kMap) if (ct == row[0]) return row[1];
    return "";
}
// The kind of asset, validated against the column check constraint.
bool assetKindOk(const std::string& kind) {
    return kind == "product" || kind == "reel" || kind == "private" ||
           kind == "comment" || kind == "avatar" || kind == "chat";
}
// The object key of a public media object. The date keeps the bucket
// browsable and the uuid makes the key unguessable.
std::string publicObjectKey(const std::string& ext) {
    const std::time_t now = std::time(nullptr);
    std::tm tmUtc{};
    gmtime_r(&now, &tmUtc);
    char buf[16];
    std::strftime(buf, sizeof(buf), "%Y/%m", &tmUtc);
    return std::string("media/public/") + buf + "/" + drogon::utils::getUuid() + ext;
}
// Non-throwing upload-file removal with failure logging (the throwing
// std::filesystem::remove overload could escape mid-cleanup paths).
void removeUploadFile(const std::string& path) {
    std::error_code ec;
    std::filesystem::remove(path, ec);
    if (ec) LOG_WARN << "media: failed to remove rejected upload file: " << ec.message();
}
// Migration 62 §14: cap-enforcing reserve_upload_bytes raises SQLSTATE
// 53400 ('quota_exceeded…') and reserves nothing. Drogon surfaces the
// Postgres message in the exception text (no sqlstate accessor in-repo),
// so match both the code and the message token.
bool isQuotaExceededError(const std::exception& e) {
    const std::string w = e.what();
    return w.find("53400") != std::string::npos || w.find("quota_exceeded") != std::string::npos;
}
}
void MediaController::periodicCleanup() {
    int retainDays = 7;
    if (const char* e = std::getenv("MEDIA_PURGE_RETAIN_DAYS")) { try { retainDays = std::stoi(e); } catch (...) {} }
    int orphanDays = 1;
    if (const char* e = std::getenv("MEDIA_ORPHAN_GRACE_DAYS")) { try { orphanDays = std::stoi(e); } catch (...) {} }
    try {
        ::utils::MediaCleanup::sweepExpired(retainDays, orphanDays, 300);
    } catch (const std::exception& e) {
        LOG_WARN << "media periodicCleanup sweep failed: " << e.what();
    } catch (...) {
        LOG_WARN << "media periodicCleanup sweep failed: unknown error";
    }
}
void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::mediaPool(),
        [req](auto&& workerCb) {
            uploadBlocking(req, std::move(workerCb));
        },
        std::move(cb),
        ::utils::Governor::Class::Heavy);
}
void MediaController::uploadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!g_jwt) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (!redisUploadBurst(uid, kMaxBurst, kBurstWindowSec)) {
        auto r = ::utils::jsonError("too_many_uploads");
        r->setStatusCode(k429TooManyRequests);
        r->addHeader("Retry-After", std::to_string(kBurstWindowSec));
        cb(r); return;
    }
    {
        const std::string cl = req->getHeader("Content-Length");
        if (!cl.empty()) {
            unsigned long long v = 0;
            const auto res = std::from_chars(cl.data(), cl.data() + cl.size(), v);
            constexpr unsigned long long kMaxWire = 17ULL * 1024ULL * 1024ULL;
            if (res.ec == std::errc() && res.ptr == cl.data() + cl.size() && v > kMaxWire) {
                auto r = ::utils::jsonError("file too large (16M max)"); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return;
            }
        }
    }
    drogon::MultiPartParser parser;
    if (parser.parse(req) != 0) {
        auto r = ::utils::jsonError("invalid multipart"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto files = parser.getFiles();
    if (files.empty()) {
        auto r = ::utils::jsonError("no file"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (files.size() != 1) { auto r = ::utils::jsonError("exactly one file is required"); r->setStatusCode(k400BadRequest); cb(r); return; }
    const size_t MAX_FILE = 16 * 1024 * 1024;
    for (auto &f : files) if (f.fileLength() > MAX_FILE) { auto r = ::utils::jsonError("file too large (16M max)"); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    for (auto &f : files) {
        auto orig = f.getFileName();
        if (orig.find("..") != std::string::npos || orig.find('/') != std::string::npos || orig.find('\\') != std::string::npos ||
            orig.find('\r') != std::string::npos || orig.find('\n') != std::string::npos || orig.find(':') != std::string::npos || orig.size() > 128) {
            auto r = ::utils::jsonError("invalid filename"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }
    const std::string typeParam = req->getParameter("type");
    if (!assetKindOk(typeParam)) {
        auto r = ::utils::jsonError("invalid media type"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Chat attachments use the private media route too. Treating "chat"
    // as public stored the bytes under /uploads/products and returned a
    // publicly reachable URL even though the asset registry said kind=chat.
    const bool isPrivate = (typeParam == "private" || typeParam == "chat");
    ::utils::AssetKind assetKind = ::utils::AssetKind::Product;
    if (typeParam == "reel") assetKind = ::utils::AssetKind::Reel;
    else if (typeParam == "avatar") assetKind = ::utils::AssetKind::Avatar;
    else if (typeParam == "comment") assetKind = ::utils::AssetKind::Comment;
    else if (typeParam == "chat") assetKind = ::utils::AssetKind::Chat;
    else if (typeParam == "private") assetKind = ::utils::AssetKind::Private;

    const std::string base = ::utils::MediaCleanup::uploadBase();
    std::string subDir = base + (isPrivate ? "/private" : "/products");
    try {
        std::filesystem::create_directories(subDir);
    } catch (const std::exception& e) {
        LOG_ERROR << "media upload: could not create upload dir " << subDir << ": " << e.what();
    } catch (...) {
        LOG_ERROR << "media upload: could not create upload dir " << subDir;
    }
    std::string cdnUrl;
    long long byteSize = 0;
    std::string mimeType;
    for (auto &f : files) {
        const std::string ext = safeExtFrom(f.getFileName());
        if (ext.empty()) { auto r = ::utils::jsonError("unsupported file type"); r->setStatusCode(k400BadRequest); cb(r); return; }
        const long long fileLen = static_cast<long long>(f.fileLength());
        try {
            const auto sp = std::filesystem::space(subDir);
            constexpr std::uintmax_t kDiskReserveBytes = 128u * 1024u * 1024u;
            const auto incomingBytes = static_cast<std::uintmax_t>(std::max<long long>(fileLen, 0));
            if (sp.available < kDiskReserveBytes || sp.available - kDiskReserveBytes < incomingBytes) {
                LOG_WARN << "Upload rejected: insufficient disk headroom (available=" << sp.available
                         << ", incoming=" << incomingBytes << ")";
                auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
        } catch (const std::exception& ex) {
            LOG_ERROR << "Upload rejected: unable to inspect storage capacity: " << ex.what();
            auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        } catch (...) {
            LOG_ERROR << "Upload rejected: unable to inspect storage capacity";
            auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }

        const long long quotaMb = envQuotaMb();
        auto quotaDb = ::utils::resolveDb();
        bool quotaReserved = false;
        long long reservedBytes = 0;
        auto releaseQuota = [&]() {
            if (!quotaReserved || !quotaDb || reservedBytes <= 0) return;
            try {
                quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(reservedBytes));
            } catch (const std::exception& e) {
                LOG_ERROR << "media: quota release failed uid=" << uid << " bytes=" << reservedBytes << ": " << e.what();
            } catch (...) {
                LOG_ERROR << "media: quota release failed uid=" << uid << " bytes=" << reservedBytes;
            }
            quotaReserved = false;
            reservedBytes = 0;
        };
        if (!quotaDb) {
            LOG_ERROR << "Upload rejected: database unavailable, quota cannot be enforced";
            auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        try {
            auto qr = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint,$3::bigint) AS total", uid, std::to_string(fileLen), std::to_string(quotaMb * 1024 * 1024));
            if (qr.empty() || qr[0]["total"].isNull()) {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) { LOG_WARN << "media: quota release failed uid=" << uid << " bytes=" << fileLen; }
                LOG_ERROR << "Upload rejected: quota reservation returned no result";
                auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
            const long long total = qr[0]["total"].as<long long>();
            if (total > quotaMb * 1024 * 1024) {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) { LOG_WARN << "media: quota release failed uid=" << uid << " bytes=" << fileLen; }
                auto r = ::utils::jsonError("quota_exceeded"); r->setStatusCode(k429TooManyRequests); cb(r); return;
            }
            quotaReserved = true;
            reservedBytes = fileLen;
        } catch (const std::exception& e) {
            if (isQuotaExceededError(e)) {
                auto r = ::utils::jsonError("quota_exceeded"); r->setStatusCode(k429TooManyRequests); cb(r); return;
            }
            LOG_ERROR << "Upload rejected: upload quota store unavailable: " << e.what();
            auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        } catch (...) {
            LOG_ERROR << "Upload rejected: upload quota store unavailable (apply 07_media_quota.sql)";
            auto r = ::utils::jsonError("storage_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        const std::string newName = drogon::utils::getUuid() + ext;
        const std::string savePath = subDir + "/" + newName;
        try {
            f.saveAs(savePath);
        } catch (...) {
            releaseQuota();
            auto r = ::utils::jsonError("upload failed"); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        bool sizeOk = false;
        try {
            const auto sz = std::filesystem::file_size(savePath);
            byteSize = static_cast<long long>(sz);
            sizeOk = byteSize > 0;
        } catch (...) { sizeOk = false; }
        if (!sizeOk) {
            releaseQuota(); removeUploadFile(savePath);
            auto r = ::utils::jsonError("upload failed"); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        if (byteSize != fileLen && quotaReserved) {
            const long long delta = byteSize - fileLen;
            if (delta > 0) {
                bool overQuota = false;
                try {
                    auto ar = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint,$3::bigint) AS total", uid, std::to_string(delta), std::to_string(quotaMb * 1024 * 1024));
                    const long long total = ar.empty() ? 0 : ar[0]["total"].as<long long>();
                    overQuota = total > quotaMb * 1024 * 1024;
                    if (overQuota) { try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(delta)); } catch (...) { LOG_WARN << "media: quota release failed uid=" << uid << " bytes=" << delta; } }
                    else { reservedBytes = byteSize; }
                } catch (const std::exception& e) {
                    // 53400 (cap) and any store failure fail closed: the
                    // overQuota branch below answers 429 quota_exceeded and
                    // releases the initial reservation.
                    if (!isQuotaExceededError(e)) LOG_WARN << "media: delta quota reserve failed uid=" << uid << ": " << e.what();
                    overQuota = true;
                } catch (...) { overQuota = true; }
                if (overQuota) {
                    releaseQuota(); removeUploadFile(savePath);
                    auto r = ::utils::jsonError("quota_exceeded"); r->setStatusCode(k429TooManyRequests); cb(r); return;
                }
            } else {
                try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(-delta)); } catch (...) { LOG_WARN << "media: quota release failed uid=" << uid << " bytes=" << -delta; }
                reservedBytes = byteSize;
            }
        }
        if (!::utils::MediaCleanup::validateFileSignature(savePath, ext, byteSize)) {
            releaseQuota(); removeUploadFile(savePath);
            auto r = ::utils::jsonError("invalid file content"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        mimeType = ::utils::MediaCleanup::mimeForExtension(ext);
        cdnUrl = isPrivate ? ::utils::MediaCleanup::privateUrlFor(newName) : ::utils::MediaCleanup::publicUrlFor(newName);
        if (!::utils::MediaCleanup::registerUpload(quotaDb, ::utils::StorageKind::Local, assetKind, uid, newName, "", byteSize, mimeType)) {
            releaseQuota(); removeUploadFile(savePath);
            auto r = ::utils::jsonError("upload failed"); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        break;
    }
    ::utils::JsonBuilder out;
    out.beginObj().strField("cdn_url", cdnUrl).strField("url", cdnUrl)
       .strField("file_name", ::utils::MediaCleanup::localRelativePath(cdnUrl))
       .intField("byte_size", static_cast<long long>(byteSize))
       .intField("file_size", static_cast<long long>(byteSize))
       .strField("mime_type", mimeType).boolField("is_private", isPrivate).endObj();
    cb(::utils::jsonResponse(std::move(out)));
}
void MediaController::presign(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::mediaPool(),
        [req](auto&& workerCb) { presignBlocking(req, std::move(workerCb)); },
        std::move(cb),
        ::utils::Governor::Class::Normal);
}
void MediaController::presignBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized");
        r->setStatusCode(k401Unauthorized);
        cb(r);
        return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    auto& presigner = ::utils::Presigner::instance();
    if (!presigner.enabled()) {
        // The direct path is optional. The device falls back to the upload
        // endpoint, which still works.
        auto r = ::utils::jsonError("direct_upload_not_available");
        r->setStatusCode(k501NotImplemented);
        cb(r);
        return;
    }
    if (!redisUploadBurst(uid, kMaxBurst, kBurstWindowSec)) {
        auto r = ::utils::jsonError("too_many_uploads");
        r->setStatusCode(k429TooManyRequests);
        r->addHeader("Retry-After", std::to_string(kBurstWindowSec));
        cb(r);
        return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) {
        auto r = ::utils::jsonError("invalid json");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    const std::string type = (*j).get("type", "product").asString();
    const auto isPublicKind = [](const std::string& value) {
        return value == "product" || value == "reel" ||
               value == "avatar" || value == "comment";
    };
    if (!isPublicKind(type)) {
        // Private/chat attachments must pass through the backend's private
        // path, where each download is authorized against conversation membership.
        auto r = ::utils::jsonError("unsupported_type");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    const std::string kind = (*j).get("kind", type).asString();
    if (!isPublicKind(kind)) {
        // A presigned URL always targets the public object base, so it must
        // never be issued for a private/chat media asset.
        auto r = ::utils::jsonError("unsupported_media_kind");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    const std::string contentType = (*j).get("content_type", "").asString();
    const std::string ext = extForContentType(contentType);
    if (ext.empty()) {
        auto r = ::utils::jsonError("unsupported_content_type");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    long long size = 0;
    try {
        size = (*j).get("size_bytes", 0).asInt64();
    } catch (...) {
        size = 0;
    }
    const auto& pconf = presigner.config();
    if (size <= 0) {
        auto r = ::utils::jsonError("invalid_size");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    if (size > pconf.maxBytes) {
        ::utils::JsonBuilder eb;
        eb.beginObj().strField("error", "file_too_large").intField("max_bytes", static_cast<long long>(pconf.maxBytes)).endObj();
        auto r = ::utils::jsonResponse(std::move(eb));
        r->setStatusCode(k413RequestEntityTooLarge);
        cb(r);
        return;
    }
    auto quotaDb = ::utils::resolveDb();
    if (!quotaDb) {
        auto r = ::utils::jsonError("storage_unavailable");
        r->setStatusCode(k503ServiceUnavailable);
        cb(r);
        return;
    }
    // The quota is reserved here, before the bytes are uploaded: the
    // reservation is what stops a client from signing a thousand uploads it
    // never intends to send.
    const long long quotaMb = envQuotaMb();
    try {
        auto qr = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint,$3::bigint) AS total", uid,
                                       std::to_string(size), std::to_string(quotaMb * 1024 * 1024));
        if (qr.empty() || qr[0]["total"].isNull()) {
            auto r = ::utils::jsonError("storage_unavailable");
            r->setStatusCode(k503ServiceUnavailable);
            cb(r);
            return;
        }
        const long long total = qr[0]["total"].as<long long>();
        if (total > quotaMb * 1024 * 1024) {
            try {
                quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(size));
            } catch (...) { LOG_WARN << "media presign: quota release failed uid=" << uid << " bytes=" << size; }
            auto r = ::utils::jsonError("quota_exceeded");
            r->setStatusCode(k429TooManyRequests);
            cb(r);
            return;
        }
    } catch (const std::exception& e) {
        if (isQuotaExceededError(e)) {
            auto r = ::utils::jsonError("quota_exceeded");
            r->setStatusCode(k429TooManyRequests);
            cb(r);
            return;
        }
        LOG_ERROR << "media presign: quota store unavailable: " << e.what();
        auto r = ::utils::jsonError("storage_unavailable");
        r->setStatusCode(k503ServiceUnavailable);
        cb(r);
        return;
    } catch (...) {
        auto r = ::utils::jsonError("storage_unavailable");
        r->setStatusCode(k503ServiceUnavailable);
        cb(r);
        return;
    }
    const std::string objectKey = publicObjectKey(ext);
    ::utils::PresignedUpload upload;
    std::string error;
    if (!presigner.presignPut(objectKey, contentType, size, upload, error)) {
        try {
            quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(size));
        } catch (...) { LOG_WARN << "media presign: quota release failed uid=" << uid << " bytes=" << size; }
        auto r = ::utils::jsonError(error.empty() ? "presign_failed" : error);
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    // The asset is registered before the bytes are sent, so a completed
    // upload is already tracked and the purge job can clean up an upload
    // that was signed and never finished.
    bool assetRegistered = false;
    try {
        quotaDb->execSqlSync(
            "INSERT INTO media_assets (storage_kind,bucket,object_key,public_url,owner_id,kind,ref_table,ref_id,byte_size,mime_type) "
            "VALUES ('object',$1,$2,$3,$4,$5,'','',$6::bigint,$7) "
            "ON CONFLICT (storage_kind,local_path,remote_public_id,ref_table,ref_id,object_key) DO UPDATE SET "
            "public_url=EXCLUDED.public_url, byte_size=EXCLUDED.byte_size, mime_type=EXCLUDED.mime_type",
            pconf.bucket, objectKey, upload.publicUrl, uid, kind, std::to_string(size),
            ::utils::MediaCleanup::mimeForExtension(ext));
        assetRegistered = true;
    } catch (const std::exception& e) {
        LOG_ERROR << "presign: could not register the asset: " << e.what();
    } catch (...) {
        LOG_ERROR << "presign: could not register the asset: unknown database error";
    }
    if (!assetRegistered) {
        try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(size)); } catch (...) { LOG_WARN << "media presign: quota release failed uid=" << uid << " bytes=" << size; }
        auto r = ::utils::jsonError("asset_registration_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
    }
    ::utils::JsonBuilder out;
    out.beginObj().strField("upload_url", upload.uploadUrl).strField("object_key", upload.objectKey)
       .strField("public_url", upload.publicUrl).strField("content_type", contentType)
       .strField("method", "PUT").intField("expires_in", upload.expiresIn)
       .intField("max_bytes", static_cast<long long>(upload.maxBytes))
       .key("headers").beginObj().strField("Content-Type", contentType).endObj().endObj();
    auto r = ::utils::jsonResponse(std::move(out));
    r->addHeader("Cache-Control", "no-store");
    cb(r);
}
void MediaController::completeUpload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Dedicated verify pool: completion makes 3-5 signed HTTP calls and must
    // not starve media uploads sharing mediaPool.
    ::utils::offloadCallback(::utils::WorkerPools::verifyPool(),
        [req](auto&& workerCb) { completeBlocking(req, std::move(workerCb)); },
        std::move(cb),
        ::utils::Governor::Class::Heavy);
}
void MediaController::completeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized");
        r->setStatusCode(k401Unauthorized);
        cb(r);
        return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (!redisUploadBurst(uid, 30, kBurstWindowSec, "rl:complete:")) {
        auto r = ::utils::jsonError("too_many_completions");
        r->setStatusCode(k429TooManyRequests);
        r->addHeader("Retry-After", std::to_string(kBurstWindowSec));
        cb(r);
        return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) {
        auto r = ::utils::jsonError("invalid json");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    const std::string objectKey = (*j).get("object_key", "").asString();
    if (objectKey.empty() || objectKey.size() > 512) {
        auto r = ::utils::jsonError("invalid_object_key");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    auto& presigner = ::utils::Presigner::instance();
    if (!presigner.enabled()) {
        auto r = ::utils::jsonError("direct_upload_not_available");
        r->setStatusCode(k501NotImplemented);
        cb(r);
        return;
    }
    // The key has to be one this backend signed, and it has to belong to
    // the caller.
    if (presigner.keyFromPublicUrl(presigner.publicUrl(objectKey)) != objectKey) {
        auto r = ::utils::jsonError("invalid_object_key");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    auto db = ::utils::resolveDb();
    if (!db) {
        auto r = ::utils::jsonError("storage_unavailable");
        r->setStatusCode(k503ServiceUnavailable);
        cb(r);
        return;
    }
    long long size = 0;
    try {
        size = (*j).get("size_bytes", 0).asInt64();
    } catch (...) {
        size = 0;
    }
    if (size <= 0 || size > presigner.config().maxBytes) {
        auto r = ::utils::jsonError("invalid_size");
        r->setStatusCode(k400BadRequest);
        cb(r);
        return;
    }
    const std::string publicUrl = presigner.publicUrl(objectKey);
    try {
        // The pre-sign row binds the object key and the exact size reserved
        // before the client received its signed URL.
        auto res = db->execSqlSync(
            "SELECT id, byte_size FROM media_assets WHERE storage_kind='object' AND object_key=$1 AND owner_id=$2 AND deleted_at IS NULL",
            objectKey, uid);
        if (res.empty()) {
            auto r = ::utils::jsonError("unknown_upload");
            r->setStatusCode(k404NotFound);
            cb(r);
            return;
        }
        long long reservedSize = -1;
        try { reservedSize = res[0]["byte_size"].as<long long>(); } catch (...) {}
        if (reservedSize != size) {
            auto r = ::utils::jsonError("size_mismatch");
            r->setStatusCode(k400BadRequest);
            cb(r);
            return;
        }

        // Retire/refund only a terminally failed upload that is still unattached.
        // This avoids both quota leakage and deleting media already linked to content.
        auto releaseUnattachedReservation = [&]() {
            try {
                const auto retired = db->execSqlSync(
                    "UPDATE media_assets SET deleted_at=NOW(), purged_at=NULL "
                    "WHERE storage_kind='object' AND object_key=$1 AND owner_id=$2 "
                    "AND ref_table='' AND ref_id='' AND deleted_at IS NULL RETURNING id",
                    objectKey, uid);
                if (!retired.empty()) {
                    db->execSqlSync(
                        "SELECT release_upload_bytes($1,$2::bigint)",
                        uid, std::to_string(reservedSize));
                    // Rejected bytes must leave the bucket now, not at the
                    // 7-day sweep: quota was already refunded above, so
                    // presign/upload cycles could otherwise fill storage.
                    try {
                        std::string deleteUrl;
                        std::string signError;
                        if (presigner.presignDelete(objectKey, deleteUrl, signError)) {
                            ::utils::HttpClient http;
                            const auto del = http.deleteObject(deleteUrl, 3);
                            if (del.code != 404 && (del.code < 200 || del.code >= 300)) {
                                LOG_WARN << "media complete: object delete failed key=" << objectKey << " HTTP=" << del.code;
                            }
                        } else {
                            LOG_WARN << "media complete: object delete unavailable key=" << objectKey << " err=" << signError;
                        }
                    } catch (...) {
                        LOG_WARN << "media complete: object delete cleanup threw for key=" << objectKey;
                    }
                }
            } catch (const std::exception& e) {
                LOG_WARN << "media complete: could not release failed upload reservation: " << e.what();
            } catch (...) {
                LOG_WARN << "media complete: could not release failed upload reservation: unknown error";
            }
        };

        // The completion callback is untrusted: HEAD the signed object URL
        // and compare the provider's actual Content-Length with the reserved
        // size. Missing or mismatched objects must not look like successful
        // uploads to the app.
        std::string headUrl;
        std::string signError;
        if (!presigner.presignHead(objectKey, headUrl, signError)) {
            LOG_WARN << "media complete: presignHead failed key=" << objectKey << " err=" << signError;
            auto r = ::utils::jsonError("storage_verification_unavailable");
            r->setStatusCode(k503ServiceUnavailable);
            cb(r);
            return;
        }
        ::utils::HttpClient http;
        const auto remote = http.head(headUrl, 8);
        if (remote.code < 200 || remote.code >= 300) {
            LOG_WARN << "media complete: signed HEAD key=" << objectKey << " HTTP=" << remote.code
                     << " err=" << remote.error << " cl=" << remote.contentLength
                     << " ct=" << remote.contentType;
            if (remote.code == 404) releaseUnattachedReservation();
            auto r = ::utils::jsonError(remote.code == 404 ? "upload_not_found" : "storage_verification_failed");
            r->setStatusCode(remote.code == 404 ? k409Conflict : k503ServiceUnavailable);
            cb(r);
            return;
        }
        // Missing Content-Length is inconclusive, so keep the reservation for retry.
        if (remote.contentLength < 0) {
            LOG_WARN << "media complete: signed HEAD without Content-Length key=" << objectKey
                     << " ct=" << remote.contentType;
            auto r = ::utils::jsonError("storage_verification_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        if (remote.contentLength != size) {
            releaseUnattachedReservation();
            auto r = ::utils::jsonError("size_mismatch");
            r->setStatusCode(k400BadRequest);
            cb(r);
            return;
        }

        // The presigned PUT is bound to the declared length + content type
        // (Presign.cc), and completion re-verifies the stored object's
        // Content-Type (from the HEAD above) against the mime type reserved
        // for its extension â€” an HTML polyglot under a trusted media URL is
        // rejected here even if it somehow reached the bucket.
        {
            const std::string ext0 = ::utils::MediaCleanup::extensionOf(objectKey);
            const std::string expectedCt = ::utils::MediaCleanup::mimeForExtension(ext0);
            std::string norm;
            const std::string actualMain = remote.contentType.substr(0, remote.contentType.find(';'));
            for (char c : actualMain) {
                if (c == ' ' || c == '\t') continue;
                norm.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(c))));
            }
            if (norm.empty()) {
                LOG_WARN << "media complete: signed HEAD without Content-Type key=" << objectKey
                         << " rawCt='" << remote.contentType << "'";
                auto r = ::utils::jsonError("storage_verification_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
            if (norm != expectedCt) {
                releaseUnattachedReservation();
                auto r = ::utils::jsonError("content_type_mismatch"); r->setStatusCode(k415UnsupportedMediaType); cb(r); return;
            }
        }

        // Content-Length and Content-Type are client-controlled at upload time.
        // Verify a small signed GET range so bogus extensions cannot bypass
        // local-upload signature checks; the full media body never enters RAM.
        std::string getUrl;
        if (!presigner.presignGet(objectKey, getUrl, signError)) {
            auto r = ::utils::jsonError("storage_signature_check_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        const long long headerEnd = std::min<long long>(127, size - 1);
        const auto headerRange = http.getRange(getUrl, 0, headerEnd, 8);
        if (headerRange.code != 206 ||
            headerRange.body.size() != static_cast<std::size_t>(headerEnd + 1)) {
            LOG_WARN << "media complete: signed GET header range key=" << objectKey
                     << " HTTP=" << headerRange.code << " err=" << headerRange.error
                     << " bytes=" << headerRange.body.size();
            auto r = ::utils::jsonError("storage_signature_check_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        const std::string ext = ::utils::MediaCleanup::extensionOf(objectKey);
        std::string tailBytes;
        if (ext == ".jpg" || ext == ".jpeg" || ext == ".pdf") {
            const long long tailStart = std::max<long long>(0, size - 128);
            const auto tailRange = http.getRange(getUrl, tailStart, size - 1, 8);
            if (tailRange.code != 206 ||
                tailRange.body.size() != static_cast<std::size_t>(size - tailStart)) {
                LOG_WARN << "media complete: signed GET tail range key=" << objectKey
                         << " HTTP=" << tailRange.code << " err=" << tailRange.error
                         << " bytes=" << tailRange.body.size();
                auto r = ::utils::jsonError("storage_signature_check_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
            tailBytes = tailRange.body;
        }
        if (!::utils::MediaCleanup::validateRemoteFileSignature(ext, size, headerRange.body, tailBytes)) {
            // Never mark attached media deleted from a delayed completion callback.
            releaseUnattachedReservation();
            auto r = ::utils::jsonError("invalid_file_signature"); r->setStatusCode(k415UnsupportedMediaType); cb(r); return;
        }
        // The URL is handed to every viewer (and to the moderation provider),
        // so it must answer an UNSIGNED request. A private bucket used to
        // produce a "successful" upload whose images 403 for everyone.
        {
            ::utils::HttpClient probe;
            auto anon = probe.head(publicUrl, 3);
            // Many CDNs/WAFs answer HEAD with 403/405 while serving GET
            // normally, so a HEAD-only probe rejected perfectly good uploads.
            if (anon.code == 403 || anon.code == 405) {
                anon = probe.getRange(publicUrl, 0, 0, 3);
            }
            if (anon.code == 0) {
                // Transport failure fails CLOSED: an unverifiable public URL
                // must not be acknowledged as a completed upload. The
                // reservation is kept (no release) so completion can be
                // retried once the CDN is reachable again.
                LOG_WARN << "media complete: public URL probe transport failure for key=" << objectKey
                         << " err=" << anon.error;
                auto r = ::utils::jsonError("storage_verification_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            } else if (anon.code < 200 || anon.code >= 300) {
                LOG_WARN << "media complete: public URL is not anonymously readable (HTTP "
                         << anon.code << ") key=" << objectKey
                         << " - check STORAGE_UPLOAD_PUBLIC_BASE / bucket policy";
                releaseUnattachedReservation();
                auto r = ::utils::jsonError("storage_public_url_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
        }
        bool assetUpdated = false;
        try {
            const auto updated = db->execSqlSync(
                "UPDATE media_assets SET byte_size=$1::bigint, deleted_at=NULL, purged_at=NULL "
                "WHERE storage_kind='object' AND object_key=$2 AND owner_id=$3 RETURNING id",
                std::to_string(size), objectKey, uid);
            assetUpdated = !updated.empty();
        } catch (const std::exception& e) {
            LOG_WARN << "media complete: could not update the asset: " << e.what();
        } catch (...) {
            LOG_WARN << "media complete: could not update the asset: unknown error";
        }
        if (!assetUpdated) {
            // The upload reservation belongs to this user. Releasing it is safe
            // when we cannot reattach the completed object to its registry row.
            try { db->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(size)); } catch (...) { LOG_WARN << "media complete: quota release failed uid=" << uid << " bytes=" << size; }
            auto r = ::utils::jsonError("asset_registration_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
        ::utils::JsonBuilder out;
        out.beginObj().strField("cdn_url", publicUrl).strField("url", publicUrl)
           .strField("object_key", objectKey).intField("byte_size", static_cast<long long>(size)).endObj();
        auto r = ::utils::jsonResponse(std::move(out));
        r->addHeader("Cache-Control", "no-store");
        cb(r);
    } catch (const std::exception& e) {
        LOG_ERROR << "media complete failed: " << e.what();
        auto r = ::utils::jsonError("storage_unavailable");
        r->setStatusCode(k503ServiceUnavailable);
        cb(r);
    }
}
void MediaController::downloadPrivate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string filename) {
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Light};
    if (!admission.admitted()) {
        auto r = ::utils::jsonError("overloaded");
        r->setStatusCode(k503ServiceUnavailable);
        r->addHeader("Retry-After", ::utils::retryAfterFor(admission.cls()));
        cb(r);
        return;
    }
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    const std::string relative = ::utils::MediaCleanup::localRelativePath(::utils::MediaCleanup::privateUrlFor(filename));
    if (relative.empty()) {
        auto r = ::utils::jsonError("invalid filename"); r->setStatusCode(k400BadRequest);
        cb(r); return;
    }
    const std::string mediaUrl = ::utils::MediaCleanup::privateUrlFor(filename);
    const std::string filePath = ::utils::MediaCleanup::uploadBase() + "/private/" + relative;
    ::utils::offloadResponse(::utils::WorkerPools::mediaPool(), [uid, mediaUrl, filePath, filename, relative]() {
        // Ban check does Redis/DB work: keep it off the I/O loop (like every
        // other controller) instead of blocking the event loop here.
        if (!::utils::callerActive(uid)) return ::utils::accountSuspendedResponse();
        auto db = ::utils::resolveDb();
        if (!db) {
            auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        // Authorization first, uniform 404: neither file existence nor
        // conversation membership is leaked to non-participants.
        try {
            auto access = db->execSqlSync(
                "SELECT 1 FROM messages m JOIN conversations c ON c.id=m.conversation_id "
                "WHERE (m.media_url=$1 OR m.thumbnail_url=$1) AND (c.user1_id=$2 OR c.user2_id=$2) LIMIT 1", mediaUrl, uid);
            if (access.empty()) {
                auto r = ::utils::jsonError("file_not_found"); r->setStatusCode(k404NotFound); return r;
            }
        } catch (...) {
            auto r = ::utils::jsonError("authorization_unavailable"); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        if (!std::filesystem::exists(filePath)) {
            auto r = ::utils::jsonError("file_not_found"); r->setStatusCode(k404NotFound); return r;
        }
        auto resp = HttpResponse::newHttpResponse();
        resp->setStatusCode(k200OK);
        ::utils::setContentType(resp, "application/octet-stream");
        resp->addHeader("X-Accel-Redirect", "/internal_private_media/" + relative);
        resp->addHeader("Cache-Control", "private, no-cache, no-store, must-revalidate");
        resp->addHeader("X-Content-Type-Options", "nosniff");
        return resp;
    }, std::move(cb), std::move(admission));
}
