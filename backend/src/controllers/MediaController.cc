#include "MediaController.h"
#include <drogon/drogon.h>
#include <drogon/MultiPart.h>
#include <json/json.h>
#include <filesystem>
#include <fstream>
#include <random>
#include <algorithm>
#include <atomic>
#include "../utils/Globals.h"
#include "../utils/JwtUtil.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
using namespace drogon;

// P1 FIX: g_jwt/g_db declared in utils/Globals.h — no per-file re-extern.

static bool validateMagicBytes(const std::string& path, const std::string& ext) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    unsigned char header[12] = {0};
    in.read(reinterpret_cast<char*>(header), sizeof(header));
    size_t n = in.gcount();
    if (n < 4) return false;
    if (ext == ".jpg" || ext == ".jpeg") return header[0]==0xFF && header[1]==0xD8 && header[2]==0xFF;
    if (ext == ".png") return header[0]==0x89 && header[1]=='P' && header[2]=='N' && header[3]=='G';
    if (ext == ".webp") return n>=12 && header[0]=='R' && header[1]=='I' && header[2]=='F' && header[3]=='F' && header[8]=='W' && header[9]=='E' && header[10]=='B' && header[11]=='P';
    if (ext == ".mp4") {
        // Root-cause fix: valid MP4s may start with a `free`/`mdat` box before
        // `ftyp` (common with fragmented encoders). Scan the first 64 bytes
        // for the brand instead of requiring offset 4 exactly.
        if (n >= 8 && header[4]=='f' && header[5]=='t' && header[6]=='y' && header[7]=='p') return true;
        unsigned char probe[64] = {0};
        std::ifstream pin(path, std::ios::binary);
        if (!pin) return false;
        pin.read(reinterpret_cast<char*>(probe), sizeof(probe));
        size_t m = pin.gcount();
        for (size_t i = 0; i + 4 <= m; ++i) {
            if (probe[i]=='f' && probe[i+1]=='t' && probe[i+2]=='y' && probe[i+3]=='p') return true;
        }
        return false;
    }
    if (ext == ".pdf") return header[0]=='%' && header[1]=='P' && header[2]=='D' && header[3]=='F';
    // P2.30 FIX: Strict audio magic bytes verification
    if (ext == ".mp3") {
        bool isId3 = (header[0] == 'I' && header[1] == 'D' && header[2] == '3');
        bool isSync = (header[0] == 0xFF && (header[1] & 0xE0) == 0xE0);
        return isId3 || isSync;
    }
    if (ext == ".aac") {
        return (header[0] == 0xFF && (header[1] & 0xF0) == 0xF0);
    }
    if (ext == ".m4a") {
        return n >= 8 && header[4] == 'f' && header[5] == 't' && header[6] == 'y' && header[7] == 'p';
    }
    // P1 FIX: مسجل أندرويد الافتراضي ينتج ogg/3gp/wav — رفضها كان يكسر رفع
    // الرسائل الصوتية. تحقق سحري صارم لكل صيغة (لا ثقة بالامتداد وحده).
    if (ext == ".ogg" || ext == ".oga" || ext == ".opus") {
        return header[0]=='O' && header[1]=='g' && header[2]=='g' && header[3]=='S';
    }
    if (ext == ".3gp" || ext == ".3g2") {
        // حاوية ISO-BMFF مثل mp4 — امسح أول 64 بايت عن ftyp.
        if (n >= 8 && header[4]=='f' && header[5]=='t' && header[6]=='y' && header[7]=='p') return true;
        unsigned char probe[64] = {0};
        std::ifstream pin(path, std::ios::binary);
        if (!pin) return false;
        pin.read(reinterpret_cast<char*>(probe), sizeof(probe));
        size_t m = pin.gcount();
        for (size_t i = 0; i + 4 <= m; ++i) {
            if (probe[i]=='f' && probe[i+1]=='t' && probe[i+2]=='y' && probe[i+3]=='p') return true;
        }
        return false;
    }
    if (ext == ".wav") {
        return n>=12 && header[0]=='R' && header[1]=='I' && header[2]=='F' && header[3]=='F'
            && header[8]=='W' && header[9]=='A' && header[10]=='V' && header[11]=='E';
    }
    return false;
}

// P1 FIX: مسار مطلق حسب البيئة — الحفظ النسبي "./uploads" هش حسب cwd
// (systemd/docker/dev). /app/uploads أولاً (صورة الإنتاج)، ثم ./uploads.
static std::string uploadBase() {
    try {
        std::error_code ec;
        if (std::filesystem::is_directory("/app/uploads", ec) && !ec) return "/app/uploads";
    } catch (...) {}
    return "./uploads";
}

void MediaController::upload(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P1.26 FIX: Use mediaPool instead of criticalPool to prevent RAM starvation
    ::utils::offloadCallback(::utils::WorkerPools::mediaPool(),
        [req](auto&& workerCb) {
            uploadBlocking(req, std::move(workerCb));
        },
        std::move(cb));
}

void MediaController::uploadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // P0 Fix: require JWT + file validation (whitelist, size, uuid name)
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ",0)==0) {
        if (!g_jwt) { Json::Value e; e["error"]="service_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        uid = g_jwt->verifyAccessToken(auth.substr(7));
    }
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
    // Exactly one file per upload keeps storage authorization and response semantics deterministic.
    if (files.size() != 1) { Json::Value e; e["error"]="exactly one file is required"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
    // 16M to match nginx upload limits
    const size_t MAX_FILE = 16 * 1024 * 1024;
    for (auto &f : files) if (f.fileLength() > MAX_FILE) { Json::Value e; e["error"]="file too large (16M max)"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    // Extra path-traversal guard + ext strict whitelist
    for (auto &f : files) {
        auto orig = f.getFileName();
        if (orig.find("..") != std::string::npos || orig.find('/') != std::string::npos || orig.find('\\') != std::string::npos ||
            orig.find('\r') != std::string::npos || orig.find('\n') != std::string::npos || orig.find(':') != std::string::npos || orig.size() > 128) {
            Json::Value e; e["error"]="invalid filename"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }

    // P0.2 FIX: Separate public product assets from private media
    std::string typeParam = req->getParameter("type");
    std::string privacyHdr = req->getHeader("X-Media-Privacy");
    // Public media is an explicit capability: only type=product may enter the public tree.
    // Everything else is private by default to prevent an authenticated client
    // from accidentally publishing chat/voice/file uploads.
    if (!typeParam.empty() && typeParam != "product" && typeParam != "private") {
        Json::Value e; e["error"]="invalid media type"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    if (typeParam == "product" && privacyHdr == "private") {
        Json::Value e; e["error"]="conflicting media privacy"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const bool isPrivate = typeParam != "product";
    const std::string base = uploadBase();
    std::string subDir = isPrivate ? (base + "/private") : (base + "/products");
    try {
        std::filesystem::create_directories(subDir);
    } catch (...) {}

    std::string cdnUrl;
    for (auto &f : files) {
        std::string ext = ".bin";
        auto orig = f.getFileName();
        auto pos = orig.rfind('.');
        if (pos != std::string::npos) ext = orig.substr(pos);
        // whitelist + normalize to lower
        for (auto &c: ext) c = std::tolower(c);
        if (ext!=".jpg" && ext!=".jpeg" && ext!=".png" && ext!=".webp" && ext!=".mp4" && ext!=".mp3" && ext!=".aac" && ext!=".m4a" && ext!=".ogg" && ext!=".oga" && ext!=".opus" && ext!=".3gp" && ext!=".3g2" && ext!=".wav" && ext!=".pdf") ext=".bin";
        if (ext==".bin") { Json::Value e; e["error"]="unsupported file type"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        // P1 FIX: حارس مساحة القرص — مستخدم موثق واحد 16MB×∞ كان يملأ القرص.
        // حد 512MB احترازي قبل الكتابة (best-effort، لا يغني عن quota لكل مستخدم).
        try {
            auto sp = std::filesystem::space(subDir);
            if (sp.available < static_cast<std::uintmax_t>(512) * 1024 * 1024) {
                LOG_WARN << "Upload rejected: low disk space";
                Json::Value e; e["error"]="storage_unavailable"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
        } catch (...) {}
        // P3 FIX: quota يومية لكل مستخدم (انظر 07_media_quota.sql) — حجز ذري
        // قبل الكتابة، وتحرير best-effort عند أي فشل لاحق. بلا جدول (قاعدة
        // قبل الترحيل) نكمل مفتوحين: حد الملف + حارس القرص ما زالا يحميان.
        const long long fileLen = static_cast<long long>(f.fileLength());
        long long quotaMb = 512;
        if (const char* qe = std::getenv("UPLOAD_DAILY_QUOTA_MB")) { try { quotaMb = std::stoll(qe); } catch (...) {} }
        quotaMb = std::clamp(quotaMb, 16LL, 10240LL);
        auto quotaDb = g_db ? g_db : drogon::app().getDbClient();
        bool quotaReserved = false;
        auto releaseQuota = [&]() {
            if (!quotaReserved || !quotaDb) return;
            try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) {}
            quotaReserved = false;
        };
        if (quotaDb) {
            try {
                auto qr = quotaDb->execSqlSync("SELECT reserve_upload_bytes($1,$2::bigint) AS total", uid, std::to_string(fileLen));
                const long long total = qr.empty() ? 0 : qr[0]["total"].as<long long>();
                if (total > quotaMb * 1024 * 1024) {
                    try { quotaDb->execSqlSync("SELECT release_upload_bytes($1,$2::bigint)", uid, std::to_string(fileLen)); } catch (...) {}
                    Json::Value e; e["error"]="quota_exceeded"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k429TooManyRequests); cb(r); return;
                }
                quotaReserved = true;
            } catch (...) {
                static std::atomic<bool> quotaWarned{false};
                if (!quotaWarned.exchange(true)) LOG_WARN << "Upload quota table unavailable (apply 07_media_quota.sql) — continuing with file/disk caps only";
            }
        }
        std::string newName = drogon::utils::getUuid() + ext;
        std::string savePath = subDir + "/" + newName;
        try {
            f.saveAs(savePath);
        } catch (...) {
            releaseQuota();
            Json::Value e; e["error"]="upload failed"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        // Confirm file written and valid
        try {
            auto sz = std::filesystem::file_size(savePath);
            if (sz == 0) { std::filesystem::remove(savePath); releaseQuota(); Json::Value e; e["error"]="upload failed"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return; }
            if (!validateMagicBytes(savePath, ext)) { std::filesystem::remove(savePath); releaseQuota(); Json::Value e; e["error"]="invalid file content"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return; }
        } catch(...) {
            std::filesystem::remove(savePath);
            releaseQuota();
            Json::Value e; e["error"]="upload validation failed"; auto r=HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        cdnUrl = isPrivate ? ("/api/v1/media/private/" + newName) : ("/uploads/products/" + newName);
        break;
    }
    Json::Value out; out["cdn_url"]=cdnUrl; out["url"]=cdnUrl;
    cb(HttpResponse::newHttpJsonResponse(out));
}

void MediaController::downloadPrivate(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string filename) {
    std::string auth = req->getHeader("Authorization");
    std::string uid;
    if (auth.rfind("Bearer ", 0) == 0 && g_jwt) uid = g_jwt->verifyAccessToken(auth.substr(7));
    if (uid.empty()) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k401Unauthorized);
        cb(r); return;
    }
    if (filename.find("..") != std::string::npos || filename.find('/') != std::string::npos || filename.find('\\') != std::string::npos ||
        filename.find('\r') != std::string::npos || filename.find('\n') != std::string::npos || filename.find(':') != std::string::npos || filename.size() > 128) {
        Json::Value e; e["error"] = "invalid filename";
        auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k400BadRequest);
        cb(r); return;
    }
    const std::string mediaUrl = "/api/v1/media/private/" + filename;
    const std::string filePath = uploadBase() + "/private/" + filename;
    ::utils::offloadResponse(::utils::WorkerPools::mediaPool(), [uid, mediaUrl, filePath]() {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) {
            Json::Value e; e["error"] = "service_unavailable";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        if (!std::filesystem::exists(filePath)) {
            Json::Value e; e["error"] = "file_not_found";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k404NotFound); return r;
        }
        // A private attachment is accessible only if the authenticated user sent/received
        // a message containing this exact media URL. P1 FIX: thumbnails were checked
        // against media_url only, so private voice/file thumbnails returned 403.
        // Check both columns (same row-level authorization, no wider access).
        try {
            auto access = db->execSqlSync(
                "SELECT 1 FROM messages m JOIN conversations c ON c.id=m.conversation_id "
                "WHERE (m.media_url=$1 OR m.thumbnail_url=$1) AND (c.user1_id=$2 OR c.user2_id=$2) LIMIT 1", mediaUrl, uid);
            if (access.empty()) {
                Json::Value e; e["error"] = "forbidden";
                auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k403Forbidden); return r;
            }
        } catch (...) {
            Json::Value e; e["error"] = "authorization_unavailable";
            auto r = HttpResponse::newHttpJsonResponse(e); r->setStatusCode(k503ServiceUnavailable); return r;
        }
        auto resp = HttpResponse::newHttpResponse();
        resp->setStatusCode(k200OK);
        resp->addHeader("X-Accel-Redirect", "/internal_private_media/" + std::filesystem::path(filePath).filename().string());
        resp->addHeader("Cache-Control", "private, no-cache, no-store, must-revalidate");
        resp->addHeader("X-Content-Type-Options", "nosniff");
        return resp;
    }, std::move(cb));
}