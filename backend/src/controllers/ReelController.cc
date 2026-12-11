#include "ReelController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <optional>
#include "../services/AiService.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/Cache.h"
#include "../utils/Config.h"
#include "../utils/AsyncWorker.h"
#include "../utils/MediaCleanup.h"
#include "../utils/ModerationRunner.h"
#include "../utils/TextUtil.h"
#include <drogon/utils/Utilities.h>
#include <atomic>
#include "../utils/JwtUtil.h"
#include "../utils/JsonWrite.h"
#include "../utils/RowJson.h"
#include "../utils/Coalescer.h"
#include "../utils/JsonIn.h"
using namespace drogon;
namespace {
const char* const kReelSelect =
    "SELECT r.id,COALESCE(r.product_id::text,'') AS product_id,r.video_uri,r.thumbnail_uri,"
    "COALESCE(r.audio_uri,'') AS audio_uri,COALESCE(r.description,'') AS description,"
    "COALESCE(r.title,'') AS title,COALESCE(r.category,'') AS category,COALESCE(r.language,'') AS language,"
    "COALESCE(r.media_type,'') AS media_type,COALESCE(r.mime_type,'') AS mime_type,"
    "COALESCE(r.file_size,0) AS file_size,COALESCE(r.duration_seconds,0) AS duration_seconds,"
    "COALESCE(r.width,0) AS width,COALESCE(r.height,0) AS height,"
    "r.views_count,r.likes_count,r.comments_count,r.merchant_id,r.merchant_name,"
    "COALESCE(r.merchant_avatar,'') AS merchant_avatar,"
    "COALESCE(r.is_visible,true) AS is_visible,"
    "COALESCE(r.moderation_status,'approved') AS moderation_status,"
    "r.date_added,r.created_at "
    "FROM reels r ";
const char* const kReelDetailCols =
    "SELECT id,COALESCE(product_id::text,'') AS product_id,video_uri,thumbnail_uri,"
    "COALESCE(audio_uri,'') AS audio_uri,COALESCE(description,'') AS description,"
    "COALESCE(title,'') AS title,COALESCE(category,'') AS category,COALESCE(language,'') AS language,"
    "COALESCE(media_type,'') AS media_type,COALESCE(mime_type,'') AS mime_type,"
    "COALESCE(file_size,0) AS file_size,COALESCE(duration_seconds,0) AS duration_seconds,"
    "COALESCE(width,0) AS width,COALESCE(height,0) AS height,"
    "views_count,likes_count,comments_count,merchant_id,merchant_name,"
    "COALESCE(NULLIF(merchant_avatar,''),COALESCE((SELECT avatar_uri FROM merchants WHERE id = reels.merchant_id),'')) AS merchant_avatar,"
    "COALESCE(is_visible,true) AS is_visible,"
    "COALESCE(moderation_status,'approved') AS moderation_status,"
    "date_added,created_at FROM reels ";
// Detail objects are written by appendReelJson below (RowJson streaming,
// same fields/order as the old tree builder).
// Direct row -> JSON writer for the reel feed. The detail endpoint keeps
// using the jsoncpp tree (it serves a single object), but a feed page used to
// build a tree of thousands of nodes and then serialise it a second time.
// Writing straight from the row removes the tree and most of the CPU cost of
// a reel page.
void appendReelJson(std::string& out, const drogon::orm::Row& r) {
    ::utils::RowJson j(out);
    j.beginObject();
    j.strField("id", r, "id");
    j.strField("video_uri", r, "video_uri");
    j.strField("thumbnail_uri", r, "thumbnail_uri");
    j.strField("audio_uri", r, "audio_uri");
    j.strField("description", r, "description");
    j.strField("product_id", r, "product_id");
    j.optStrField("title", r, "title");
    j.optStrField("category", r, "category");
    j.optStrField("language", r, "language");
    j.strField("media_type", r, "media_type");
    j.strField("mime_type", r, "mime_type");
    j.i64Field("file_size", r, "file_size", 0);
    j.intField("duration_seconds", r, "duration_seconds", 0);
    j.intField("width", r, "width", 0);
    j.intField("height", r, "height", 0);
    j.boolField("is_visible", r, "is_visible", true);
    j.strField("moderation_status", r, "moderation_status", "approved");
    j.strField("created_at", r, "created_at");
    j.optStrField("merchant_id", r, "merchant_id");
    j.optStrField("merchant_name", r, "merchant_name");
    j.strField("merchant_avatar", r, "merchant_avatar");
    j.intField("views_count", r, "views_count", 0);
    j.intField("likes_count", r, "likes_count", 0);
    j.intField("comments_count", r, "comments_count", 0);
    j.optI64Field("date_added", r, "date_added");
    j.endObject();
}
bool mediaUrlOk(const std::string& u, bool allowEmpty) {
    if (u.empty()) return allowEmpty;
    if (u.rfind("data:", 0) == 0) return false;
    // Use the same allowlist and path canonicalization as product and comment
    // media. This includes the configured Presigner public base and endpoint,
    // which the old Reel-only host list accidentally rejected.
    return ::utils::MediaCleanup::isAllowedPublicMediaUrl(u, false);
}
int readBoundedInt(const ::utils::JsonIn& j, const char* key, int lo, int hi, int def) {
    if (!j.isMember(key)) return def;
    const ::utils::JsonIn v = j[key];
    if (!v.isNumeric()) return def;
    double d = 0;
    try { d = v.asDouble(); } catch (...) { return def; }
    if (!(d == d)) return def;
    const long long asInt = static_cast<long long>(d);
    if (static_cast<double>(asInt) != d) return def;
    if (asInt < lo || asInt > hi) return -1;
    return static_cast<int>(asInt);
}

// ---------------------------------------------------------------------------
// Reel feed query parsing / caching
// ---------------------------------------------------------------------------
struct ReelListQuery {
    int limit = 20;
    std::string merchantId;
    std::string cursor;
    bool hasCursor = false;
    long long cursorDate = 0;
    std::string cursorId;
    const char* errorCode = nullptr;  // set when the request is malformed
};

bool parseReelListQuery(const drogon::HttpRequestPtr& req, ReelListQuery& q) {
    int limit = 20;
    try { if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit")); } catch (...) {}
    q.limit = std::clamp(limit, 1, 40);

    q.merchantId = req->getParameter("merchant_id");
    if (q.merchantId.empty()) q.merchantId = req->getParameter("merchantId");
    if (q.merchantId.empty()) q.merchantId = req->getParameter("user_id");
    if (q.merchantId.size() > 128) q.merchantId = ::utils::truncateUtf8(q.merchantId, 128);

    q.cursor = req->getParameter("cursor");
    if (q.cursor.size() > 512) { q.errorCode = "invalid_cursor"; return false; }
    if (!q.cursor.empty()) {
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(q.cursor);
        const auto sep = decoded.find(':');
        if (sep == std::string::npos) { q.errorCode = "invalid_cursor"; return false; }
        try {
            q.cursorDate = std::stoll(decoded.substr(0, sep));
            q.cursorId = decoded.substr(sep + 1);
            if (q.cursorId.size() > 128) { q.errorCode = "invalid_cursor"; return false; }
            q.hasCursor = !q.cursorId.empty();
        } catch (...) {
            q.errorCode = "invalid_cursor";
            return false;
        }
    }
    return true;
}

std::string reelListCacheKey(const ReelListQuery& q) {
    const std::string rawKey = q.merchantId + ":" + q.cursor + ":" + std::to_string(q.limit);
    return ::utils::LruCache::versionedKey("reels", rawKey);
}

std::string packReelListCache(const std::string& nextCursor, bool hasMore, std::size_t count,
                               const std::string& body) {
    std::string out;
    out.reserve(body.size() + 64);
    out += nextCursor;
    out.push_back('\n');
    out += hasMore ? "1" : "0";
    out.push_back('\n');
    out += std::to_string(count);
    out.push_back('\n');
    out += body;
    return out;
}

HttpResponsePtr reelListResponseFromCache(const std::string& cached, const char* hitVal) {
    std::string_view sv(cached);
    std::string_view cursorOut;
    std::string_view hasMoreOut = "false";
    std::string_view totalOut;
    std::string_view bodyOut = sv;

    if (!sv.empty() && sv.front() != '[') {
        const size_t p1 = sv.find('\n');
        const size_t p2 = p1 == std::string_view::npos ? std::string_view::npos : sv.find('\n', p1 + 1);
        const size_t p3 = p2 == std::string_view::npos ? std::string_view::npos : sv.find('\n', p2 + 1);
        if (p1 != std::string_view::npos && p2 != std::string_view::npos && p3 != std::string_view::npos) {
            cursorOut = sv.substr(0, p1);
            hasMoreOut = (sv.substr(p1 + 1, p2 - p1 - 1) == "1") ? "true" : "false";
            totalOut = sv.substr(p2 + 1, p3 - p2 - 1);
            bodyOut = sv.substr(p3 + 1);
        }
    }
    auto r = HttpResponse::newHttpResponse();
    r->setBody(std::string(bodyOut.data(), bodyOut.size()));
    ::utils::markJson(r);
    r->addHeader("X-Cache", hitVal);
    r->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
    r->addHeader("X-Has-More", std::string(hasMoreOut));
    if (!cursorOut.empty()) {
        std::string c(cursorOut);
        r->addHeader("X-Next-Cursor", c);
        r->addHeader("X-Prefetch-Next", c);
    }
    if (!totalOut.empty()) r->addHeader("X-Total-Count", std::string(totalOut));
    return r;
}

// Event-loop fast path: answer from the in-process L1 map without occupying a
// worker thread.
std::optional<HttpResponsePtr> fastReelListResponse(const drogon::HttpRequestPtr& req) {
    ReelListQuery q;
    if (!parseReelListQuery(req, q)) return std::nullopt;
    const std::string cacheKey = reelListCacheKey(q);
    auto cached = ::utils::LruCache::instance().getShared(cacheKey);
    if (!cached) {
        // Stale-while-revalidate (see ProductController::fastListResponse).
        if (auto stale = ::utils::LruCache::instance().getSharedAllowExpired(cacheKey, 30)) {
            return reelListResponseFromCache(*stale, "STALE");
        }
        return std::nullopt;
    }
    return reelListResponseFromCache(*cached, "HIT");
}

// All moderation runs on the bounded moderation pool, after the write is committed.
// The public row remains hidden unless text policy and three sampled frames are safe.
void scheduleReelModeration(const std::string& id,
                            const std::string& expectedTitle,
                            const std::string& expectedCategory,
                            const std::string& expectedDescription,
                            bool visibleAfterApproval,
                            int attempt = 0) {
    auto modTicket = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Heavy);
    const bool queued = modTicket->admitted() && ::utils::WorkerPools::moderationPool().enqueue(
        [id, expectedTitle, expectedCategory, expectedDescription, visibleAfterApproval, attempt, modTicket]() {
            bool claimed = false;
            std::string claimToken;
            const auto releaseClaim = [&]() {
                if (!claimed) return;
                try {
                    auto releaseDb = g_db ? g_db : drogon::app().getDbClient();
                    if (releaseDb) releaseDb->execSqlSync(
                        "UPDATE reels SET moderation_claimed_at=NULL, moderation_claim_token=NULL WHERE id=$1 AND is_deleted=false "
                        "AND moderation_status='pending' AND COALESCE(title,'')=$2 "
                        "AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                        "AND moderation_claim_token=$5::uuid",
                        id, expectedTitle, expectedCategory, expectedDescription, claimToken);
                } catch (...) {}
                claimed = false;
            };
            const auto rejectMalformedFrames = [&](const std::string& reason) {
                if (!claimed) return;
                try {
                    auto rejectDb = g_db ? g_db : drogon::app().getDbClient();
                    if (rejectDb) {
                        const auto rejected = rejectDb->execSqlSync(
                            "UPDATE reels SET is_visible=false, moderation_status='rejected', "
                            "moderation_claimed_at=NULL, moderation_claim_token=NULL "
                            "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                            "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                            "AND moderation_claim_token=$5::uuid RETURNING id",
                            id, expectedTitle, expectedCategory, expectedDescription, claimToken);
                        if (!rejected.empty()) {
                            ::utils::LruCache::instance().del("reel:" + id);
                            ::utils::RedisCache::instance().del("reel:" + id);
                            ::utils::LruCache::incrementReelVersion();
                            LOG_WARN << "reel-moderation: malformed sampled frames; rejected id="
                                     << id << " reason=" << reason;
                        } else {
                            releaseClaim();
                        }
                    } else {
                        releaseClaim();
                    }
                } catch (...) {
                    releaseClaim();
                }
                claimed = false;
            };
            const auto retryLater = [&]() {
                releaseClaim();
                if (attempt >= 3) return;
                auto* loop = ::utils::reactorLoop();
                if (!loop) return;
                const int nextAttempt = attempt + 1;
                const double delaySeconds = 5.0 * static_cast<double>(nextAttempt);
                loop->runAfter(delaySeconds,
                    [id, expectedTitle, expectedCategory, expectedDescription,
                     visibleAfterApproval, nextAttempt]() {
                        scheduleReelModeration(id, expectedTitle, expectedCategory,
                                               expectedDescription, visibleAfterApproval, nextAttempt);
                    });
            };
            const auto geminiKeyPresent = []() {
                const char* k = std::getenv("GEMINI_API_KEY");
                return k && std::string(k).find_first_not_of(" \t\r\n") != std::string::npos;
            };
            try {
                auto db = g_db ? g_db : drogon::app().getDbClient();
                const auto moderator = g_ai;
                // Permissive publication is keyed on PROVIDER AVAILABILITY
                // (no Gemini key configured, or no moderator service at all),
                // not merely on g_ai==nullptr: AiService is always
                // constructed, so a missing key otherwise left reels pending
                // forever even with MODERATION_PERMISSIVE_WITHOUT_KEY=1,
                // while a breaker-open outage (key present) must still retry.
                const auto permissiveWithoutProvider = [&]() {
                    return ::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY") &&
                           (!moderator || !geminiKeyPresent());
                };
                // Fenced permissive publish (mirrors ProductController): take
                // the claim lease first (or reuse ours), then publish only
                // while claim_token still matches AND the frame set is the
                // one captured at claim time — a concurrent recovery worker
                // that took over the lease can never be overridden by this
                // permissive path, and content edits mid-flight block it.
                const auto approveWithoutProvider = [&](const drogon::orm::DbClientPtr& pdb) -> bool {
                    try {
                        std::string frameJsonLocal;
                        if (!claimed) {
                            const auto claimRows = pdb->execSqlSync(
                                "UPDATE reels SET moderation_claimed_at=NOW(), moderation_claim_token=gen_random_uuid() "
                                "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                                "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                                "AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes') "
                                "RETURNING moderation_claim_token::text AS claim_token, moderation_frame_urls::text AS frame_json",
                                id, expectedTitle, expectedCategory, expectedDescription);
                            if (claimRows.empty()) return false;
                            claimed = true;
                            claimToken = claimRows[0]["claim_token"].as<std::string>();
                            frameJsonLocal = claimRows[0]["frame_json"].as<std::string>();
                        } else {
                            const auto fr = pdb->execSqlSync(
                                "SELECT moderation_frame_urls::text AS frame_json FROM reels WHERE id=$1 AND moderation_claim_token=$2::uuid",
                                id, claimToken);
                            if (fr.empty()) return false;
                            frameJsonLocal = fr[0]["frame_json"].as<std::string>();
                        }
                        const auto approved = pdb->execSqlSync(
                            "UPDATE reels SET is_visible=($5::boolean AND moderation_publish_intent), moderation_status='approved', "
                            "moderation_claimed_at=NULL, moderation_claim_token=NULL "
                            "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                            "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                            "AND moderation_frame_urls=$6::jsonb AND moderation_claim_token=$7::uuid RETURNING id",
                            id, expectedTitle, expectedCategory, expectedDescription,
                            visibleAfterApproval ? "true" : "false", frameJsonLocal, claimToken);
                        if (!approved.empty()) {
                            ::utils::LruCache::instance().del("reel:" + id);
                            ::utils::RedisCache::instance().del("reel:" + id);
                            ::utils::LruCache::incrementReelVersion();
                            claimed = false;
                            return true;
                        }
                        releaseClaim();
                    } catch (...) { releaseClaim(); }
                    return false;
                };
                if (!db || !moderator) {
                    if (db && permissiveWithoutProvider() && approveWithoutProvider(db)) {
                        LOG_WARN << "reel-moderation: published without provider (permissive) id=" << id;
                        return;
                    }
                    LOG_WARN << "reel-moderation: service unavailable; leaving pending id=" << id
                             << " attempt=" << (attempt + 1);
                    retryLater();
                    return;
                }
                auto rows = db->execSqlSync(
                    "UPDATE reels SET moderation_claimed_at=NOW(), moderation_claim_token=gen_random_uuid() "
                    "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                    "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                    "AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes') "
                    "RETURNING moderation_frame_urls::text AS frame_json, moderation_claim_token::text AS claim_token, "
                    "video_uri, COALESCE(media_type,'') AS media_type",
                    id, expectedTitle, expectedCategory, expectedDescription);
                if (rows.empty()) return; // already claimed, changed, deleted, or manually moderated
                claimed = true;
                claimToken = rows[0]["claim_token"].as<std::string>();
                const std::string frameJson = rows[0]["frame_json"].as<std::string>();
                // A reel without extracted frames is legitimate (short videos,
                // clients that cannot sample frames). Requiring EXACTLY three
                // permanently rejected every such reel. Accept 0..3 frames and
                // fall back to text-only moderation when there are none.
                // Parsed with simdjson directly (no tree conversion).
                std::vector<std::string> frames;
                {
                    bool framesMalformed = false;
                    bool framesNonString = false;
const auto frameDoc = ::utils::JsonIn::parse(frameJson);
                    if (!frameDoc || !frameDoc->isArray() || frameDoc->size() > 3) {
                        framesMalformed = true;
                    } else {
                        frames.reserve(frameDoc->size());
                        for (const auto& el : *frameDoc) {
                            if (!el.isString()) {
                                framesNonString = true;
                                break;
                            }
                            frames.emplace_back(el.asStringSafe());
                        }
                    }

                    if (framesMalformed) {
                        rejectMalformedFrames("invalid_frame_array");
                        return;
                    }
                    if (framesNonString) {
                        rejectMalformedFrames("non_string_frame_url");
                        return;
                    }
                }
                for (const auto& url : frames) {
                    const std::string ext = ::utils::MediaCleanup::extensionOf(url);
                    const bool imageExt = ext == ".jpg" || ext == ".jpeg" || ext == ".png" ||
                                          ext == ".webp" || ext == ".gif";
                    if (url.rfind("https://", 0) != 0 || !imageExt ||
                        !::utils::MediaCleanup::isAllowedPublicMediaUrl(url, false)) {
                        rejectMalformedFrames("disallowed_frame_url");
                        return;
                    }
                }
                const std::string videoUri = rows[0]["video_uri"].isNull()
                    ? std::string{} : rows[0]["video_uri"].as<std::string>();
                const std::string mediaType = rows[0]["media_type"].isNull()
                    ? std::string{} : rows[0]["media_type"].as<std::string>();
                const std::string videoExt = ::utils::MediaCleanup::extensionOf(videoUri);
                const bool isVideo = mediaType == "video" ||
                    (mediaType.empty() && (videoExt == ".mp4" || videoExt == ".mov" || videoExt == ".webm" ||
                                           videoExt == ".mkv" || videoExt == ".m4v" || videoExt == ".3gp"));
                bool safe = false;
                std::string reason;
                if (isVideo && !videoUri.empty()) {
                    // ONE provider request for video: the prompt already carries
                    // title/category/description, so the separate text call is
                    // skipped to save quota.
                    const auto videoResult = moderator->moderateVideo(
                        videoUri, expectedTitle, expectedCategory, expectedDescription, "ar", 60L);
                    if (!videoResult.providerFailed) {
                        safe = videoResult.isSafe;
                        reason = videoResult.reason;
                    } else {
                        // No video-capable provider configured (or it is down):
                        // fall back to text + sampled frames so the reel is not
                        // stuck pending forever.
                        LOG_WARN << "reel-moderation: video provider failed; falling back to text+frames id="
                                 << id << " attempt=" << (attempt + 1);
                        const auto textResult = moderator->moderate(expectedTitle, expectedCategory,
                                                                     expectedDescription, "ar", 6L);
                        if (textResult.providerFailed) {
                            if (permissiveWithoutProvider() && approveWithoutProvider(db)) {
                                LOG_WARN << "reel-moderation: published without provider (permissive) id=" << id;
                                return;
                            }
                            retryLater(); return;
                        }
                        safe = textResult.isSafe;
                        reason = textResult.reason;
                        if (safe && !frames.empty()) {
                            const auto fallback = moderator->moderateImages(
                                frames, expectedTitle, expectedCategory, expectedDescription, "ar", 8L);
                            if (fallback.providerFailed) { retryLater(); return; }
                            safe = fallback.isSafe;
                            if (!safe) reason = fallback.reason;
                        }
                    }
                } else {
                    const auto textResult = moderator->moderate(expectedTitle, expectedCategory,
                                                                 expectedDescription, "ar", 6L);
                    if (textResult.providerFailed) {
                        if (permissiveWithoutProvider() && approveWithoutProvider(db)) {
                            LOG_WARN << "reel-moderation: published without provider (permissive) id=" << id;
                            return;
                        }
                        LOG_WARN << "reel-moderation: text provider failed; leaving pending id=" << id
                                 << " attempt=" << (attempt + 1);
                        retryLater();
                        return;
                    }
                    safe = textResult.isSafe;
                    reason = textResult.reason;
                    if (safe && mediaType != "audio") {
                        std::vector<std::string> imageUrls;
                        // moderateImages only accepts public https URLs; a
                        // relative /uploads path would be a permanent provider
                        // failure. Frames are always uploaded CDN URLs.
                        if (videoUri.rfind("https://", 0) == 0) imageUrls.push_back(videoUri);
                        for (const auto& frame : frames) {
                            if (imageUrls.size() >= 3) break;
                            imageUrls.push_back(frame);
                        }
                        if (!imageUrls.empty()) {
                            const auto visualResult = moderator->moderateImages(
                                imageUrls, expectedTitle, expectedCategory, expectedDescription, "ar", 8L);
                            if (visualResult.providerFailed) {
                                LOG_WARN << "reel-moderation: vision provider failed; leaving pending id=" << id
                                         << " attempt=" << (attempt + 1);
                                retryLater();
                                return;
                            }
                            safe = visualResult.isSafe;
                            if (!safe) reason = visualResult.reason;
                        }
                    }
                }
                drogon::orm::Result changed{nullptr};
                if (safe) {
                    changed = db->execSqlSync(
                        // Honour the owner's current intent: a hide issued while
                        // moderation was running sets moderation_publish_intent
                        // to false and must not be overridden by this approval.
                        "UPDATE reels SET is_visible=($5::boolean AND moderation_publish_intent),moderation_status='approved', "
                        "moderation_claimed_at=NULL, moderation_claim_token=NULL "
                        "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                        "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                        "AND moderation_frame_urls=$6::jsonb AND moderation_claim_token=$7::uuid RETURNING id",
                        id, expectedTitle, expectedCategory, expectedDescription,
                        visibleAfterApproval ? "true" : "false", frameJson, claimToken);
                } else {
                    changed = db->execSqlSync(
                        "UPDATE reels SET is_visible=false,moderation_status='rejected', "
                        "moderation_claimed_at=NULL, moderation_claim_token=NULL "
                        "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                        "AND COALESCE(title,'')=$2 AND COALESCE(category,'')=$3 AND COALESCE(description,'')=$4 "
                        "AND moderation_frame_urls=$5::jsonb AND moderation_claim_token=$6::uuid RETURNING id",
                        id, expectedTitle, expectedCategory, expectedDescription, frameJson, claimToken);
                }
                if (changed.empty()) return; // content changed while the moderator was processing
                ::utils::LruCache::instance().del("reel:" + id);
                ::utils::RedisCache::instance().del("reel:" + id);
                ::utils::LruCache::incrementReelVersion();
                if (safe) LOG_INFO << "reel-moderation: text + " << frames.size() << " frames passed id=" << id;
                else LOG_WARN << "reel-moderation: rejected id=" << id << " reason=" << reason;
            } catch (const std::exception& e) {
                LOG_WARN << "reel-moderation: failed; leaving pending id=" << id
                         << " attempt=" << (attempt + 1) << " error=" << e.what();
                retryLater();
            } catch (...) {
                LOG_WARN << "reel-moderation: unknown failure; leaving pending id=" << id;
                retryLater();
            }
        });
    if (!queued) {
        LOG_WARN << "reel-moderation: moderation pool saturated; leaving pending id=" << id
                 << " attempt=" << (attempt + 1);
        if (attempt < 3) {
            if (auto* loop = drogon::app().getLoop()) {
                loop->runAfter(5.0 * static_cast<double>(attempt + 1),
                    [id, expectedTitle, expectedCategory, expectedDescription, visibleAfterApproval, attempt]() {
                        scheduleReelModeration(id, expectedTitle, expectedCategory,
                                               expectedDescription, visibleAfterApproval, attempt + 1);
                    });
            }
        }
    }
}
}

// Recover a bounded batch of interrupted moderation jobs after process startup.
// Recovered reels stay hidden until text + frame moderation completes.
void ReelController::recoverPendingModeration() {
    auto bulkTicket = std::make_shared<::utils::Governor::Ticket>(::utils::Governor::Class::Bulk);
    if (!bulkTicket->admitted()) {
        LOG_WARN << "reel-moderation recovery skipped: bulk governor saturated";
        return;
    }
    if (!::utils::WorkerPools::analyticsPool().enqueue([bulkTicket] {
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db) {
                LOG_WARN << "reel-moderation recovery skipped: database unavailable";
                return;
            }
            const auto rows = db->execSqlSync(
                "SELECT id, COALESCE(title,'') AS title, COALESCE(category,'') AS category, "
                "COALESCE(description,'') AS description, moderation_publish_intent FROM reels "
                "WHERE is_deleted=false AND is_visible=false AND moderation_status='pending' "
                "AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes') "
                "ORDER BY created_at ASC LIMIT 200");
            for (const auto& row : rows) {
                scheduleReelModeration(row["id"].as<std::string>(),
                    row["title"].as<std::string>(), row["category"].as<std::string>(),
                    row["description"].as<std::string>(),
                    [&row]() { bool k=false; const bool v=::utils::parsePgBool(row["moderation_publish_intent"],k); return k && v; }());
            }
            if (!rows.empty()) LOG_INFO << "reel-moderation recovery queued " << rows.size()
                                        << " pending reels (startup batch limit 200)";
        } catch (const std::exception& e) {
            LOG_WARN << "reel-moderation recovery failed: " << e.what();
        } catch (...) {
            LOG_WARN << "reel-moderation recovery failed: unknown error";
        }
    })) {
        LOG_WARN << "reel-moderation recovery skipped: analytics pool saturated";
    }
}

void ReelController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Fast path: a feed page that is already in the in-process L1 map is
    // answered straight from the I/O thread.
    ::utils::serveFastOrOffload(
        [req]() -> std::optional<HttpResponsePtr> { return fastReelListResponse(req); },
        [this, req](std::function<void(const HttpResponsePtr&)>&& inner) {
            ::utils::offloadCallback(::utils::WorkerPools::readPool(),
                [this, req](auto&& workerCb) {
                    this->listBlocking(req, std::move(workerCb));
                },
                std::move(inner), ::utils::Governor::Class::Light);
        },
        std::move(cb));
}
void ReelController::listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ReelListQuery q;
    if (!parseReelListQuery(req, q)) {
        auto r = ::utils::jsonError(q.errorCode ? q.errorCode : "invalid_request");
        r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const int limit = q.limit;
    const std::string& merchantId = q.merchantId;
    const bool hasCursor = q.hasCursor;
    const long long cursorDate = q.cursorDate;
    const std::string& cursorId = q.cursorId;
    const int fetchLimit = std::min(limit + 1, 101);
    const std::string cacheKey = reelListCacheKey(q);
    if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
        cb(reelListResponseFromCache(*c, "HIT"));
        return;
    }
    std::string rv;
    if (::utils::RedisCache::instance().get(cacheKey, rv)) {
        // Build the response first, then move the value into the L1 map.
        auto resp = reelListResponseFromCache(rv, "HIT-REDIS");
        ::utils::LruCache::instance().put(cacheKey, std::move(rv), 10);
        cb(resp);
        return;
    }
    // Coalesce identical concurrent work: one query serves every request
    // that asked for the same reel page while it was running.
    auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
    auto isLeader = std::make_shared<std::atomic<bool>>(false);
    auto sink = [cbHolder, isLeader](const std::string& payload, bool ok) {
        if (isLeader->load(std::memory_order_acquire))
            return;  // the leader answers by itself
        HttpResponsePtr resp;
        if (ok && !payload.empty()) {
            resp = reelListResponseFromCache(payload, "HIT-COALESCED");
        } else {
            resp = ::utils::jsonError("internal");
            resp->setStatusCode(k500InternalServerError);
        }
        (*cbHolder)(resp);
    };
    const auto joined = ::utils::Coalescer::join(cacheKey, sink);
    if (joined.role == ::utils::Coalescer::Role::Ready) {
        // A failed leader publishes an empty payload. Serving that as a 200
        // (with public cache headers) hid the failure from clients and caches.
        if (!joined.ok || joined.payload.empty()) {
            (*cbHolder)(::utils::makeError("internal", k500InternalServerError));
            return;
        }
        auto resp = reelListResponseFromCache(joined.payload, "HIT-COALESCED");
        (*cbHolder)(resp);
        return;
    }
    if (joined.role == ::utils::Coalescer::Role::Rejected) {
        auto resp = ::utils::makeError("overloaded", k503ServiceUnavailable);
        resp->addHeader("Retry-After", ::utils::retryAfterFor(::utils::Governor::Class::Light));
        (*cbHolder)(resp);
        return;
    }
    if (joined.role == ::utils::Coalescer::Role::Follower) {
        return;  // the leader publishes the result through the sink
    }
    isLeader->store(true, std::memory_order_release);
    ::utils::FlightGuard flight(cacheKey, true);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return; }
        drogon::orm::Result res{nullptr};
        if (hasCursor) {
            const std::string boundary = " WHERE r.is_deleted=false AND r.is_visible=true AND r.moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=r.merchant_id AND m.is_banned) AND (r.date_added < $1 OR (r.date_added = $1 AND r.id < $2))";
            if (!merchantId.empty()) {
                res = db->execSqlSync(
                    std::string(kReelSelect) + boundary + " AND r.merchant_id=$3" +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT $4",
                    cursorDate, cursorId, merchantId, static_cast<long long>(fetchLimit));
            } else {
                res = db->execSqlSync(
                    std::string(kReelSelect) + boundary +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT $3",
                    cursorDate, cursorId, static_cast<long long>(fetchLimit));
            }
        } else {
            const std::string baseWhere = " WHERE r.is_deleted=false AND r.is_visible=true AND r.moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=r.merchant_id AND m.is_banned)";
            if (!merchantId.empty()) {
                res = db->execSqlSync(
                    std::string(kReelSelect) + baseWhere + " AND r.merchant_id=$1" +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT $2",
                    merchantId, static_cast<long long>(fetchLimit));
            } else {
                res = db->execSqlSync(
                    std::string(kReelSelect) + baseWhere +
                    " ORDER BY r.date_added DESC,r.id DESC LIMIT $1",
                    static_cast<long long>(fetchLimit));
            }
        }
        const bool hasMore = res.size() > static_cast<std::size_t>(limit);
        // The page is written straight into the output buffer: no jsoncpp
        // tree, no second serialisation pass.
        const std::size_t rowCount = std::min<std::size_t>(res.size(), static_cast<std::size_t>(limit));
        std::string body;
        body.reserve(rowCount * 700 + 64);
        std::size_t emitted = 0;
        body.push_back('[');
        for (std::size_t i = 0; i < rowCount; ++i) {
            const auto &r = res[i];
            if (r["id"].isNull()) continue;
            if (emitted) body.push_back(',');
            appendReelJson(body, r);
            ++emitted;
        }
        body.push_back(']');
        std::string nextCursor;
        if (hasMore && emitted > 0) {
            try {
                const auto &last = res[static_cast<std::size_t>(limit - 1)];
                nextCursor = ::utils::JwtUtil::base64UrlEncode(std::to_string(last["date_added"].as<long long>()) + ":" + last["id"].as<std::string>());
            } catch (...) {
                nextCursor.clear();
            }
        }
        std::string cacheVal = packReelListCache(nextCursor, hasMore, emitted, body);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(std::move(body));
        ::utils::markJson(resp);
        resp->addHeader("X-Cache", "MISS");
        resp->addHeader("Cache-Control", "public, max-age=10, stale-while-revalidate=30");
        resp->addHeader("X-Has-More", hasMore ? "true" : "false");
        if (!nextCursor.empty()) {
            resp->addHeader("X-Next-Cursor", nextCursor);
            resp->addHeader("X-Prefetch-Next", nextCursor);
            std::string link = "</api/v1/reels?limit=" + std::to_string(limit) + "&cursor=" + nextCursor;
            if (!merchantId.empty()) link += "&merchant_id=" + drogon::utils::urlEncode(merchantId);
            link += ">; rel=\"next\"";
            resp->addHeader("Link", link);
        }
        resp->addHeader("X-Total-Count", std::to_string(emitted));
        // Wake up the followers that parked on this flight with the very
        // same payload.
        flight.publish(cacheVal);
        ::utils::RedisCache::instance().set(cacheKey, cacheVal, 10);
        ::utils::LruCache::instance().put(cacheKey, std::move(cacheVal), 10);
        (*cbHolder)(resp);
    } catch (const std::exception& e) {
        LOG_ERROR << "reel list failed: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError);
        (*cbHolder)(r);
    }
}
void ReelController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ReelController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    // Per-user creation budget: each create schedules text+video moderation
    // provider calls, so unbounded loops burn provider quota.
    {
        long long hits = 0;
        // Fail closed on a Redis outage (local fallback counter; see
        // ProductController) â€” each create schedules paid moderation calls.
        const bool counted = ::utils::RedisCache::instance().incrWithTtl("reel:create:" + uid, 3600, hits)
                          || ::utils::RedisCache::instance().incrLocalWithTtl("reel:create:" + uid, 3600, hits);
        if (!counted || hits > 20) {
            auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
        }
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) { auto r = ::utils::jsonError("invalid json"); r->setStatusCode(k400BadRequest); cb(r); return; }
    // Declared outside the try so the catch can roll it back: Drogon COMMITS a
    // transaction whose destructor runs without an explicit commit/rollback.
    std::shared_ptr<drogon::orm::Transaction> trx;
    auto commitResponded = std::make_shared<std::atomic<bool>>(false);
    try {
        std::string id = (*j).get("id","").asString();
        if (id.empty()) id = drogon::utils::getUuid();
        if (id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
        // Id charset parity with Product create: ids flow into cache keys,
        // cursors and URLs, so separators/control chars must never be stored.
        for (char c : id) {
            const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
        }
        std::string merchant_id = (*j).get("merchant_id","").asString();
        if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
        if (merchant_id.empty()) merchant_id = uid;
        if (merchant_id != uid) { auto r = ::utils::jsonError("forbidden: merchant mismatch"); r->setStatusCode(k403Forbidden); cb(r); return; }
        std::string title = (*j).get("title","").asString();
        if (title.size() > 200) title = ::utils::truncateUtf8(title, 200);
        std::string desc = (*j).get("description","").asString();
        if (desc.empty()) desc = (*j).get("caption","").asString();
        if (desc.size() > 2000) desc = ::utils::truncateUtf8(desc, 2000);
        std::string cat = (*j).get("category","").asString();
        if (cat.size() > 100) cat = ::utils::truncateUtf8(cat, 100);
        std::string lang = (*j).get("language","ar").asString();
        if (lang.size() > 16) lang = ::utils::truncateUtf8(lang, 16);
        std::string merchant_name = (*j).get("merchant_name","").asString();
        if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
        if (merchant_name.size() > 200) merchant_name = ::utils::truncateUtf8(merchant_name, 200);
        std::string video_uri = (*j).get("video_uri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("videoUri","").asString();
        if (video_uri.empty()) video_uri = (*j).get("video_url","").asString();
        if (!mediaUrlOk(video_uri, false)) { auto r = ::utils::jsonError("invalid video"); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string thumb = (*j).get("thumbnail_uri","").asString();
        if (thumb.empty()) thumb = (*j).get("thumbnailUri","").asString();
        if (!mediaUrlOk(thumb, true)) { auto r = ::utils::jsonError("invalid thumbnail"); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::string audio = (*j).get("audio_uri","").asString();
        if (audio.empty()) audio = (*j).get("audioUri","").asString();
        if (!mediaUrlOk(audio, true)) { auto r = ::utils::jsonError("invalid audio"); r->setStatusCode(k400BadRequest); cb(r); return; }
        std::vector<std::string> moderationFrameUrls;
        if (j->isMember("moderation_frame_urls")) {
            const auto& suppliedFrames = (*j)["moderation_frame_urls"];
            if (!suppliedFrames.isArray() || suppliedFrames.size() > 3) {
                auto r = ::utils::jsonError("invalid_moderation_frames"); r->setStatusCode(k400BadRequest); cb(r); return;
            }
            for (const auto& value : suppliedFrames) {
                if (!value.isString()) {
                    auto r = ::utils::jsonError("invalid_moderation_frame"); r->setStatusCode(k400BadRequest); cb(r); return;
                }
                const std::string frameUrl = value.asString();
                const std::string ext = ::utils::MediaCleanup::extensionOf(frameUrl);
                const bool imageExt = ext == ".jpg" || ext == ".jpeg" || ext == ".png" ||
                                      ext == ".webp" || ext == ".gif";
                if (!imageExt || frameUrl.rfind("https://", 0) != 0 ||
                    !mediaUrlOk(frameUrl, false)) {
                    auto r = ::utils::jsonError("invalid_moderation_frame"); r->setStatusCode(k400BadRequest); cb(r); return;
                }
                if (std::find(moderationFrameUrls.begin(), moderationFrameUrls.end(), frameUrl) == moderationFrameUrls.end())
                    moderationFrameUrls.push_back(frameUrl);
            }
        }
        const std::string videoExt = ::utils::MediaCleanup::extensionOf(video_uri);
        const bool isVideoReel = videoExt == ".mp4" || videoExt == ".mov" || videoExt == ".webm" ||
                                 videoExt == ".mkv" || videoExt == ".m4v" || videoExt == ".3gp";
        const bool permissiveNoKey = ::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY") &&
            ![]() { const char* k = std::getenv("GEMINI_API_KEY"); return k && std::string(k).find_first_not_of(" \t\r\n") != std::string::npos; }();
        if ((!moderationFrameUrls.empty() || (isVideoReel && !permissiveNoKey)) && moderationFrameUrls.size() != 3) {
            auto r = ::utils::jsonError("exactly_three_unique_moderation_frames_required"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        ::utils::JsonBuilder frameArrayB;
        frameArrayB.beginArr();
        for (const auto& frameUrl : moderationFrameUrls) frameArrayB.str(frameUrl);
        frameArrayB.endArr();
        const std::string moderationFramesJson = frameArrayB.take();
        std::string product_id = (*j).get("product_id","").asString();
        if (product_id.empty()) product_id = (*j).get("productId","").asString();
        if (product_id.size() > 128) { auto r = ::utils::jsonError("invalid product_id"); r->setStatusCode(k400BadRequest); cb(r); return; }
        int duration = readBoundedInt(*j, "duration_seconds", 0, 180, 0);
        if (duration < 0) { auto r = ::utils::jsonError("invalid duration_seconds"); r->setStatusCode(k400BadRequest); cb(r); return; }
        int width = readBoundedInt(*j, "width", 0, 8192, 0);
        if (width < 0) { auto r = ::utils::jsonError("invalid width"); r->setStatusCode(k400BadRequest); cb(r); return; }
        int height = readBoundedInt(*j, "height", 0, 8192, 0);
        if (height < 0) { auto r = ::utils::jsonError("invalid height"); r->setStatusCode(k400BadRequest); cb(r); return; }
        const std::string mediaType = (*j).get("media_type","video").asString() == "audio" ? "audio" : "video";
        const std::string mimeType = ::utils::MediaCleanup::mimeForExtension(::utils::MediaCleanup::extensionOf(video_uri));
        const long long fileSize = ::utils::MediaCleanup::fileSizeOf(video_uri);
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto merchant = db->execSqlSync("SELECT name, COALESCE(avatar_uri,'') AS avatar_uri, COALESCE(account_type,'personal') AS account_type FROM merchants WHERE id=$1", merchant_id);
        if (merchant.empty()) { auto r = ::utils::jsonError("merchant not found"); r->setStatusCode(k400BadRequest); cb(r); return; }
        const std::string acctType = merchant[0]["account_type"].isNull() ? "personal" : merchant[0]["account_type"].as<std::string>();
        if (acctType != "professional") { auto r = ::utils::jsonError("professional_mode_required"); r->setStatusCode(k403Forbidden); cb(r); return; }
        merchant_name = merchant[0]["name"].as<std::string>();
        if (merchant_name.size() > 200) merchant_name = ::utils::truncateUtf8(merchant_name, 200);
        const std::string merchant_avatar = merchant[0]["avatar_uri"].as<std::string>();
        // Idempotency: Android retries an outbox item after network loss, so
        // the same owner may POST the same ID after the original insert committed.
        auto respondExisting = [&]() -> bool {
            auto dup = db->execSqlSync(
                "SELECT merchant_id,COALESCE(product_id::text,'') AS product_id,"
                "video_uri,COALESCE(thumbnail_uri,'') AS thumbnail_uri,COALESCE(audio_uri,'') AS audio_uri,"
                "COALESCE(moderation_status,'approved') AS moderation_status,is_visible "
                "FROM reels WHERE id=$1 LIMIT 1", id);
            if (dup.empty()) return false;
            const std::string existingOwner = dup[0]["merchant_id"].isNull()
                ? std::string{} : dup[0]["merchant_id"].as<std::string>();
            if (existingOwner != uid) {
                auto r = ::utils::jsonError("reel_exists"); r->setStatusCode(k409Conflict); cb(r);
                return true;
            }
            const std::string existingStatus = dup[0]["moderation_status"].as<std::string>();
            bool dbVisible = false;
            { bool k=false; const bool v=::utils::parsePgBool(dup[0]["is_visible"],k); dbVisible = k && v; }
            // Public feeds require both approved moderation and visibility.
            const bool existingVisible = dbVisible && existingStatus == "approved";
            ::utils::JsonBuilder out;
            out.beginObj().strField("id", id).strField("message", "already_exists")
               .strField("status", existingVisible ? "published"
                    : (existingStatus == "rejected" ? "rejected"
                       : (existingStatus == "approved" ? "hidden" : "pending_moderation")))
               .strField("moderation_status", existingStatus).boolField("is_visible", existingVisible)
               .strField("product_id", dup[0]["product_id"].as<std::string>())
               .strField("video_uri", dup[0]["video_uri"].as<std::string>())
               .strField("thumbnail_uri", dup[0]["thumbnail_uri"].as<std::string>())
               .strField("audio_uri", dup[0]["audio_uri"].as<std::string>())
               .strField("merchant_id", existingOwner).endObj();
            cb(::utils::jsonResponse(std::move(out)));
            return true;
        };
        if (respondExisting()) return;
        // Sampled frame URLs must refer to unclaimed media assets uploaded by this
        // same owner. A public URL alone is not sufficient authorization.
        if (moderationFrameUrls.size() == 3) {
            for (const auto& frameUrl : moderationFrameUrls) {
                const std::string localFramePath = ::utils::MediaCleanup::localRelativePath(frameUrl);
                const auto ownedFrame = db->execSqlSync(
                    "SELECT 1 FROM media_assets WHERE owner_id=$1 AND deleted_at IS NULL "
                    "AND COALESCE(ref_table,'')='' AND COALESCE(ref_id,'')='' "
                    "AND (($2<>'' AND storage_kind='object' AND public_url=$2) "
                    "OR ($3<>'' AND storage_kind='local' AND local_path=$3)) LIMIT 1",
                    uid, frameUrl, localFramePath);
                if (ownedFrame.empty()) {
                    auto r = ::utils::jsonError("moderation_frame_not_owned_or_already_attached"); r->setStatusCode(k403Forbidden); cb(r); return;
                }
            }
        }
        for (const auto& mediaUrl : {video_uri, thumb, audio}) {
            if (mediaUrl.empty()) continue;
            const std::string localMediaPath = ::utils::MediaCleanup::localRelativePath(mediaUrl);
            const auto ownedMedia = db->execSqlSync(
                "SELECT 1 FROM media_assets WHERE owner_id=$1 AND deleted_at IS NULL "
                "AND COALESCE(ref_table,'')='' AND COALESCE(ref_id,'')='' "
                "AND (($2<>'' AND storage_kind='object' AND public_url=$2) "
                "OR ($3<>'' AND storage_kind='local' AND local_path=$3)) LIMIT 1",
                uid, mediaUrl, localMediaPath);
            if (ownedMedia.empty()) {
                auto r = ::utils::jsonError("media_not_owned_or_already_attached"); r->setStatusCode(k403Forbidden); cb(r); return;
            }
        }
        if (!product_id.empty()) {
            auto prow = db->execSqlSync("SELECT 1 FROM products WHERE id=$1 AND merchant_id=$2 AND is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)", product_id, uid);
            if (prow.empty()) {
                auto r = ::utils::jsonError("product_not_found"); r->setStatusCode(k404NotFound); cb(r); return;
            }
        }
        const bool isVisible = false;
        const std::string publishStatus = "pending_moderation";
        const std::string publishMessage = "submitted_for_moderation";
        const std::string finalDesc = desc;
        const std::string sqlWithProduct =
            "INSERT INTO reels (id,product_id,video_uri,thumbnail_uri,audio_uri,description,title,category,language,"
            "media_type,mime_type,file_size,duration_seconds,width,height,merchant_id,merchant_name,merchant_avatar,moderation_frame_urls,is_visible,moderation_status,moderation_publish_intent) "
            "VALUES ($1,$2::text,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12::bigint,$13,$14,$15,$16,$17,$18,$19::jsonb,$20::boolean,$21,$22::boolean) ON CONFLICT (id) DO NOTHING RETURNING id";
        const std::string sqlWithoutProduct =
            "INSERT INTO reels (id,video_uri,thumbnail_uri,audio_uri,description,title,category,language,"
            "media_type,mime_type,file_size,duration_seconds,width,height,merchant_id,merchant_name,merchant_avatar,moderation_frame_urls,is_visible,moderation_status,moderation_publish_intent) "
            "VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11::bigint,$12,$13,$14,$15,$16,$17,$18::jsonb,$19::boolean,$20,$21::boolean) ON CONFLICT (id) DO NOTHING RETURNING id";
        trx = db->newTransaction();
        if (!trx) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        drogon::orm::Result ins{nullptr};
        const std::string visibleStr = isVisible ? "true" : "false";
        const std::string moderationStatus = isVisible ? "approved" : "pending";
        if (product_id.empty()) {
            ins = trx->execSqlSync(sqlWithoutProduct,
                                   id, video_uri, thumb, audio, finalDesc, title, cat, lang,
                                   mediaType, mimeType, std::to_string(fileSize),
                                   std::to_string(duration), std::to_string(width), std::to_string(height),
                                   merchant_id, merchant_name, merchant_avatar, moderationFramesJson, visibleStr, moderationStatus, "true");
        } else {
            ins = trx->execSqlSync(sqlWithProduct,
                                   id, product_id, video_uri, thumb, audio, finalDesc, title, cat, lang,
                                   mediaType, mimeType, std::to_string(fileSize),
                                   std::to_string(duration), std::to_string(width), std::to_string(height),
                                   merchant_id, merchant_name, merchant_avatar, moderationFramesJson, visibleStr, moderationStatus, "true");
        }
        if (ins.empty()) {
            try { trx->rollback(); } catch (...) {}
            trx.reset();
            if (respondExisting()) return;
            auto r = ::utils::jsonError("reel not created"); r->setStatusCode(k500InternalServerError); cb(r); return;
        }
        const std::string kindRef = "reels";
        {
            // One batched statement pair instead of two per media URL.
            std::vector<std::string> mediaUrls;
            mediaUrls.reserve(3 + moderationFrameUrls.size());
            if (!video_uri.empty()) mediaUrls.push_back(video_uri);
            if (!thumb.empty()) mediaUrls.push_back(thumb);
            if (!audio.empty()) mediaUrls.push_back(audio);
            for (const auto& frameUrl : moderationFrameUrls) mediaUrls.push_back(frameUrl);
            ::utils::MediaCleanup::attachUrls(trx, ::utils::AssetKind::Reel, uid, kindRef, id, mediaUrls);
        }
        // Defer the response until PostgreSQL confirms the commit (same
        // exactly-once guard pattern as product create).
        trx->setCommitCallback([id, title, cat, finalDesc, cb, commitResponded, publishMessage, publishStatus,
                                moderationStatus, isVisible, video_uri, thumb, audio, product_id, merchant_id,
                                merchant_name, merchant_avatar, fileSize, mimeType, mediaType, duration,
                                width, height](bool ok) mutable {
            if (!ok) {
                LOG_ERROR << "reel create commit FAILED, reel " << id << " was NOT saved";
                if (!commitResponded->exchange(true)) {
                    auto r = ::utils::jsonError("commit_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r);
                }
                return;
            }
            // Queue moderation only after PostgreSQL confirms that the row committed.
            scheduleReelModeration(id, title, cat, finalDesc, true);
            // No version bump on create: reel stays hidden until moderation
            // approval bumps the version.
            ::utils::JsonBuilder out;
            out.beginObj().strField("id", id).strField("message", publishMessage)
               .strField("status", publishStatus).strField("moderation_status", moderationStatus)
               .boolField("is_visible", isVisible).strField("video_uri", video_uri)
               .strField("thumbnail_uri", thumb).strField("audio_uri", audio)
               .strField("product_id", product_id).strField("merchant_id", merchant_id)
               .strField("merchant_name", merchant_name).strField("merchant_avatar", merchant_avatar)
               .intField("file_size", static_cast<long long>(fileSize)).strField("mime_type", mimeType)
               .strField("media_type", mediaType).intField("duration_seconds", duration)
               .intField("width", width).intField("height", height).endObj();
            if (!commitResponded->exchange(true)) cb(::utils::jsonResponse(std::move(out)));
            ::utils::LruCache::instance().del("reel:" + id);
            ::utils::RedisCache::instance().del("reel:" + id);
        });
        trx.reset();
        return;
    } catch (const std::exception& e) {
        LOG_ERROR << "reel create failed: " << e.what();
        if (trx) { try { trx->rollback(); } catch (...) {} }
        if (!commitResponded->exchange(true)) {
            auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
        }
    }
}
void ReelController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req, id](auto&& workerCb) {
            this->getOneBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
void ReelController::getOneBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string viewerUid = ::utils::bearerUid(req);
    try {
        const std::string cacheKey = "reel:" + id;
        auto serveDetail = [&](const std::string& body, const char* hitVal) {
            auto r = HttpResponse::newHttpResponse();
            r->setBody(body);
            ::utils::markJson(r);
            r->addHeader("X-Cache", hitVal);
            r->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
            cb(r);
        };
        auto serve404 = [&]() {
            auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r);
        };
        if (auto c = ::utils::LruCache::instance().getShared(cacheKey)) {
            if (*c == "__404__") {
                // Authenticated callers may be the owner previewing a pending
                // reel: fall through to the DB owner check below instead of
                // serving a stranger's cached 404.
                if (viewerUid.empty()) { serve404(); return; }
            } else {
                serveDetail(*c, "HIT");
                return;
            }
        }
        std::string redisBody;
        if (::utils::RedisCache::instance().get(cacheKey, redisBody)) {
            ::utils::LruCache::instance().put(cacheKey, redisBody, 10);
            if (redisBody == "__404__") {
                if (viewerUid.empty()) { serve404(); return; }
            } else {
                serveDetail(redisBody, "HIT-REDIS");
                return;
            }
        }
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        if (!viewerUid.empty()) {
            // Owner preview: pending/rejected own reels are visible to their
            // owner (mirrors product detail). Served uncached so a pending
            // body can never leak into the public "reel:<id>" cache key.
            auto ores = db->execSqlSync(
                std::string(kReelDetailCols) + "WHERE id=$1 AND is_deleted=false", id);
            if (!ores.empty() && !ores[0]["merchant_id"].isNull() &&
                ores[0]["merchant_id"].as<std::string>() == viewerUid &&
                ::utils::callerActive(viewerUid)) {
                std::string body;
                appendReelJson(body, ores[0]);
                auto r = HttpResponse::newHttpResponse();
                r->setBody(std::move(body));
                ::utils::markJson(r);
                r->addHeader("Cache-Control", "private, no-store");
                r->addHeader("X-Cache-Private", "1");
                cb(r); return;
            }
        }
        auto res = db->execSqlSync(
            std::string(kReelDetailCols) + "WHERE id=$1 AND is_deleted=false AND is_visible=true AND COALESCE(moderation_status,'approved')='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned)", id);
        if (res.empty()) {
            ::utils::LruCache::instance().put(cacheKey, "__404__", 5);
            ::utils::RedisCache::instance().set(cacheKey, "__404__", 5);
            serve404();
            return;
        }
        std::string body;
        appendReelJson(body, res[0]);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        ::utils::markJson(resp);
        resp->addHeader("X-Cache", "MISS");
        resp->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
        ::utils::LruCache::instance().put(cacheKey, body, 10);
        ::utils::RedisCache::instance().set(cacheKey, body, 10);
        cb(resp);
    } catch (...) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->removeBlocking(req, std::move(workerCb), id);
        },
        std::move(cb));
}
void ReelController::removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    auto commitResponded = std::make_shared<std::atomic<bool>>(false);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT merchant_id FROM reels WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) {
            auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["merchant_id"].as<std::string>() != uid) {
            auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        // Row + media bookkeeping succeed or fail together (mirrors product
        // delete): two auto-commit statements could desync on failure.
        auto trx = db->newTransaction();
        if (!trx) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        try {
            trx->execSqlSync("UPDATE reels SET is_deleted=true WHERE id=$1", id);
            ::utils::MediaCleanup::markDeletedByRef(trx, "reels", id);
        } catch (...) {
            try { trx->rollback(); } catch (...) {}
            throw;
        }
        // Defer the response/caches until the commit is confirmed (create
        // pattern): reset() commits asynchronously, so answering here
        // reported "deleted" even when PostgreSQL rejected the commit.
        trx->setCommitCallback([id, cb, commitResponded](bool ok) mutable {
            if (!commitResponded->exchange(true)) {
                if (!ok) {
                    LOG_ERROR << "reel delete commit FAILED, reel " << id << " was NOT deleted";
                    auto r = ::utils::jsonError("commit_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r);
                    return;
                }
                ::utils::LruCache::instance().del("reel:" + id);
                ::utils::RedisCache::instance().del("reel:" + id);
                ::utils::LruCache::incrementReelVersion();
                ::utils::JsonBuilder out;
                out.beginObj().strField("message", "deleted").strField("id", id).strField("media_purge", "scheduled").endObj();
                cb(::utils::jsonResponse(std::move(out)));
            }
        });
        trx.reset();  // commit
    } catch (...) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError);
        if (!commitResponded->exchange(true)) cb(r);
    }
}
void ReelController::update(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->updateBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ReelController::updateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    {
        // Content-changing updates re-schedule paid moderation (same
        // rationale as the create budget; 60/h is far above legit edits).
        long long hits = 0;
        const bool counted = ::utils::RedisCache::instance().incrWithTtl("reel:update:" + uid, 3600, hits)
                          || ::utils::RedisCache::instance().incrLocalWithTtl("reel:update:" + uid, 3600, hits);
        if (!counted || hits > 60) {
            auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
        }
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) {
        auto r = ::utils::jsonError("invalid json"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Media fields are immutable via PATCH (replacing video/frames requires
    // a fresh create + moderation cycle). Reject loudly instead of silently
    // ignoring them while answering "updated".
    for (const char* field : {"video_uri", "videoUri", "video_url", "thumbnail_uri", "thumbnailUri",
                              "audio_uri", "audioUri", "product_id", "productId",
                              "moderation_frame_urls", "duration_seconds", "width", "height",
                              "file_size", "language", "media_type", "mime_type"}) {
        if (j->isMember(field)) {
            auto r = ::utils::jsonError("media_fields_not_editable"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
    }
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync(
            "SELECT merchant_id, COALESCE(moderation_status,'approved') AS moderation_status, "
            "COALESCE(title,'') AS title, COALESCE(category,'') AS category, "
            "COALESCE(description,'') AS description, is_visible, moderation_publish_intent "
            "FROM reels WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) {
            auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        if (chk[0]["merchant_id"].as<std::string>() != uid) {
            auto r = ::utils::jsonError("forbidden"); r->setStatusCode(k403Forbidden); cb(r); return;
        }
        const std::string oldTitle = chk[0]["title"].as<std::string>();
        const std::string oldCategory = chk[0]["category"].as<std::string>();
        const std::string oldDescription = chk[0]["description"].as<std::string>();
        const std::string oldModerationStatus = chk[0]["moderation_status"].as<std::string>();
        bool visKnown = false;
        const bool visVal = ::utils::parsePgBool(chk[0]["is_visible"], visKnown);
        const bool oldIsVisible = visKnown && visVal;
        bool intentKnown = false;
        const bool intentVal = ::utils::parsePgBool(chk[0]["moderation_publish_intent"], intentKnown);
        const bool oldPublishIntent = intentKnown ? intentVal : oldIsVisible;
        const bool hasVisibilityField = j->isMember("is_visible") || j->isMember("isVisible");
        bool requestedVisibility = oldPublishIntent;
        if (hasVisibilityField) {
            const auto vv = j->isMember("is_visible") ? (*j)["is_visible"] : (*j)["isVisible"];
            if (vv.isBool()) {
                requestedVisibility = vv.asBool();
            } else if (vv.isString()) {
                const std::string s = vv.asString();
                if (s == "true" || s == "1") requestedVisibility = true;
                else if (s == "false" || s == "0") requestedVisibility = false;
                else { auto r = ::utils::jsonError("invalid is_visible"); r->setStatusCode(k400BadRequest); cb(r); return; }
            } else if (vv.isIntegral()) {
                requestedVisibility = vv.asInt64() != 0;
            } else {
                auto r = ::utils::jsonError("invalid is_visible"); r->setStatusCode(k400BadRequest); cb(r); return;
            }
        }

        std::string nextTitle = oldTitle;
        std::string nextCategory = oldCategory;
        std::string nextDescription = oldDescription;
        std::vector<std::string> sets;
        std::vector<std::string> vals;
        auto pushSet = [&](const std::string& col, const std::string& v, const char* cast = nullptr) {
            std::string ph = "$" + std::to_string(vals.size() + 1);
            if (cast != nullptr && cast[0] != '\0') ph += cast;
            sets.push_back(col + "=" + ph);
            vals.push_back(v);
        };
        if (j->isMember("description") || j->isMember("caption")) {
            std::string desc = j->get("description","").asString();
            if (desc.empty()) desc = j->get("caption","").asString();
            if (desc.size() > 2000) desc = ::utils::truncateUtf8(desc, 2000);
            nextDescription = desc;
            pushSet("description", desc);
        }
        if (j->isMember("title")) {
            std::string t = j->get("title","").asString();
            if (t.size() > 200) t = ::utils::truncateUtf8(t, 200);
            nextTitle = t;
            pushSet("title", t);
        }
        if (j->isMember("category")) {
            std::string c = j->get("category","").asString();
            if (c.size() > 100) c = ::utils::truncateUtf8(c, 100);
            nextCategory = c;
            pushSet("category", c);
        }
        // Any public-content change must pass moderation again. Previously an
        // owner could edit the title, category or caption of an approved reel
        // and retain its approved/visible flags without re-running moderation.
        const bool contentChanged = nextTitle != oldTitle ||
                                    nextCategory != oldCategory ||
                                    nextDescription != oldDescription;
        const bool visibleAfterModeration = hasVisibilityField ? requestedVisibility : oldPublishIntent;
        bool responseVisible = oldIsVisible;
        std::string responseModerationStatus = oldModerationStatus;
        if (contentChanged) {
            // Persist text edits immediately but never leave changed public content
            // visible while the text+frame verdict is still running asynchronously.
            pushSet("is_visible", "false", "::boolean");
            pushSet("moderation_status", "pending");
            sets.push_back("moderation_claimed_at=NULL");
            sets.push_back("moderation_claim_token=NULL");
            pushSet("moderation_publish_intent", visibleAfterModeration ? "true" : "false", "::boolean");
            responseVisible = false;
            responseModerationStatus = "pending";
        } else if (hasVisibilityField) {
            if (requestedVisibility && oldModerationStatus != "approved") {
                auto r = ::utils::jsonError("reel_not_approved"); r->setStatusCode(k403Forbidden); cb(r); return;
            }
            responseVisible = requestedVisibility;
            pushSet("is_visible", requestedVisibility ? "true" : "false", "::boolean");
            pushSet("moderation_publish_intent", requestedVisibility ? "true" : "false", "::boolean");
        }
        if (sets.empty()) {
            ::utils::JsonBuilder out;
            out.beginObj().strField("id", id).strField("message", "updated").endObj();
            cb(::utils::jsonResponse(std::move(out)));
            return;
        }
        std::string setSql;
        for (std::size_t i = 0; i < sets.size(); ++i) {
            if (i) setSql += ",";
            setSql += sets[i];
        }
        const std::size_t n = vals.size();
        const std::string idPh = "$" + std::to_string(n + 1);
        const std::string uidPh = "$" + std::to_string(n + 2);
        const std::string sql = "UPDATE reels SET " + setSql + " WHERE id=" + idPh + " AND merchant_id=" + uidPh + " AND is_deleted=false RETURNING id";
        drogon::orm::Result upd{nullptr};
        const std::string p0 = vals.size() > 0 ? vals[0] : id;
        const std::string p1 = vals.size() > 1 ? vals[1] : id;
        const std::string p2 = vals.size() > 2 ? vals[2] : id;
        const std::string p3 = vals.size() > 3 ? vals[3] : id;
        const std::string p4 = vals.size() > 4 ? vals[4] : id;
        const std::string p5 = vals.size() > 5 ? vals[5] : id;
        switch (n) {
            case 1: upd = db->execSqlSync(sql, p0, id, uid); break;
            case 2: upd = db->execSqlSync(sql, p0, p1, id, uid); break;
            case 3: upd = db->execSqlSync(sql, p0, p1, p2, id, uid); break;
            case 4: upd = db->execSqlSync(sql, p0, p1, p2, p3, id, uid); break;
            case 5: upd = db->execSqlSync(sql, p0, p1, p2, p3, p4, id, uid); break;
            case 6: upd = db->execSqlSync(sql, p0, p1, p2, p3, p4, p5, id, uid); break;
            default: break;
        }
        if (n > 6) {
            auto r = ::utils::jsonError("too many fields"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        if (upd.empty()) {
            auto r = ::utils::jsonError("not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        ::utils::LruCache::instance().del("reel:" + id);
        ::utils::RedisCache::instance().del("reel:" + id);
        ::utils::LruCache::incrementReelVersion();
        ::utils::JsonBuilder out;
        out.beginObj().strField("id", id).strField("message", "updated");
        if (contentChanged) {
            out.strField("moderation_status", responseModerationStatus).boolField("is_visible", responseVisible);
        }
        out.endObj();
        if (contentChanged) {
            scheduleReelModeration(id, nextTitle, nextCategory, nextDescription, visibleAfterModeration);
        }
        cb(::utils::jsonResponse(std::move(out)));
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ReelController::addView(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::readPool(),
        [this, req, id](auto&& workerCb) {
            this->addViewBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
void ReelController::addViewBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid_id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        const std::string pubKey = "reel_pub:" + id;
        auto pubState = ::utils::LruCache::instance().get(pubKey);
        if (!pubState) {
            auto dbCheck = g_db ? g_db : drogon::app().getDbClient();
            if (!dbCheck) {
                auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
            }
            auto exists = dbCheck->execSqlSync(
                "SELECT 1 FROM reels WHERE id=$1 AND is_deleted=false AND is_visible=true AND COALESCE(moderation_status,'approved')='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=reels.merchant_id AND m.is_banned) LIMIT 1",
                id);
            const std::string val = exists.empty() ? "0" : "1";
            ::utils::LruCache::instance().put(pubKey, val, 5);
            pubState = val;
        }
        if (*pubState != "1") {
            auto r = ::utils::jsonError("reel_not_found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        const std::string debounceKey = "view:" + uid + ":" + id;
        const auto recordResult =
            ::utils::RedisCache::instance().recordReelViewIfNew(debounceKey, id, 86400);
        if (recordResult == ::utils::ReelViewRecordResult::Recorded) {
            ::utils::JsonBuilder out;
            out.beginObj().boolField("deduped", false).boolField("queued", true).boolField("durable", true).strField("message", "view_count_queued").endObj();
            cb(::utils::jsonResponse(std::move(out)));
            return;
        }
        if (recordResult == ::utils::ReelViewRecordResult::Duplicate) {
            ::utils::JsonBuilder out;
            out.beginObj().boolField("deduped", true).boolField("queued", false).strField("message", "view_already_counted").endObj();
            cb(::utils::jsonResponse(std::move(out)));
            return;
        }
        if (recordResult == ::utils::ReelViewRecordResult::Indeterminate) {
            // The Redis Lua script may have committed before its reply was lost.
            // Never fall back to a direct SQL increment here: that could count
            // the same view twice. A retry is safe because the dedupe marker and
            // pending increment are created atomically by that script.
            ::utils::JsonBuilder eb;
            eb.beginObj().strField("error", "view_recording_uncertain").boolField("retryable", true).endObj();
            auto r = ::utils::jsonResponse(std::move(eb));
            r->setStatusCode(k503ServiceUnavailable);
            cb(r);
            return;
        }

        // CapacityReached: Redis atomically claimed the per-(user,reel)
        // debounce marker but the durable pending queue is full (20k ids),
        // so this view was NOT queued. The previous direct-SQL increment
        // bypassed the durable batch/sequence path and could count a view
        // that a retry also queues (double-count). Instead: release the
        // claim and answer the same retryable 503 as the Indeterminate
        // path — the client retry re-runs the Lua dedupe, and either queues
        // durably (counted exactly once via the batch flush) or dedupes.
        // Per-(user,reel)/day semantics stay owned by the Redis marker.
        if (recordResult == ::utils::ReelViewRecordResult::CapacityReached) {
            ::utils::RedisCache::instance().del(debounceKey);
            ::utils::JsonBuilder eb;
            eb.beginObj().strField("error", "view_recording_uncertain").boolField("retryable", true).endObj();
            auto r = ::utils::jsonResponse(std::move(eb));
            r->setStatusCode(k503ServiceUnavailable);
            cb(r);
            return;
        }
        {
            ::utils::JsonBuilder eb;
            eb.beginObj().strField("error", "view_counter_unavailable").boolField("retryable", true).endObj();
            auto r = ::utils::jsonResponse(std::move(eb));
            r->setStatusCode(k503ServiceUnavailable);
            cb(r);
            return;
        }
    } catch (...) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
