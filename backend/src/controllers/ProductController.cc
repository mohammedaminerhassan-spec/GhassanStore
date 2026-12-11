#include "ProductController.h"
#include <drogon/drogon.h>
#include "../utils/RequestOffload.h"
#include <algorithm>
#include <cmath>
#include <cctype>
#include <cstdlib>
#include <optional>
#include <string>
#include <vector>
#include <memory>
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/Cache.h"
#include "../utils/MediaCleanup.h"
#include "../utils/ModerationRunner.h"
#include <drogon/utils/Utilities.h>
#include <atomic>
#include "../utils/JwtUtil.h"
#include "../utils/Config.h"
#include "../utils/TextUtil.h"
#include "../services/AiService.h"
#include <fmt/format.h>
#include "../utils/JsonWrite.h"
#include "../utils/RowJson.h"
#include "../utils/JsonIn.h"
#include "../utils/Coalescer.h"
using namespace drogon;
namespace {
std::string escapeLike(const std::string& s) {
    std::string o; o.reserve(s.size());
    for (char c : s) { if (c == '%' || c == '_' || c == '!') o.push_back('!'); o.push_back(c); }
    return o;
}
constexpr size_t kMaxProductImages = 12;
// Maximum number of description bytes carried by a feed card. The product
// detail endpoint returns the complete description.
constexpr size_t kFeedDescriptionBytes = 320;
std::string trimAscii(const std::string& s) {
    size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return {};
    size_t b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}
bool urlCharsOk(const std::string& u) {
    if (u.empty() || u.size() > 2048) return false;
    for (char c : u) {
        if (static_cast<unsigned char>(c) < 0x20) return false;
        if (c == ' ' || c == '"' || c == '\\') return false;
    }
    return true;
}
std::vector<std::string> readImageList(const ::utils::JsonIn& j, size_t cap, bool* hadInvalid = nullptr) {
    std::vector<std::string> out;
    bool invalid = false;
    auto push = [&](const std::string& raw) {
        if (out.size() >= cap) return;
        std::string v = raw;
        if (v.rfind("data:", 0) == 0) { invalid = true; return; }
        if (!urlCharsOk(v)) { invalid = true; return; }
        // Product image fields are public. Apply the common media host,
        // private-route and path-traversal checks used by other public assets.
        if (!::utils::MediaCleanup::isAllowedPublicMediaReference(v, false)) { invalid = true; return; }
        for (const auto& e : out) if (e == v) return;
        out.push_back(std::move(v));
    };
    ::utils::JsonIn arr;
    if (j.isMember("images_uris_list") && j["images_uris_list"].isArray()) arr = j["images_uris_list"];
    else if (j.isMember("images") && j["images"].isArray()) arr = j["images"];
    else if (j.isMember("images_uris") && j["images_uris"].isArray()) arr = j["images_uris"];
    else if (j.isMember("imagesUris") && j["imagesUris"].isArray()) arr = j["imagesUris"];
    if (!arr.isNull()) {
        const std::size_t n = arr.size();
        for (std::size_t k = 0; k < n; ++k) {
            const ::utils::JsonIn it = arr[static_cast<int>(k)];
            if (it.isString()) push(it.asString());
        }
        if (hadInvalid) *hadInvalid = invalid;
        return out;
    }
    std::string csv;
    if (j.isMember("images_uris") && j["images_uris"].isString()) csv = j["images_uris"].asString();
    if (csv.empty() && j.isMember("imagesUris") && j["imagesUris"].isString()) csv = j["imagesUris"].asString();
    size_t i = 0;
    while (i <= csv.size()) {
        const size_t p = csv.find(',', i);
        const std::string part = trimAscii(csv.substr(i, p == std::string::npos ? std::string::npos : p - i));
        if (!part.empty()) push(part);
        if (p == std::string::npos) break;
        i = p + 1;
    }
    if (hadInvalid) *hadInvalid = invalid;
    return out;
}
std::string joinComma(const std::vector<std::string>& v) {
    std::string out;
    for (std::size_t i = 0; i < v.size(); ++i) {
        if (i) out.push_back(',');
        out += v[i];
    }
    return out;
}
std::string toJsonbArrayLiteral(const std::vector<std::string>& v) {
    ::utils::JsonBuilder b;
    b.beginArr();
    for (const auto& s : v) b.str(s);
    b.endArr();
    return b.take();
}

bool singleMediaUrlOk(const std::string& u, bool allowEmpty) {
    if (u.empty()) return allowEmpty;
    if (u.rfind("data:", 0) == 0) return false;
    return ::utils::MediaCleanup::isAllowedPublicMediaReference(u, false);
}

// ---------------------------------------------------------------------------
// Feed query parsing / caching
//
// The list endpoint is by far the hottest read path in the product. Its query
// parameters are parsed in exactly one place so that the event-loop fast path
// and the worker-pool slow path can never disagree about the cache key
// (a disagreement would serve one viewer's page to another).
// ---------------------------------------------------------------------------
struct ListQuery {
    int limit = 20;
    std::string merchantId;
    std::string category;
    std::string search;      // raw, untrimmed
    std::string normSearch;  // trimmed + lowercased (cache key input)
    std::string cursor;
    bool hasCursor = false;
    long long cursorDate = 0;
    std::string cursorId;
    std::string viewerUid;
    bool ownView = false;
    const char* errorCode = nullptr;  // set when the request is malformed
};

std::string viewerUidOf(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}

bool parseListQuery(const HttpRequestPtr& req, ListQuery& q, bool verifyViewer = true) {
    int limit = 20;
    try {
        if (!req->getParameter("limit").empty()) limit = std::stoi(req->getParameter("limit"));
    } catch (...) {}
    q.limit = std::clamp(limit, 1, 40);

    q.merchantId = req->getParameter("merchant_id");
    if (q.merchantId.empty()) q.merchantId = req->getParameter("merchantId");
    if (q.merchantId.size() > 128) { q.errorCode = "invalid_merchant"; return false; }

    q.category = req->getParameter("category");
    if (q.category.size() > 100) { q.errorCode = "invalid_category"; return false; }

    q.search = req->getParameter("search");
    if (q.search.size() > 200) q.search = ::utils::truncateUtf8(q.search, 200);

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

    // Fast path passes verifyViewer=false only when no Authorization header
    // is present (anonymous): ownView is then safely false without paying
    // HMAC verification on the I/O thread. Any credential-bearing request
    // skips the fast path entirely and is verified on a worker.
    q.viewerUid = verifyViewer ? viewerUidOf(req) : std::string{};
    q.ownView = !q.viewerUid.empty() && !q.merchantId.empty() && q.merchantId == q.viewerUid;

    q.normSearch = q.search;
    q.normSearch.erase(0, q.normSearch.find_first_not_of(" \t\n\r"));
    q.normSearch.erase(q.normSearch.find_last_not_of(" \t\n\r") + 1);
    for (auto& c : q.normSearch) c = std::tolower((unsigned char)c);
    return true;
}

std::string listCacheKey(const ListQuery& q) {
    // Length-prefixed fields: category/search are free text that may contain
    // ':', so plain concatenation let distinct queries collide onto one
    // cache entry (merchantId="a", category="b:c" vs merchantId="a:b",
    // category="c"). Each field is framed as <len>:<bytes>.
    std::string rawKey;
    rawKey.reserve(q.merchantId.size() + q.category.size() + q.normSearch.size() + q.cursor.size() + 32);
    auto field = [&rawKey](const std::string& v) {
        rawKey += std::to_string(v.size());
        rawKey.push_back(':');
        rawKey += v;
        rawKey.push_back('|');
    };
    field(q.merchantId);
    field(q.category);
    field(q.normSearch);
    field(q.cursor);
    field(std::to_string(q.limit));
    rawKey += (q.ownView ? ":own" : ":pub");
    return ::utils::LruCache::versionedKey("products", rawKey);
}

// The cached feed value packs the pagination metadata in front of the JSON
// body so that a single cache entry can restore the full response including
// the cursor headers.
std::string packListCache(const std::string& nextCursor, bool hasMore, std::size_t count,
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

// Pagination and cache headers shared by the cache-hit and cache-miss paths.
void applyListHeaders(const HttpResponsePtr& resp, const std::string& cursorOut,
                      const std::string& hasMoreOut, const std::string& totalOut,
                      const char* hitVal, bool isPrivate) {
    // The owner view can contain products that are not yet approved, so it
    // must never be stored in a shared cache (nginx, CDN or the browser).
    resp->addHeader("Cache-Control", isPrivate ? "private, no-store" : "public, max-age=10, stale-while-revalidate=30");
    resp->addHeader("X-Cache", hitVal);
    resp->addHeader("X-Has-More", hasMoreOut);
    if (!cursorOut.empty()) {
        resp->addHeader("X-Next-Cursor", cursorOut);
        resp->addHeader("X-Prefetch-Next", cursorOut);
    }
    if (!totalOut.empty()) resp->addHeader("X-Total-Count", totalOut);
    if (isPrivate) resp->addHeader("X-Cache-Private", "1");
}

HttpResponsePtr listResponseFromCache(const std::string& cached, const char* hitVal, bool isPrivate) {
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
    auto resp = HttpResponse::newHttpResponse();
    resp->setBody(std::string(bodyOut.data(), bodyOut.size()));
    ::utils::markJson(resp);
    applyListHeaders(resp, std::string(cursorOut), std::string(hasMoreOut), std::string(totalOut), hitVal, isPrivate);
    return resp;
}

// Event-loop fast path: answer from the in-process L1 map without touching a
// worker thread. Returns nullopt when the entry is not cached locally.
std::optional<HttpResponsePtr> fastListResponse(const HttpRequestPtr& req) {
    ListQuery q;
    if (!parseListQuery(req, q, false)) return std::nullopt;
    // Credential-bearing requests verify here (bearerUid; JwtUtil's verify
    // cache makes repeats cheap). Owner-scoped views (merchant_id == uid,
    // may include pending products) defer to the worker slow path; every
    // other credentialed request gets the same public payload the worker
    // would serve, and an invalid token degrades to anonymous-public,
    // exactly as the slow path treats it.
    if (!req->getHeader("Authorization").empty()) {
        const std::string uid = ::utils::bearerUid(req);
        if (!uid.empty() && !q.merchantId.empty() && q.merchantId == uid) return std::nullopt;
    }
    const std::string cacheKey = listCacheKey(q);
    auto cached = ::utils::LruCache::instance().getShared(cacheKey);
    if (!cached) {
        // Stale-while-revalidate: a just-expired entry is served instantly
        // (bounded grace); the first request past grace takes the slow
        // path and refreshes the entry for everyone.
        if (auto stale = ::utils::LruCache::instance().getSharedAllowExpired(cacheKey, 30)) {
            return listResponseFromCache(*stale, "STALE", q.ownView);
        }
        return std::nullopt;
    }
    return listResponseFromCache(*cached, "HIT", q.ownView);
}
// Event-loop fast path for a single product: the public body of a product is
// cached under "product:<id>". A cached "__404__" must NOT be served to an
// authenticated caller, because the owner is allowed to see products that are
// still pending moderation.
std::optional<HttpResponsePtr> fastGetOneResponse(const HttpRequestPtr& req, const std::string& id) {
    if (id.empty() || id.size() > 128) return std::nullopt;
    // Any credential defers to the worker path, which verifies the token and
    // applies the owner-preview __404__ skip; anonymous fast path never
    // pays HMAC verification on the I/O thread.
    if (!req->getHeader("Authorization").empty()) return std::nullopt;
    const bool hasAuth = false;
    auto cached = ::utils::LruCache::instance().getShared("product:" + id);
    if (!cached) return std::nullopt;
    if (*cached == "__404__") {
        if (hasAuth) return std::nullopt;
        auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound);
        return r;
    }
    auto resp = HttpResponse::newHttpResponse();
    resp->setBody(*cached);
    ::utils::markJson(resp);
    resp->addHeader("X-Cache", "HIT");
    resp->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
    return resp;
}

void invalidateProductModerationCaches(const std::string& id) {
    try { ::utils::LruCache::instance().del("product:" + id); } catch (...) {}
    try { ::utils::RedisCache::instance().del("product:" + id); } catch (...) {}
    ::utils::LruCache::incrementProductVersion();
}

// Product text and image checks run asynchronously after the write. Public
// media stays hidden until text and every stored image have passed moderation. This task
// only carries media URLs and small text fields; image bytes never enter backend
// memory. The snapshot/hash predicates prevent an older asynchronous result from
// approving content that the merchant edited while the provider was processing.
void scheduleProductVisualModeration(const std::string& id,
                                    const std::string& expectedTitle,
                                    const std::string& expectedDescription,
                                    const std::string& expectedCategory,
                                    int attempt = 0) {
    auto* loop = ::utils::reactorLoop();
    if (!loop) {
        LOG_ERROR << "product-vision: no reactor loop; product remains pending id=" << id;
        return;
    }
    const double delaySeconds = attempt == 0 ? 1.0 : 5.0 * static_cast<double>(attempt);
    loop->runAfter(delaySeconds, [id, expectedTitle, expectedDescription, expectedCategory, attempt, loop]() {
        const bool queued = ::utils::WorkerPools::moderationPool().enqueue(
            [id, expectedTitle, expectedDescription, expectedCategory, attempt, loop]() {
                // Claim lease with fencing token (mirrors reels/migration 44,
                // products gained the token column in migration 53): only
                // the claim holder may publish/reject, and only while its
                // token still matches â€” a 10-minute lease expiry lets a
                // recovery worker take over a stuck job safely.
                bool claimed = false;
                std::string claimToken;
                const auto releaseClaim = [&]() {
                    if (!claimed) return;
                    try {
                        auto releaseDb = g_db ? g_db : drogon::app().getDbClient();
                        if (releaseDb) releaseDb->execSqlSync(
                            "UPDATE products SET moderation_claimed_at=NULL, moderation_claim_token=NULL "
                            "WHERE id=$1 AND is_deleted=false AND moderation_status='pending' "
                            "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                            "AND moderation_claim_token=$5::uuid",
                            id, expectedTitle, expectedDescription, expectedCategory, claimToken);
                    } catch (...) {}
                    claimed = false;
                };
                const auto retryLater = [&]() {
                    releaseClaim();
                    if (attempt < 3)
                        scheduleProductVisualModeration(id, expectedTitle, expectedDescription,
                                                        expectedCategory, attempt + 1);
                };
    try {
                    auto db = g_db ? g_db : drogon::app().getDbClient();
                    const auto vision = g_ai;
                    if (!db || !vision) {
                        // Strictly parsed once at startup by main.cc; parse again
                        // here so a direct call can never enable the permissive
                        // path with a malformed value such as a stray API key.
                        const bool permissive =
                            ::utils::strictEnvBool("MODERATION_PERMISSIVE_WITHOUT_KEY");
                        if (db && !vision && permissive) {
                            // Same permissive policy chat already honours: publish
                            // with an audit log instead of hiding every product
                            // forever when the moderation provider is absent.
    try {
                                const auto claimRows = db->execSqlSync(
                                    "UPDATE products SET moderation_claimed_at=NOW(), moderation_claim_token=gen_random_uuid() "
                                    "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                                    "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                                    "AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes') "
                                    "RETURNING moderation_claim_token::text AS claim_token",
                                    id, expectedTitle, expectedDescription, expectedCategory);
                                if (claimRows.empty()) return;
                                claimed = true;
                                claimToken = claimRows[0]["claim_token"].as<std::string>();
                                const auto digestRows = db->execSqlSync(
                                    "SELECT md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,'')) AS image_digest "
                                    "FROM products WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending'", id);
                                if (!digestRows.empty()) {
                                    const auto changed = db->execSqlSync(
                                        "UPDATE products SET is_visible=true,moderation_status='approved',moderation_claimed_at=NULL,moderation_claim_token=NULL "
                                        "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                                        "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                                        "AND md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,''))=$5 "
                                        "AND moderation_claim_token=$6::uuid RETURNING id",
                                        id, expectedTitle, expectedDescription, expectedCategory,
                                        digestRows[0]["image_digest"].as<std::string>(), claimToken);
                                    if (!changed.empty()) invalidateProductModerationCaches(id);
                                }
                            } catch (...) {}
                            LOG_WARN << "product-vision: published without provider (permissive) id=" << id;
                            return;
                        }
                        LOG_WARN << "product-vision: provider/database unavailable; product remains pending id=" << id
                                 << " attempt=" << (attempt + 1);
                        retryLater();
                        return;
                    }

                    // Claim this job before spending provider quota: if the
                    // claim fails, another attempt/worker owns it (or the
                    // content changed) â€” never moderate the same product twice.
                    {
                        const auto claimRows = db->execSqlSync(
                            "UPDATE products SET moderation_claimed_at=NOW(), moderation_claim_token=gen_random_uuid() "
                            "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                            "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                            "AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes') "
                            "RETURNING moderation_claim_token::text AS claim_token",
                            id, expectedTitle, expectedDescription, expectedCategory);
                        if (claimRows.empty()) return;
                        claimed = true;
                        claimToken = claimRows[0]["claim_token"].as<std::string>();
                    }

                    const auto rows = db->execSqlSync(
                        "SELECT p.title,COALESCE(p.description,'') AS description,"
                        "COALESCE(p.category,'') AS category,"
                        "md5(COALESCE(p.logo_uri,'') || '|' || COALESCE(p.images_uris_json::text,'') || '|' || COALESCE(p.images_uris,'') || '|' || COALESCE(p.barcode_image_uri,'') || '|' || COALESCE(p.reels_uri,'')) AS image_digest,"
                        "COALESCE(p.reels_uri,'') AS reels_uri,"
                        "v.url "
                        "FROM products p LEFT JOIN LATERAL ("
                        " SELECT NULLIF(p.logo_uri,'') AS url "
                        " UNION ALL "
                        " SELECT NULLIF(p.barcode_image_uri,'') AS url "
                        " UNION ALL "
                        " SELECT NULLIF(img.url,'') AS url FROM jsonb_array_elements_text("
                        "   CASE WHEN jsonb_typeof(p.images_uris_json)='array' THEN "
                        "     CASE WHEN jsonb_array_length(p.images_uris_json)>0 THEN p.images_uris_json "
                        "          ELSE to_jsonb(string_to_array(COALESCE(p.images_uris,''), ',')) END "
                        "   ELSE to_jsonb(string_to_array(COALESCE(p.images_uris,''), ',')) END) AS img(url)"
                        ") v ON true "
                        "WHERE p.id=$1 AND p.is_deleted=false AND p.is_visible=false "
                        "AND p.moderation_status='pending' AND p.title=$2 "
                        "AND COALESCE(p.description,'')=$3 AND COALESCE(p.category,'')=$4",
                        id, expectedTitle, expectedDescription, expectedCategory);
                    if (rows.empty()) { releaseClaim(); return; }

                    // Text classification also runs off the request path. The specialized
                    // safeguard model returns only a policy verdict; it does not rewrite copy.
                    const auto textResult = vision->moderate(
                        expectedTitle, expectedCategory, expectedDescription, "ar", 6L);
                    if (textResult.providerFailed) {
                        LOG_WARN << "product-moderation: text provider failed; product remains pending id=" << id
                                 << " attempt=" << (attempt + 1);
                        retryLater();
                        return;
                    }
                    const std::string imageDigestAtCheck = rows[0]["image_digest"].as<std::string>();
                    if (!textResult.isSafe) {
                        const auto rejected = db->execSqlSync(
                            "UPDATE products SET is_visible=false,moderation_status='rejected',moderation_claimed_at=NULL,moderation_claim_token=NULL "
                            "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                            "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                            "AND md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,''))=$5 "
                            "AND moderation_claim_token=$6::uuid RETURNING id",
                            id, expectedTitle, expectedDescription, expectedCategory, imageDigestAtCheck, claimToken);
                        if (!rejected.empty()) {
                            invalidateProductModerationCaches(id);
                            LOG_WARN << "product-moderation: text rejected id=" << id;
                        }
                        return;
                    }

                    std::string imageDigest;
                    std::vector<std::string> imageUrls;
                    bool invalidUrl = false;
                    auto appendPublicUrl = [&](std::string url) {
                        const auto first = url.find_first_not_of(" \t\r\n");
                        if (first == std::string::npos) return;
                        const auto last = url.find_last_not_of(" \t\r\n");
                        url = url.substr(first, last - first + 1);
                        if (url.empty() || url == "default_logo") return;

                        if (url.front() == '/') {
                            std::string base = ::utils::MediaCleanup::publicBaseUrl();
                            while (!base.empty() && base.back() == '/') base.pop_back();
                            if (base.rfind("https://", 0) == 0 || base.rfind("http://", 0) == 0) {
                                url = base + url;
                            } else {
                                // No resolvable public base: a vision provider
                                // cannot fetch a local /uploads path, so this
                                // URL can never be inspected. Fail closed
                                // (invalidUrl) instead of silently dropping it
                                // and publishing uninspected images on a
                                // text-only verdict.
                                invalidUrl = true;
                                return;
                            }
                        }
                        if (url.size() > 2048 || url.rfind("https://", 0) != 0 ||
                            !::utils::MediaCleanup::isAllowedPublicMediaUrl(url, false)) {
                            invalidUrl = true;
                            return;
                        }
                        if (std::find(imageUrls.begin(), imageUrls.end(), url) == imageUrls.end())
                            imageUrls.push_back(std::move(url));
                    };

                    for (const auto& row : rows) {
                        if (imageDigest.empty()) imageDigest = row["image_digest"].as<std::string>();
                        if (!row["url"].isNull()) {
                            const std::string rawUrl = row["url"].as<std::string>();
                            appendPublicUrl(rawUrl);
                        }
                    }
                    // With no inspectable media (or none at all), a successful
                    // text verdict is enough. A truly invalid URL still blocks.
                    if (invalidUrl || imageUrls.size() > 14 || imageDigest.empty()) {
                        if (attempt >= 3) {
                            // Terminal: an invalid/oversized media set will never
                            // pass by retrying; reject instead of being
                            // re-queued by the recovery sweep forever.
                            try {
                                const auto rejected = db->execSqlSync(
                                    "UPDATE products SET is_visible=false,moderation_status='rejected',moderation_claimed_at=NULL,moderation_claim_token=NULL "
                                    "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                                    "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                                    "AND md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,''))=$5 "
                                    "AND moderation_claim_token=$6::uuid RETURNING id",
                                    id, expectedTitle, expectedDescription, expectedCategory, imageDigestAtCheck, claimToken);
                                if (!rejected.empty()) invalidateProductModerationCaches(id);
                            } catch (...) {}
                            LOG_WARN << "product-vision: invalid media set after retries; rejected id=" << id;
                        } else {
                            LOG_WARN << "product-vision: invalid/empty media set; product remains pending id=" << id;
                        }
                        releaseClaim();
                        return;
                    }

                    bool allSafe = true;
                    std::string unsafeReason;
                    for (std::size_t start = 0; start < imageUrls.size(); start += 3) {
                        const std::size_t end = std::min(imageUrls.size(), start + 3);
                        const std::vector<std::string> batch(
                            imageUrls.begin() + static_cast<std::ptrdiff_t>(start),
                            imageUrls.begin() + static_cast<std::ptrdiff_t>(end));
                        const auto result = vision->moderateImages(
                            batch, expectedTitle, expectedCategory, expectedDescription, "ar", 8L);
                        if (result.providerFailed) {
                            LOG_WARN << "product-vision: provider failed; product remains pending id=" << id
                                     << " attempt=" << (attempt + 1);
                            retryLater();
                            return;
                        }
                        allSafe = allSafe && result.isSafe;
                        if (!result.isSafe && unsafeReason.empty())
                            unsafeReason = result.reason.empty() ? "visual_content_policy_violation" : result.reason;
                        // First unsafe batch decides the verdict: remaining
                        // batches would only burn provider quota and latency.
                        if (!allSafe) break;
                    }

                    // reels_uri is published media too and was previously
                    // never inspected: moderate the actual video (local
                    // paths and allowed https URLs are handled inside
                    // AiService) before approval. Provider failure leaves
                    // the product pending for the recovery sweep.
                    if (allSafe && !rows.empty() && !rows[0]["reels_uri"].isNull()) {
                        const std::string reelsUri = rows[0]["reels_uri"].as<std::string>();
                        if (!reelsUri.empty()) {
                            const auto videoResult = vision->moderateVideo(
                                reelsUri, expectedTitle, expectedCategory, expectedDescription, "ar", 60L);
                            if (videoResult.providerFailed) {
                                if (videoResult.reason == "video_too_large_for_moderation") {
                                    // Oversized video cannot be inspected
                                    // inline: fail closed terminally rather
                                    // than publishing uninspected media.
                                    allSafe = false;
                                    unsafeReason = videoResult.reason;
                                } else {
                                    LOG_WARN << "product-vision: reels video provider failed; product remains pending id=" << id
                                             << " attempt=" << (attempt + 1);
                                    retryLater();
                                    return;
                                }
                            } else if (!videoResult.isSafe) {
                                allSafe = false;
                                unsafeReason = videoResult.reason.empty() ? "visual_content_policy_violation" : videoResult.reason;
                            }
                        }
                    }

                    const char* updateSql = allSafe
                        ? "UPDATE products SET is_visible=true,moderation_status='approved',moderation_claimed_at=NULL,moderation_claim_token=NULL "
                          "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                          "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                          "AND md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,''))=$5 "
                          "AND moderation_claim_token=$6::uuid RETURNING id"
                        : "UPDATE products SET is_visible=false,moderation_status='rejected',moderation_claimed_at=NULL,moderation_claim_token=NULL "
                          "WHERE id=$1 AND is_deleted=false AND is_visible=false AND moderation_status='pending' "
                          "AND title=$2 AND COALESCE(description,'')=$3 AND COALESCE(category,'')=$4 "
                          "AND md5(COALESCE(logo_uri,'') || '|' || COALESCE(images_uris_json::text,'') || '|' || COALESCE(images_uris,'') || '|' || COALESCE(barcode_image_uri,'') || '|' || COALESCE(reels_uri,''))=$5 "
                          "AND moderation_claim_token=$6::uuid RETURNING id";
                    const auto changed = db->execSqlSync(
                        updateSql, id, expectedTitle, expectedDescription, expectedCategory, imageDigest, claimToken);
                    if (changed.empty()) {
                        // The content changed during moderation or an admin made
                        // a decision. Do not overwrite the newer state.
                        return;
                    }
                    invalidateProductModerationCaches(id);
                    if (allSafe) {
                        LOG_INFO << "product-vision: all images passed; product published id=" << id;
                    } else {
                        LOG_WARN << "product-vision: image rejected id=" << id << " reason=" << unsafeReason;
                    }
                } catch (const std::exception& e) {
                    LOG_WARN << "product-vision: check failed; product remains pending id=" << id
                             << " attempt=" << (attempt + 1) << " error=" << e.what();
                    retryLater();
                } catch (...) {
                    LOG_WARN << "product-vision: unknown failure; product remains pending id=" << id;
                    retryLater();
                }
            });
        if (!queued) {
            LOG_WARN << "product-vision: moderation pool saturated; product remains pending id=" << id
                     << " attempt=" << (attempt + 1);
            if (attempt < 3) {
                loop->runAfter(5.0 * static_cast<double>(attempt + 1),
                    [id, expectedTitle, expectedDescription, expectedCategory, attempt]() {
                        scheduleProductVisualModeration(id, expectedTitle, expectedDescription,
                                                        expectedCategory, attempt + 1);
                    });
            }
        }
    });
}

}
// Recover a bounded batch of interrupted product moderation jobs. The
// 2-minute age guard keeps the sweep from duplicating the initial in-memory
// schedule (which finishes its retries within ~2 minutes); the scheduler
// itself claims each job with a fencing token (migration 53), so recovery
// only SELECTs candidates â€” the same shape as reel recovery.
void ProductController::recoverPendingModeration() {
    if (!::utils::WorkerPools::analyticsPool().enqueue([] {
        try {
            auto db = g_db ? g_db : drogon::app().getDbClient();
            if (!db) {
                LOG_WARN << "product-moderation recovery skipped: database unavailable";
                return;
            }
            const auto rows = db->execSqlSync(
                "SELECT id, COALESCE(title,'') AS title,"
                "COALESCE(description,'') AS description,"
                "COALESCE(category,'') AS category FROM products"
                "  WHERE is_deleted=false AND is_visible=false AND moderation_status='pending'"
                "  AND created_at < NOW() - INTERVAL '2 minutes'"
                "  AND (moderation_claimed_at IS NULL OR moderation_claimed_at < NOW() - INTERVAL '10 minutes')"
                "  ORDER BY created_at ASC LIMIT 200");
            for (const auto& row : rows) {
                scheduleProductVisualModeration(row["id"].as<std::string>(),
                    row["title"].as<std::string>(), row["description"].as<std::string>(),
                    row["category"].as<std::string>());
            }
            if (!rows.empty()) LOG_INFO << "product-moderation recovery queued " << rows.size()
                                        << " pending products (batch limit 200)";
        } catch (const std::exception& e) {
            LOG_WARN << "product-moderation recovery failed: " << e.what();
        } catch (...) {
            LOG_WARN << "product-moderation recovery failed: unknown error";
        }
    })) {
        LOG_WARN << "product-moderation recovery skipped: analytics pool saturated";
    }
}

void ProductController::list(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // Fast path first: a feed page that is already in the in-process L1 map is
    // answered straight from the I/O thread. Only a genuine cache miss pays
    // for a worker-pool slot.
    ::utils::serveFastOrOffload(
        [req]() -> std::optional<HttpResponsePtr> { return fastListResponse(req); },
        [this, req](std::function<void(const HttpResponsePtr&)>&& inner) {
            ::utils::offloadCallback(::utils::WorkerPools::readPool(),
                [this, req](auto&& workerCb) {
                    this->listBlocking(req, std::move(workerCb));
                },
                std::move(inner), ::utils::Governor::Class::Light);
        },
        std::move(cb));
}
void ProductController::listBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    ListQuery q;
    if (!parseListQuery(req, q)) {
        auto r = ::utils::jsonError(q.errorCode ? q.errorCode : "invalid_request");
        r->setStatusCode(k400BadRequest); cb(r); return;
    }
    const int limit = q.limit;
    // Banned-owner gate: ownView drops every public visibility condition
    // (approved/visible/not-banned-merchant). A banned merchant must not
    // keep the privileged view — degrade to the public conditions instead
    // of serving pending/rejected rows. callerActive fail-closed also
    // covers a deleted/unknown viewer row.
    if (q.ownView && !::utils::callerActive(q.viewerUid)) {
        q.ownView = false;
        q.viewerUid.clear();
    }
    const bool ownView = q.ownView;
    const std::string visibilityCond = ownView ? std::string() : " AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned)";
    const std::string& merchantId = q.merchantId;
    const std::string& category = q.category;
    const std::string& search = q.search;
    const bool hasCursor = q.hasCursor;
    const long long cursorDate = q.cursorDate;
    const std::string& cursorId = q.cursorId;
    const int fetchLimit = std::min(limit + 1, 101);
    const std::string cacheKey = listCacheKey(q);
    // Re-check L1 inside the worker: another thread may have filled it while
    // this request was queued.
    if (auto cached = ::utils::LruCache::instance().getShared(cacheKey)) {
        cb(listResponseFromCache(*cached, "HIT", ownView));
        return;
    }
    std::string redisVal;
    if (::utils::RedisCache::instance().get(cacheKey, redisVal)) {
        // Build the response before moving the value into the L1 map: the
        // value is tens of kilobytes and the const-ref overload of put()
        // copies it.
        auto resp = listResponseFromCache(redisVal, "HIT-REDIS", ownView);
        ::utils::LruCache::instance().put(cacheKey, std::move(redisVal), 10);
        cb(resp);
        return;
    }
    // Coalesce identical concurrent work. Two hundred users opening the app
    // at the same time all ask for the same feed page; without this the
    // backend runs two hundred identical queries and holds two hundred
    // identical payloads in memory at the same time. With it, one query
    // runs and the other 199 requests are answered from that single result.
    auto cbHolder = std::make_shared<std::function<void(const HttpResponsePtr&)>>(std::move(cb));
    auto isLeader = std::make_shared<std::atomic<bool>>(false);
    auto sink = [cbHolder, ownView, isLeader](const std::string& payload, bool ok) {
        if (isLeader->load(std::memory_order_acquire))
            return;  // the leader answers by itself
        HttpResponsePtr resp;
        if (ok && !payload.empty()) {
            resp = listResponseFromCache(payload, "HIT-COALESCED", ownView);
        } else {
            resp = ::utils::jsonError("internal");
            resp->setStatusCode(k500InternalServerError);
        }
        (*cbHolder)(resp);
    };
    const auto joined = ::utils::Coalescer::join(cacheKey, sink);
    if (joined.role == ::utils::Coalescer::Role::Ready) {
        if (!joined.ok || joined.payload.empty()) {
            (*cbHolder)(::utils::makeError("internal", k500InternalServerError));
            return;
        }
        // The flight had already finished: serve its result instead of
        // starting a second query.
        auto resp = listResponseFromCache(joined.payload, "HIT-COALESCED", ownView);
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
        // The leader publishes the result through the sink.
        return;
    }
    isLeader->store(true, std::memory_order_release);
    ::utils::FlightGuard flight(cacheKey, true);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("database_unavailable"); r->setStatusCode(k503ServiceUnavailable); (*cbHolder)(r); return; }
        drogon::orm::Result res{nullptr};
        std::string cond = "FROM products WHERE is_deleted=false" + visibilityCond;
        std::vector<std::string> args;
        const int argBase = hasCursor ? 3 : 1;
        if (!merchantId.empty()) { cond += " AND merchant_id=$" + std::to_string(args.size() + argBase); args.push_back(merchantId); }
        if (!category.empty()) { cond += " AND category=$" + std::to_string(args.size() + argBase); args.push_back(category); }
        bool useFts = false;
        if (!search.empty()) {
            std::string trimmed = search;
            trimmed.erase(0, trimmed.find_first_not_of(" \t\n\r"));
            const auto last = trimmed.find_last_not_of(" \t\n\r");
            if (last != std::string::npos) trimmed.erase(last + 1);
            else trimmed.clear();
            if (trimmed.size() >= 2) {
                const std::string ph = std::to_string(args.size() + argBase);
                cond += " AND search_vector @@ plainto_tsquery('simple', $" + ph + ")";
                args.push_back(trimmed);
                useFts = true;
            } else if (!trimmed.empty()) {
                std::string pat = "%" + escapeLike(trimmed) + "%";
                const std::string ph = std::to_string(args.size() + argBase);
                cond += " AND (title ILIKE $" + ph + " ESCAPE '!' OR description ILIKE $" + ph + " ESCAPE '!')";
                args.push_back(pat);
            }
        }
        const std::string cols = "SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,COALESCE(images_uris_json,'[]'::jsonb) AS images_uris_json,reels_uri,merchant_id,merchant_name,merchant_phone,likes,rating,date_added,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number,barcode_value,barcode_image_uri,barcode_type,created_at,COALESCE(is_visible,true) AS is_visible,COALESCE(moderation_status,'approved') AS moderation_status ";
        const std::string boundary = hasCursor ? " AND (date_added < $1 OR (date_added = $1 AND id < $2))" : "";
        // LIMIT is a bound parameter (stable SQL text); its placeholder index
        // follows the condition args (argBase = 3 with cursor, else 1).
        const long long fetchLimitParam = static_cast<long long>(fetchLimit);
        auto execWithArgs = [&](const std::string& fullCond, const std::vector<std::string>& a) {
            const std::string tail = boundary + " ORDER BY date_added DESC,id DESC LIMIT $" +
                                     std::to_string(argBase + a.size());
            if (hasCursor) {
                if (a.empty()) return db->execSqlSync(cols + fullCond + tail, cursorDate, cursorId, fetchLimitParam);
                if (a.size() == 1) return db->execSqlSync(cols + fullCond + tail, cursorDate, cursorId, a[0], fetchLimitParam);
                if (a.size() == 2) return db->execSqlSync(cols + fullCond + tail, cursorDate, cursorId, a[0], a[1], fetchLimitParam);
                return db->execSqlSync(cols + fullCond + tail, cursorDate, cursorId, a[0], a[1], a[2], fetchLimitParam);
            } else {
                if (a.empty()) return db->execSqlSync(cols + fullCond + tail, fetchLimitParam);
                if (a.size() == 1) return db->execSqlSync(cols + fullCond + tail, a[0], fetchLimitParam);
                if (a.size() == 2) return db->execSqlSync(cols + fullCond + tail, a[0], a[1], fetchLimitParam);
                return db->execSqlSync(cols + fullCond + tail, a[0], a[1], a[2], fetchLimitParam);
            }
        };
        res = execWithArgs(cond, args);
        if (useFts && res.empty() && trimAscii(search).size() >= 3) {
    try {
                std::string likeCond = "FROM products WHERE is_deleted=false" + visibilityCond;
                std::vector<std::string> likeArgs;
                if (!merchantId.empty()) { likeCond += " AND merchant_id=$" + std::to_string(likeArgs.size() + argBase); likeArgs.push_back(merchantId); }
                if (!category.empty()) { likeCond += " AND category=$" + std::to_string(likeArgs.size() + argBase); likeArgs.push_back(category); }
                // Same normalized query as the cache key/FTS branch, otherwise
                // " a" and "a" share a cache entry but return different rows.
                const std::string pat = "%" + escapeLike(trimAscii(search)) + "%";
                const std::string ph = std::to_string(likeArgs.size() + argBase);
                likeCond += " AND (title ILIKE $" + ph + " ESCAPE '!' OR description ILIKE $" + ph + " ESCAPE '!')"; 
                likeArgs.push_back(pat);
                res = execWithArgs(likeCond, likeArgs);
            } catch (const std::exception& e) {
                // Propagate: swallowing here turned a DB failure into a
                // successful-looking empty page (and cached it).
                LOG_ERROR << "Product list FTS fallback failed: " << e.what();
                throw;
            }
        }
        // The page is written straight into the output buffer. The old code
        // copied every column of every row into a jsoncpp tree (about 4500
        // nodes for a 50 item page, each with its own string copy) and then
        // serialised that tree a second time with a tree writer. Writing
        // from the row directly removes the tree and roughly an order of
        // magnitude of CPU per feed page.
        const std::size_t rowCount = std::min<std::size_t>(res.size(), static_cast<std::size_t>(limit));
        std::string body;
        body.reserve(rowCount * 900 + 64);
        std::size_t emitted = 0;
        {
            ::utils::RowJson j(body);
            j.beginArray();
            for (std::size_t i = 0; i < rowCount; ++i) {
                const auto &row = res[i];
                if (row["id"].isNull()) continue;
                j.nextItem();
                j.beginObject();
                j.strField("id", row, "id");
                j.strField("title", row, "title");
                {
                    // Write directly from the database-owned string view.
                    // Avoid a per-row description copy plus a second substring
                    // allocation when building the hot public feed response.
                    const bool descTruncated =
                        j.strFieldTruncated("description", row, "description", kFeedDescriptionBytes);
                    j.boolField("description_truncated", descTruncated);
                }
                j.numField("price", row, "price", 0);
                j.strField("currency", row, "currency", "MAD");
                j.strField("category", row, "category");
                j.intField("quantity", row, "quantity", 0);
                j.strField("logo_uri", row, "logo_uri");
                j.strField("images_uris", row, "images_uris");
                // The detail endpoint already exposes this array; the feed used
                // to omit it, so JSON-based clients rendered items without images.
                j.rawJsonField("images_uris_json", row, "images_uris_json", "[]");
                j.strField("reels_uri", row, "reels_uri");
                j.strField("merchant_id", row, "merchant_id");
                j.strField("merchant_name", row, "merchant_name");
                j.strField("merchant_phone", row, "merchant_phone");
                j.intField("likes", row, "likes", 0);
                j.numField("rating", row, "rating", 0.0);
                j.numField("latitude", row, "latitude", 0.0);
                j.numField("longitude", row, "longitude", 0.0);
                j.strField("address", row, "address");
                j.strField("commercial_zone", row, "commercial_zone");
                j.strField("facebook_link", row, "facebook_link");
                j.strField("instagram_link", row, "instagram_link");
                j.strField("whatsapp_number", row, "whatsapp_number");
                j.strField("barcode_value", row, "barcode_value");
                j.strField("barcode_image_uri", row, "barcode_image_uri");
                j.strField("barcode_type", row, "barcode_type");
                j.optI64Field("date_added", row, "date_added");
                j.optStrField("created_at", row, "created_at");
                // The public query is already restricted to approved/visible
                // products; emit the state for every response so Android can
                // validate the local cache instead of assuming missing means approved.
                j.strField("moderation_status", row, "moderation_status", "approved");
                bool productVisible = true;
    try { productVisible = row["is_visible"].as<bool>(); } catch (...) {}
                j.boolField("is_visible", productVisible);
                j.endObject();
                ++emitted;
            }
            j.endArray();
        }
        const bool hasMore = res.size() > static_cast<std::size_t>(limit);
        std::string nextCursor;
        if (hasMore && emitted > 0) {
            try {
                const auto &last = res[static_cast<std::size_t>(limit - 1)];
                const auto lastDate = last["date_added"].as<long long>();
                const auto lastId = last["id"].as<std::string>();
                nextCursor = ::utils::JwtUtil::base64UrlEncode(fmt::format("{}:{}", lastDate, lastId));
            } catch (...) {
                nextCursor.clear();
            }
        }
        // The response body is the page itself, so it is moved into the
        // response instead of being copied out of the cache value. The cache
        // value keeps its own copy for the shared tier and the in-process
        // tier, so the body is copied exactly once here.
        std::string cacheVal = packListCache(nextCursor, hasMore, emitted, body);
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(std::move(body));
        ::utils::markJson(resp);
        applyListHeaders(resp, nextCursor, hasMore ? "true" : "false", std::to_string(emitted),
                          "MISS", ownView);
        // Wake up the followers that parked on this flight with the very
        // same payload.
        flight.publish(cacheVal);
        // Publish to the shared tier first (it needs an intact copy), then move
        // the payload into the in-process tier so the feed body - by far the
        // largest object the process handles - is not copied a second time.
        ::utils::RedisCache::instance().set(cacheKey, cacheVal, 10);
        ::utils::LruCache::instance().put(cacheKey, std::move(cacheVal), 10);
        (*cbHolder)(resp);
    } catch (const std::exception& e) {
        LOG_ERROR << "Product list error: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError);
        (*cbHolder)(r);
    }
}
void ProductController::create(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    // H-2 order: Governor ticket at handler entry, then (in the worker)
    // Content-Length pre-check, bearerUid, and only then body parse.
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!admission.admitted()) {
        auto r = ::utils::makeError("overloaded", k503ServiceUnavailable);
        r->addHeader("Retry-After", ::utils::retryAfterFor(admission.cls()));
        cb(r);
        return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req](auto&& workerCb) {
            this->createBlocking(req, std::move(workerCb));
        },
        std::move(cb), std::move(admission));
}
void ProductController::createBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!g_jwt) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
    if (::utils::requestBodyTooLarge(req)) { auto r = ::utils::jsonError("payload_too_large"); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    // Per-user creation budget: each create schedules provider moderation
    // (text + image calls), so unbounded loops burn provider quota.
    {
        long long hits = 0;
        // Fail closed on a Redis outage: fall back to the bounded in-process
        // counter instead of silently disabling the budget (each create
        // schedules paid provider moderation).
        const bool counted = ::utils::RedisCache::instance().incrWithTtl("product:create:" + uid, 3600, hits)
                          || ::utils::RedisCache::instance().incrLocalWithTtl("product:create:" + uid, 3600, hits);
        if (!counted || hits > 20) {
            auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
        }
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) { auto r = ::utils::jsonError("invalid json"); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string id = (*j).get("id","").asString();
    if (id.empty()) id = drogon::utils::getUuid();
    if (id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    for (char c : id) {
        const bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
        if (!ok) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    }
    std::string title = (*j).get("title","").asString();
    if (title.empty() || title.size() > 200) { auto r = ::utils::jsonError("invalid title"); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string category = trimAscii((*j).get("category","").asString());
    if (category.empty() || category.size() > 100) { auto r = ::utils::jsonError("invalid category"); r->setStatusCode(k400BadRequest); cb(r); return; }
    double price = (*j).get("price",0).asDouble();
    if (!std::isfinite(price) || price < 0 || price > 1000000) { auto r = ::utils::jsonError("invalid price"); r->setStatusCode(k400BadRequest); cb(r); return; }
    const long long priceCents = std::llround(price * 100.0);
    const std::string priceStr = ::utils::centsToStr(priceCents);
    std::string currency = (*j).get("currency","MAD").asString();
    if (currency.size() > 8) currency = ::utils::truncateUtf8(currency, 8);
    for (auto& c : currency) c = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
    if (currency.empty()) currency = "MAD";
    std::string merchant_id = (*j).get("merchant_id","").asString();
    if (merchant_id.empty()) merchant_id = (*j).get("merchantId","").asString();
    if (merchant_id.empty()) merchant_id = uid;
    if (merchant_id != uid) { auto r = ::utils::jsonError("forbidden: merchant mismatch"); r->setStatusCode(k403Forbidden); cb(r); return; }
    std::string merchant_name = (*j).get("merchant_name","").asString();
    if (merchant_name.empty()) merchant_name = (*j).get("merchantName","").asString();
    if (merchant_name.empty()) merchant_name = merchant_id;
    std::string description = (*j).get("description","").asString();
    if (description.size() > 5000) description = ::utils::truncateUtf8(description, 5000);
    std::string logo_uri = trimAscii((*j).get("logo_uri","").asString());
    if (logo_uri.empty()) logo_uri = trimAscii((*j).get("logoUri","").asString());
    if (!singleMediaUrlOk(logo_uri, true)) { auto r = ::utils::jsonError("invalid logo_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
    bool imagesInvalid = false;
    const std::vector<std::string> imageList = readImageList(*j, kMaxProductImages, &imagesInvalid);
    if (imagesInvalid) { auto r = ::utils::jsonError("invalid images"); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string images_uris = joinComma(imageList);
    std::string images_uris_json = toJsonbArrayLiteral(imageList);
    std::string reels_uri = trimAscii((*j).get("reels_uri","").asString());
    if (reels_uri.empty()) reels_uri = trimAscii((*j).get("reelsUri","").asString());
    if (!singleMediaUrlOk(reels_uri, true)) { auto r = ::utils::jsonError("invalid reels_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
    bool quantityOk = true; int quantity = ::utils::asIntStrict((*j)["quantity"], 0, -1000000000, 1000000000, quantityOk);
    if (!quantityOk || quantity < 0 || quantity > 100000000) { auto r = ::utils::jsonError("invalid quantity"); r->setStatusCode(k400BadRequest); cb(r); return; }
    double latitude = (*j).get("latitude", 0).asDouble();
    double longitude = (*j).get("longitude", 0).asDouble();
    std::string address = (*j).get("address","").asString();
    std::string commercial_zone = (*j).get("commercial_zone","").asString();
    if (commercial_zone.empty()) commercial_zone = (*j).get("commercialZone","").asString();
    std::string facebook_link = (*j).get("facebook_link","").asString();
    if (facebook_link.empty()) facebook_link = (*j).get("facebookLink","").asString();
    std::string instagram_link = (*j).get("instagram_link","").asString();
    if (instagram_link.empty()) instagram_link = (*j).get("instagramLink","").asString();
    std::string whatsapp_number = (*j).get("whatsapp_number","").asString();
    if (whatsapp_number.empty()) whatsapp_number = (*j).get("whatsappNumber","").asString();
    if (address.size() > 500) address = ::utils::truncateUtf8(address, 500);
    std::string barcode_value = (*j).get("barcode_value","").asString();
    if (barcode_value.empty()) barcode_value = (*j).get("barcodeValue","").asString();
    std::string barcode_image_uri = trimAscii((*j).get("barcode_image_uri","").asString());
    if (barcode_image_uri.empty()) barcode_image_uri = trimAscii((*j).get("barcodeImageUri","").asString());
    if (!singleMediaUrlOk(barcode_image_uri, true)) { auto r = ::utils::jsonError("invalid barcode_image_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::string barcode_type = (*j).get("barcode_type","").asString();
    if (barcode_type.empty()) barcode_type = (*j).get("barcodeType","").asString();
    if (barcode_type.size() > 32) barcode_type = ::utils::truncateUtf8(barcode_type, 32);
    if (barcode_value.size() > 500) barcode_value = ::utils::truncateUtf8(barcode_value, 500);
    if (whatsapp_number.size() > 32) whatsapp_number = ::utils::truncateUtf8(whatsapp_number, 32);
    if (commercial_zone.size() > 120) commercial_zone = ::utils::truncateUtf8(commercial_zone, 120);
    if (facebook_link.size() > 300) facebook_link = ::utils::truncateUtf8(facebook_link, 300);
    if (instagram_link.size() > 300) instagram_link = ::utils::truncateUtf8(instagram_link, 300);
    if (merchant_name.size() > 200) merchant_name = ::utils::truncateUtf8(merchant_name, 200);
    if ((*j).isMember("latitude") && (!std::isfinite(latitude) || latitude < -90.0 || latitude > 90.0)) { auto r = ::utils::jsonError("invalid latitude"); r->setStatusCode(k400BadRequest); cb(r); return; }
    if ((*j).isMember("longitude") && (!std::isfinite(longitude) || longitude < -180.0 || longitude > 180.0)) { auto r = ::utils::jsonError("invalid longitude"); r->setStatusCode(k400BadRequest); cb(r); return; }
    if (!std::isfinite(latitude)) latitude = 0.0;
    if (!std::isfinite(longitude)) longitude = 0.0;
    // Declared outside the try so the catch can roll back and so the commit
    // callback (which now owns the response) shares one exactly-once guard.
    std::shared_ptr<drogon::orm::Transaction> trx;
    auto commitResponded = std::make_shared<std::atomic<bool>>(false);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT name,COALESCE(phone,'') AS phone,COALESCE(account_type,'personal') AS account_type FROM merchants WHERE id=$1", merchant_id);
        if (chk.empty()) { auto r = ::utils::jsonError("merchant not found"); r->setStatusCode(k400BadRequest); cb(r); return; }
        const std::string acctType = chk[0]["account_type"].isNull() ? "personal" : chk[0]["account_type"].as<std::string>();
        if (acctType != "professional") { auto r = ::utils::jsonError("professional_mode_required"); r->setStatusCode(k403Forbidden); cb(r); return; }
        const std::string merchantPhone = chk[0]["phone"].isNull() ? "" : chk[0]["phone"].as<std::string>();
        const std::string dbMerchantName = chk[0]["name"].isNull() ? "" : chk[0]["name"].as<std::string>();
        if (!dbMerchantName.empty()) merchant_name = dbMerchantName;
        // Moderation is queued after the row is committed. Never hold the create
        // request open for a provider call; all public products stay hidden until
        // async text (and, when present, image) checks have completed.
        const bool isVisible = false;
        const std::string moderationStatus = "pending";
        const bool scheduleVisionScan = true;
        trx = db->newTransaction();
        if (!trx) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        const std::string visibleStr = isVisible ? "true" : "false";
        auto ins = trx->execSqlSync("INSERT INTO products (id,title,description,category,price,merchant_id,merchant_name,merchant_phone,quantity,currency,logo_uri,images_uris,images_uris_json,reels_uri,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number,barcode_value,barcode_image_uri,barcode_type,is_visible,moderation_status) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13::jsonb,$14,$15,$16,$17,$18,$19,$20,$21,$22,$23,$24,$25,$26) ON CONFLICT(id) DO NOTHING RETURNING id",
                        id, title, description, category, priceStr, merchant_id, merchant_name, merchantPhone,
                        quantity, currency, logo_uri, images_uris, images_uris_json, reels_uri,
                        latitude, longitude, address, commercial_zone, facebook_link, instagram_link,
                        whatsapp_number, barcode_value, barcode_image_uri, barcode_type, visibleStr, moderationStatus);
        if (ins.empty()) { trx->rollback(); auto r = ::utils::jsonError("product_exists"); r->setStatusCode(k409Conflict); cb(r); return; }
        {
            // One batched statement pair instead of two per media URL.
            std::vector<std::string> mediaUrls;
            mediaUrls.reserve(imageList.size() + 3);
            if (!logo_uri.empty()) mediaUrls.push_back(logo_uri);
            if (!reels_uri.empty()) mediaUrls.push_back(reels_uri);
            if (!barcode_image_uri.empty()) mediaUrls.push_back(barcode_image_uri);
            for (const auto& u : imageList) mediaUrls.push_back(u);
            ::utils::MediaCleanup::attachUrls(trx, ::utils::AssetKind::Product, uid, "products", id, mediaUrls);
        }
        // Defer the response until PostgreSQL confirms the commit: answering
        // success before the async commit lands told clients a product was
        // created even when the insert was lost.
        trx->setCommitCallback([id, cb, commitResponded, moderationStatus, isVisible, imageList, scheduleVisionScan, title, description, category](bool ok) mutable {
            if (!ok) {
                LOG_ERROR << "product create commit FAILED, product " << id << " was NOT saved";
                if (!commitResponded->exchange(true)) {
                    auto r = ::utils::jsonError("commit_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r);
                }
                return;
            }
            ::utils::LruCache::instance().del("product:" + id);
            ::utils::RedisCache::instance().del("product:" + id);
            // No version bump on create: the product is invisible until
            // moderation approval bumps the version (see approve path).
            ::utils::JsonBuilder out;
            out.beginObj().strField("id", id).strField("message", "created")
               .strField("moderation_status", moderationStatus).boolField("is_visible", isVisible)
               .key("images_uris_list").beginArr();
            for (const auto& u : imageList) out.str(u);
            out.endArr().endObj();
            if (scheduleVisionScan)
                scheduleProductVisualModeration(id, title, description, category);
            if (!commitResponded->exchange(true)) cb(::utils::jsonResponse(std::move(out)));
        });
        trx.reset();
        return;
    } catch (const std::exception& e) {
        if (trx) { try { trx->rollback(); } catch (...) {} }
        LOG_ERROR << "Product create error: " << e.what();
        if (!commitResponded->exchange(true)) {
            auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
        }
    }
}
void ProductController::getOne(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::serveFastOrOffload(
        [req, id]() -> std::optional<HttpResponsePtr> { return fastGetOneResponse(req, id); },
        [this, req, id](std::function<void(const HttpResponsePtr&)>&& inner) {
            ::utils::offloadCallback(::utils::WorkerPools::readPool(),
                [this, req, id](auto&& workerCb) {
                    this->getOneBlocking(req, std::move(workerCb), id);
                },
                std::move(inner), ::utils::Governor::Class::Light);
        },
        std::move(cb));
}
void ProductController::getOneBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    if (id.empty() || id.size() > 128) {
        auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    try {
        std::string viewerUid = ::utils::bearerUid(req);
        const std::string publicKey = "product:" + id;
        const bool hasAuth = !viewerUid.empty();
        auto serveCacheKey = [&](const std::string& key, const char* hit, bool skip404) -> bool {
            if (auto c = ::utils::LruCache::instance().getShared(key)) {
                if (*c == "__404__") {
                    if (skip404) return false;
                    auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return true;
                }
                auto r = HttpResponse::newHttpResponse();
                r->setBody(*c);
                ::utils::markJson(r);
                r->addHeader("X-Cache", hit);
                r->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
                cb(r);
                return true;
            }
            std::string rv;
            if (::utils::RedisCache::instance().get(key, rv)) {
                if (rv == "__404__") {
                    if (skip404) return false;
                    ::utils::LruCache::instance().put(key, rv, 60);
                    auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return true;
                }
                ::utils::LruCache::instance().put(key, rv, 60);
                auto r = HttpResponse::newHttpResponse();
                r->setBody(rv);
                ::utils::markJson(r);
                r->addHeader("X-Cache", hit);
                r->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
                cb(r);
                return true;
            }
            return false;
        };
        if (serveCacheKey(publicKey, "HIT", hasAuth)) return;
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto res = db->execSqlSync("SELECT id,title,description,category,quantity,price,currency,logo_uri,images_uris,COALESCE(images_uris_json,'[]'::jsonb) AS images_uris_json,reels_uri,merchant_id,merchant_name,COALESCE(merchant_phone,'') AS merchant_phone,latitude,longitude,address,commercial_zone,facebook_link,instagram_link,whatsapp_number,barcode_value,barcode_image_uri,barcode_type,likes,rating,date_added,created_at,COALESCE(is_visible,true) AS is_visible,COALESCE(moderation_status,'approved') AS moderation_status,COALESCE((SELECT m.is_banned FROM merchants m WHERE m.id=products.merchant_id),false) AS merchant_banned FROM products WHERE id=$1 AND is_deleted=false", id);
        if (res.empty()) {
            ::utils::LruCache::instance().put(publicKey, "__404__", 5);
            ::utils::RedisCache::instance().set(publicKey, "__404__", 5);
            auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        auto row = res[0];
        bool rowVisible = true;
        std::string rowStatus = "approved";
    try { rowVisible = row["is_visible"].as<bool>(); } catch (...) { try { rowVisible = row["is_visible"].as<std::string>()=="t"; } catch (...) {} }
    try { rowStatus = row["moderation_status"].as<std::string>(); } catch (...) {}
        bool merchantBanned = false;
    try { merchantBanned = row["merchant_banned"].as<bool>(); } catch (...) { try { merchantBanned = row["merchant_banned"].as<std::string>()=="t"; } catch (...) {} }
        // Owner preview is a privileged read (pending/rejected content):
        // a banned owner loses it (public content stays readable, exactly
        // like an anonymous caller). callerActive runs on this worker thread.
        const bool ownerView = hasAuth && !row["merchant_id"].isNull() && row["merchant_id"].as<std::string>() == viewerUid &&
                               ::utils::callerActive(viewerUid);
        if (!ownerView && !(rowVisible && rowStatus == "approved" && !merchantBanned)) {
            ::utils::LruCache::instance().put(publicKey, "__404__", 5);
            ::utils::RedisCache::instance().set(publicKey, "__404__", 5);
            auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return;
        }
        // Streaming build (no value tree): same fields/order/semantics
        // as the old p[...] assignments, written straight into the body.
        ::utils::JsonBuilder bp;
        bp.beginObj();
        bp.strField("id", row["id"].as<std::string>());
        if (!row["title"].isNull()) bp.strField("title", row["title"].as<std::string>());
        if (!row["description"].isNull()) bp.strField("description", row["description"].as<std::string>());
        if (!row["category"].isNull()) bp.strField("category", row["category"].as<std::string>());
        if (!row["quantity"].isNull()) bp.intField("quantity", row["quantity"].as<int>()); else bp.intField("quantity", 0);
        if (!row["price"].isNull()) bp.numField("price", row["price"].as<double>());
        if (!row["currency"].isNull()) bp.strField("currency", row["currency"].as<std::string>());
        if (!row["logo_uri"].isNull()) bp.strField("logo_uri", row["logo_uri"].as<std::string>());
        if (!row["images_uris"].isNull()) bp.strField("images_uris", row["images_uris"].as<std::string>());
        {
            std::vector<std::string> collected;
    try {
                if (!row["images_uris_json"].isNull()) {
                    const std::string raw = row["images_uris_json"].as<std::string>();
                    if (!raw.empty() && raw != "[]") {
                        // JsonIn (simdjson) parse: same string elements.
                        if (const auto doc = ::utils::JsonIn::parse(raw); doc && doc->isArray()) {
                            for (const auto& el : *doc) {
                                if (el.isString()) collected.emplace_back(el.asStringSafe());
                            }
                        }
                    }
                }
            } catch (...) {}
            if (collected.empty() && !row["images_uris"].isNull()) {
                const std::string csv = row["images_uris"].as<std::string>();
                size_t i = 0;
                while (i <= csv.size()) {
                    const size_t q = csv.find(',', i);
                    std::string one = trimAscii(csv.substr(i, q == std::string::npos ? std::string::npos : q - i));
                    if (!one.empty()) collected.push_back(one);
                    if (q == std::string::npos) break;
                    i = q + 1;
                }
            }
            bp.key("images_uris_list").beginArr();
            for (const auto& u : collected) bp.str(u);
            bp.endArr();
            bp.key("images").beginArr();
            for (const auto& u : collected) bp.str(u);
            bp.endArr();
        }
        if (!row["reels_uri"].isNull()) bp.strField("reels_uri", row["reels_uri"].as<std::string>());
        if (!row["merchant_id"].isNull()) bp.strField("merchant_id", row["merchant_id"].as<std::string>());
        if (!row["merchant_name"].isNull()) bp.strField("merchant_name", row["merchant_name"].as<std::string>());
    try { if (!row["merchant_phone"].isNull()) bp.strField("merchant_phone", row["merchant_phone"].as<std::string>()); else bp.strField("merchant_phone", ""); } catch (...) { bp.strField("merchant_phone", ""); }
    try { if (!row["latitude"].isNull()) bp.numField("latitude", row["latitude"].as<double>()); else bp.numField("latitude", 0.0); } catch (...) { bp.numField("latitude", 0.0); }
    try { if (!row["longitude"].isNull()) bp.numField("longitude", row["longitude"].as<double>()); else bp.numField("longitude", 0.0); } catch (...) { bp.numField("longitude", 0.0); }
    try { if (!row["address"].isNull()) bp.strField("address", row["address"].as<std::string>()); else bp.strField("address", ""); } catch (...) { bp.strField("address", ""); }
    try { if (!row["commercial_zone"].isNull()) bp.strField("commercial_zone", row["commercial_zone"].as<std::string>()); else bp.strField("commercial_zone", ""); } catch (...) { bp.strField("commercial_zone", ""); }
    try { if (!row["facebook_link"].isNull()) bp.strField("facebook_link", row["facebook_link"].as<std::string>()); else bp.strField("facebook_link", ""); } catch (...) { bp.strField("facebook_link", ""); }
    try { if (!row["instagram_link"].isNull()) bp.strField("instagram_link", row["instagram_link"].as<std::string>()); else bp.strField("instagram_link", ""); } catch (...) { bp.strField("instagram_link", ""); }
    try { if (!row["whatsapp_number"].isNull()) bp.strField("whatsapp_number", row["whatsapp_number"].as<std::string>()); else bp.strField("whatsapp_number", ""); } catch (...) { bp.strField("whatsapp_number", ""); }
    try { if (!row["barcode_value"].isNull()) bp.strField("barcode_value", row["barcode_value"].as<std::string>()); else bp.strField("barcode_value", ""); } catch (...) { bp.strField("barcode_value", ""); }
    try { if (!row["barcode_image_uri"].isNull()) bp.strField("barcode_image_uri", row["barcode_image_uri"].as<std::string>()); else bp.strField("barcode_image_uri", ""); } catch (...) { bp.strField("barcode_image_uri", ""); }
    try { if (!row["barcode_type"].isNull()) bp.strField("barcode_type", row["barcode_type"].as<std::string>()); else bp.strField("barcode_type", ""); } catch (...) { bp.strField("barcode_type", ""); }
    try { if (!row["likes"].isNull()) bp.intField("likes", row["likes"].as<int>()); else bp.intField("likes", 0); } catch (...) { bp.intField("likes", 0); }
    try { if (!row["rating"].isNull()) bp.numField("rating", row["rating"].as<double>()); else bp.numField("rating", 0.0); } catch (...) { bp.numField("rating", 0.0); }
    try { if (!row["date_added"].isNull()) bp.intField("date_added", row["date_added"].as<long long>()); } catch (...) {}
    try { if (!row["created_at"].isNull()) bp.strField("created_at", row["created_at"].as<std::string>()); } catch (...) {}
        // Hidden products have already been rejected above for non-owners.
        // Returning explicit state prevents stale/default Android DTO values
        // from being mistaken for an approval decision.
        bp.strField("moderation_status", rowStatus);
        bp.boolField("is_visible", rowVisible);
        bp.endObj();
        const std::string body = bp.take();
        auto resp = HttpResponse::newHttpResponse();
        resp->setBody(body);
        ::utils::markJson(resp);
        resp->addHeader("X-Cache", "MISS");
        if (!ownerView) {
            resp->addHeader("Cache-Control", "public, max-age=60, stale-while-revalidate=30");
            ::utils::LruCache::instance().put(publicKey, body, 60);
            ::utils::RedisCache::instance().set(publicKey, body, 60);
        } else {
            // The owner view exposes moderation_state and may contain a product
            // that is not approved yet. It must never reach a shared cache
            // (nginx proxy_cache, a CDN or the device HTTP cache).
            resp->addHeader("Cache-Control", "private, no-store");
            resp->addHeader("X-Cache-Private", "1");
        }
        cb(resp);
    } catch (const std::exception& e) {
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ProductController::update(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    // H-2 order: Governor ticket at handler entry, then (in the worker)
    // Content-Length pre-check, bearerUid, and only then body parse.
    ::utils::Governor::Ticket admission{::utils::Governor::Class::Heavy};
    if (!admission.admitted()) {
        auto r = ::utils::makeError("overloaded", k503ServiceUnavailable);
        r->addHeader("Retry-After", ::utils::retryAfterFor(admission.cls()));
        cb(r);
        return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->updateBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), std::move(admission));
}
void ProductController::updateBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    if (id.empty() || id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    if (!g_jwt) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
    if (::utils::requestBodyTooLarge(req)) { auto r = ::utils::jsonError("payload_too_large"); r->setStatusCode(k413RequestEntityTooLarge); cb(r); return; }
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    {
        // Content-changing updates re-schedule paid vision moderation;
        // cap them like creates (60/h is far above legitimate editing).
        long long hits = 0;
        const bool counted = ::utils::RedisCache::instance().incrWithTtl("product:update:" + uid, 3600, hits)
                          || ::utils::RedisCache::instance().incrLocalWithTtl("product:update:" + uid, 3600, hits);
        if (!counted || hits > 60) {
            auto r = ::utils::jsonError("rate_limited"); r->setStatusCode(k429TooManyRequests); cb(r); return;
        }
    }
    auto j = ::utils::JsonIn::parseBody(req);
    if (!j) { auto r = ::utils::jsonError("invalid json"); r->setStatusCode(k400BadRequest); cb(r); return; }
    std::shared_ptr<drogon::orm::Transaction> trx;
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        // One transaction for the whole update: the merged-content snapshot
        // below is read inside it, so a concurrent edit cannot slip between
        // the snapshot and the UPDATE (which made moderation judge stale
        // content and burn a claim cycle). Validation-only early returns
        // before any write commit an empty transaction -- harmless.
        trx = db->newTransaction();
        if (!trx) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto commitResponded = std::make_shared<std::atomic<bool>>(false);
        std::vector<std::string> sets;
        std::vector<std::string> vals;
        std::vector<std::string> mediaToAttach;
        bool contentChanged = false;
        bool visionReviewRequested = false;
        bool scheduleVisionScan = false;
        std::string modTitle, modDesc, modCategory;
        {
            std::string title = trimAscii((*j).get("title","").asString());
            std::string description;
            const bool hasDesc = (*j).isMember("description");
            if (hasDesc) description = (*j).get("description","").asString();
            std::string category = trimAscii((*j).get("category","").asString());
            double price = (*j).isMember("price") ? (*j).get("price",0).asDouble() : -1;
            bool quantityOk = true; int quantity = (*j).isMember("quantity") ? ::utils::asIntStrict((*j)["quantity"], -1, -1000000000, 1000000000, quantityOk) : -1;
            if (!title.empty() && title.size() > 200) { auto r = ::utils::jsonError("invalid title"); r->setStatusCode(k400BadRequest); cb(r); return; }
            if (!category.empty() && category.size() > 100) { auto r = ::utils::jsonError("invalid category"); r->setStatusCode(k400BadRequest); cb(r); return; }
            if (price != -1 && (!std::isfinite(price) || price < 0 || price > 1000000)) { auto r = ::utils::jsonError("invalid price"); r->setStatusCode(k400BadRequest); cb(r); return; }
            if (!quantityOk || (quantity != -1 && (quantity < 0 || quantity > 100000000))) { auto r = ::utils::jsonError("invalid quantity"); r->setStatusCode(k400BadRequest); cb(r); return; }
            if (hasDesc && description.size() > 5000) description = ::utils::truncateUtf8(description, 5000);
            const long long priceCents = (price != -1) ? std::llround(price * 100.0) : -1;
            std::string logoV;
            const bool hasLogo = (*j).isMember("logo_uri") || (*j).isMember("logoUri");
            if (hasLogo) {
                logoV = trimAscii((*j).get("logo_uri","").asString());
                if (logoV.empty()) logoV = trimAscii((*j).get("logoUri","").asString());
                if (!singleMediaUrlOk(logoV, true)) { auto r = ::utils::jsonError("invalid logo_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
            }
            std::string barcodeV;
            const bool hasBarcodeImg = (*j).isMember("barcode_image_uri") || (*j).isMember("barcodeImageUri");
            if (hasBarcodeImg) {
                barcodeV = trimAscii((*j).get("barcode_image_uri","").asString());
                if (barcodeV.empty()) barcodeV = trimAscii((*j).get("barcodeImageUri","").asString());
                if (!singleMediaUrlOk(barcodeV, true)) { auto r = ::utils::jsonError("invalid barcode_image_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
            }
            std::string reelsV;
            const bool hasReels = (*j).isMember("reels_uri") || (*j).isMember("reelsUri");
            if (hasReels) {
                reelsV = trimAscii((*j).get("reels_uri","").asString());
                if (reelsV.empty()) reelsV = trimAscii((*j).get("reelsUri","").asString());
                if (!singleMediaUrlOk(reelsV, true)) { auto r = ::utils::jsonError("invalid reels_uri"); r->setStatusCode(k400BadRequest); cb(r); return; }
            }
            // Non-moderation metadata fields (create-parity validation).
            // These deliberately do NOT set contentChanged: changing an
            // address/social link must not hide the product for re-moderation.
            std::string currencyV;
            const bool hasCurrency = (*j).isMember("currency");
            if (hasCurrency) {
                currencyV = (*j).get("currency","MAD").asString();
                if (currencyV.size() > 8) currencyV = ::utils::truncateUtf8(currencyV, 8);
                for (auto& c : currencyV) c = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
                if (currencyV.empty()) currencyV = "MAD";
            }
            std::string addressV;
            const bool hasAddress = (*j).isMember("address");
            if (hasAddress) {
                addressV = (*j).get("address","").asString();
                if (addressV.size() > 500) addressV = ::utils::truncateUtf8(addressV, 500);
            }
            const bool hasLat = (*j).isMember("latitude");
            const bool hasLng = (*j).isMember("longitude");
            const double latitudeV = hasLat ? (*j).get("latitude", 0).asDouble() : 0.0;
            const double longitudeV = hasLng ? (*j).get("longitude", 0).asDouble() : 0.0;
            if ((hasLat && (!std::isfinite(latitudeV) || latitudeV < -90.0 || latitudeV > 90.0))) { auto r = ::utils::jsonError("invalid latitude"); r->setStatusCode(k400BadRequest); cb(r); return; }
            if ((hasLng && (!std::isfinite(longitudeV) || longitudeV < -180.0 || longitudeV > 180.0))) { auto r = ::utils::jsonError("invalid longitude"); r->setStatusCode(k400BadRequest); cb(r); return; }
            std::string whatsappV, facebookV, instagramV, zoneV, barcodeValV, barcodeTypeV;
            const bool hasWhatsapp = (*j).isMember("whatsapp_number") || (*j).isMember("whatsappNumber");
            if (hasWhatsapp) {
                whatsappV = (*j).get("whatsapp_number","").asString();
                if (whatsappV.empty()) whatsappV = (*j).get("whatsappNumber","").asString();
                if (whatsappV.size() > 32) whatsappV = ::utils::truncateUtf8(whatsappV, 32);
            }
            const bool hasFacebook = (*j).isMember("facebook_link") || (*j).isMember("facebookLink");
            if (hasFacebook) {
                facebookV = (*j).get("facebook_link","").asString();
                if (facebookV.empty()) facebookV = (*j).get("facebookLink","").asString();
                if (facebookV.size() > 300) facebookV = ::utils::truncateUtf8(facebookV, 300);
            }
            const bool hasInstagram = (*j).isMember("instagram_link") || (*j).isMember("instagramLink");
            if (hasInstagram) {
                instagramV = (*j).get("instagram_link","").asString();
                if (instagramV.empty()) instagramV = (*j).get("instagramLink","").asString();
                if (instagramV.size() > 300) instagramV = ::utils::truncateUtf8(instagramV, 300);
            }
            const bool hasZone = (*j).isMember("commercial_zone") || (*j).isMember("commercialZone");
            if (hasZone) {
                zoneV = (*j).get("commercial_zone","").asString();
                if (zoneV.empty()) zoneV = (*j).get("commercialZone","").asString();
                if (zoneV.size() > 120) zoneV = ::utils::truncateUtf8(zoneV, 120);
            }
            const bool hasBarcodeVal = (*j).isMember("barcode_value") || (*j).isMember("barcodeValue");
            if (hasBarcodeVal) {
                barcodeValV = (*j).get("barcode_value","").asString();
                if (barcodeValV.empty()) barcodeValV = (*j).get("barcodeValue","").asString();
                if (barcodeValV.size() > 500) barcodeValV = ::utils::truncateUtf8(barcodeValV, 500);
            }
            const bool hasBarcodeType = (*j).isMember("barcode_type") || (*j).isMember("barcodeType");
            if (hasBarcodeType) {
                barcodeTypeV = (*j).get("barcode_type","").asString();
                if (barcodeTypeV.empty()) barcodeTypeV = (*j).get("barcodeType","").asString();
                if (barcodeTypeV.size() > 32) barcodeTypeV = ::utils::truncateUtf8(barcodeTypeV, 32);
            }
            const bool hasImg = (*j).isMember("images_uris_list") || (*j).isMember("images") ||
                                (*j).isMember("images_uris") || (*j).isMember("imagesUris");
            std::vector<std::string> imageList;
            std::string imgCsv;
            std::string imgJson;
            if (hasImg) {
                bool imagesInvalid = false;
                imageList = readImageList(*j, kMaxProductImages, &imagesInvalid);
                if (imagesInvalid) { auto r = ::utils::jsonError("invalid images"); r->setStatusCode(k400BadRequest); cb(r); return; }
                imgCsv = joinComma(imageList);
                imgJson = toJsonbArrayLiteral(imageList);
            }
            auto pushSet = [&](const std::string& col, const std::string& v, const char* cast = nullptr) {
                std::string ph = "$" + std::to_string(vals.size() + 1);
                if (cast != nullptr && cast[0] != '\0') ph += cast;
                sets.push_back(col + "=" + ph);
                vals.push_back(v);
            };
            if (!title.empty()) pushSet("title", title);
            if (hasDesc) pushSet("description", description);
            if (!category.empty()) pushSet("category", category);
            if (price != -1) pushSet("price", ::utils::centsToStr(priceCents), "::numeric");
            if (quantity != -1) pushSet("quantity", std::to_string(quantity), "::int");
            if (hasCurrency) pushSet("currency", currencyV);
            if (hasAddress) pushSet("address", addressV);
            if (hasLat) pushSet("latitude", std::to_string(latitudeV), "::double precision");
            if (hasLng) pushSet("longitude", std::to_string(longitudeV), "::double precision");
            if (hasWhatsapp) pushSet("whatsapp_number", whatsappV);
            if (hasFacebook) pushSet("facebook_link", facebookV);
            if (hasInstagram) pushSet("instagram_link", instagramV);
            if (hasZone) pushSet("commercial_zone", zoneV);
            if (hasBarcodeVal) pushSet("barcode_value", barcodeValV);
            if (hasBarcodeType) pushSet("barcode_type", barcodeTypeV);
            if (hasLogo) { pushSet("logo_uri", logoV); if (!logoV.empty()) mediaToAttach.push_back(logoV); }
            if (hasBarcodeImg) { pushSet("barcode_image_uri", barcodeV); if (!barcodeV.empty()) mediaToAttach.push_back(barcodeV); }
            if (hasReels) { pushSet("reels_uri", reelsV); if (!reelsV.empty()) mediaToAttach.push_back(reelsV); }
            if (hasImg) {
                pushSet("images_uris", imgCsv);
                pushSet("images_uris_json", imgJson, "::jsonb");
                for (const auto& u : imageList) mediaToAttach.push_back(u);
            }
            contentChanged = !title.empty() || hasDesc || !category.empty() || hasLogo || hasBarcodeImg || hasReels || hasImg;
            // Moderation must judge the FINAL merged product, not the subset
            // present in the request. A title-only edit used to be moderated
            // with an empty description and category, and an image-only edit
            // was checked with empty text - so the content that was approved
            // was not the content that ended up stored.
            {
                auto cur = trx->execSqlSync(
                    "SELECT title,COALESCE(description,'') AS description,COALESCE(category,'') AS category,"
                    "(NULLIF(logo_uri,'') IS NOT NULL AND logo_uri<>'default_logo') AS has_logo_media,"
                    "(CASE WHEN jsonb_typeof(images_uris_json)='array' THEN (jsonb_array_length(images_uris_json)>0 OR COALESCE(images_uris,'')<>'') ELSE COALESCE(images_uris,'')<>'' END) AS has_gallery_media,"
                    "COALESCE(is_visible,false) AS is_visible,COALESCE(moderation_status,'pending') AS moderation_status "
                    // FOR UPDATE: the snapshot must actually lock the row —
                    // a plain SELECT in READ COMMITTED lets a concurrent
                    // edit commit between this read and the UPDATE below,
                    // so moderation would judge (and approve) stale content.
                    "FROM products WHERE id=$1 AND merchant_id=$2 AND is_deleted=false FOR UPDATE",
                    id, uid);
                if (cur.empty()) {
                    // Uniform 404 for missing and other users' products (no
                    // existence oracle; ids are unguessable but keep it uniform).
                    auto r = ::utils::jsonError("not found");
                    r->setStatusCode(k404NotFound);
                    cb(r);
                    return;
                }
                modTitle = !title.empty() ? title : cur[0]["title"].as<std::string>();
                modDesc = hasDesc ? description : cur[0]["description"].as<std::string>();
                modCategory = !category.empty() ? category : cur[0]["category"].as<std::string>();
                const bool finalHasLogo = hasLogo
                    ? (!logoV.empty() && logoV != "default_logo")
                    : cur[0]["has_logo_media"].as<bool>();
                const bool finalHasGallery = hasImg
                    ? !imageList.empty()
                    : cur[0]["has_gallery_media"].as<bool>();
                const bool visualContextChanged =
                    !title.empty() || hasDesc || !category.empty() || hasLogo || hasImg;
                // Text/category edits change the context that vision moderation
                // evaluates, so image-bearing products must be checked again.
                visionReviewRequested = (finalHasLogo || finalHasGallery) &&
                    visualContextChanged;
            }
        }
        // Save edits immediately, but keep the public listing hidden until the
        // independent moderation job has checked the final merged content.
        const bool modPending = contentChanged || visionReviewRequested;
        const bool scheduleAsyncModeration = modPending;
        if (scheduleAsyncModeration) scheduleVisionScan = true;
        if (sets.size() > 20) {
            // Reject before touching the database: the moderation state used
            // to be flipped BEFORE this check, so an over-sized edit left the
            // product hidden from the public feed even though the edit itself
            // had been refused.
            auto r = ::utils::jsonError("too many fields"); r->setStatusCode(k400BadRequest); cb(r); return;
        }
        {
            // The field update and the moderation-state update must succeed or
            // fail together. They used to be two independent auto-commit
            // statements, so a failure in between could hide a product that
            // still carried the old content.
    try {
                if (sets.empty()) {
                    auto chk = trx->execSqlSync("SELECT 1 FROM products WHERE id=$1 AND merchant_id=$2 AND is_deleted=false", id, uid);
                    if (chk.empty()) {
    try { trx->rollback(); } catch (...) {}
                        auto r = ::utils::jsonError("not found");
                        r->setStatusCode(k404NotFound);
                        cb(r); return;
                    }
                } else {
                std::string setSql;
                for (std::size_t i = 0; i < sets.size(); ++i) {
                    if (i != 0) setSql += ",";
                    setSql += sets[i];
                }
                const std::string idPh = "$" + std::to_string(vals.size() + 1);
                const std::string uidPh = "$" + std::to_string(vals.size() + 2);
                const std::string sql = "UPDATE products SET " + setSql + " WHERE id=" + idPh + " AND merchant_id=" + uidPh + " AND is_deleted=false RETURNING id";
                drogon::orm::Result upd{nullptr};
                const std::size_t n = vals.size();
                std::string p0 = id, p1 = id, p2 = id, p3 = id, p4 = id, p5 = id, p6 = id, p7 = id, p8 = id, p9 = id;
                std::string p10 = id, p11 = id, p12 = id, p13 = id, p14 = id, p15 = id, p16 = id, p17 = id, p18 = id, p19 = id;
                if (n > 0) p0 = vals[0];
                if (n > 1) p1 = vals[1];
                if (n > 2) p2 = vals[2];
                if (n > 3) p3 = vals[3];
                if (n > 4) p4 = vals[4];
                if (n > 5) p5 = vals[5];
                if (n > 6) p6 = vals[6];
                if (n > 7) p7 = vals[7];
                if (n > 8) p8 = vals[8];
                if (n > 9) p9 = vals[9];
                if (n > 10) p10 = vals[10];
                if (n > 11) p11 = vals[11];
                if (n > 12) p12 = vals[12];
                if (n > 13) p13 = vals[13];
                if (n > 14) p14 = vals[14];
                if (n > 15) p15 = vals[15];
                if (n > 16) p16 = vals[16];
                if (n > 17) p17 = vals[17];
                if (n > 18) p18 = vals[18];
                if (n > 19) p19 = vals[19];
                switch (n) {
                    case 1: upd = trx->execSqlSync(sql, p0, id, uid); break;
                    case 2: upd = trx->execSqlSync(sql, p0, p1, id, uid); break;
                    case 3: upd = trx->execSqlSync(sql, p0, p1, p2, id, uid); break;
                    case 4: upd = trx->execSqlSync(sql, p0, p1, p2, p3, id, uid); break;
                    case 5: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, id, uid); break;
                    case 6: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, id, uid); break;
                    case 7: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, id, uid); break;
                    case 8: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, id, uid); break;
                    case 9: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, id, uid); break;
                    case 10: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, id, uid); break;
                    case 11: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, id, uid); break;
                    case 12: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, id, uid); break;
                    case 13: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, id, uid); break;
                    case 14: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, id, uid); break;
                    case 15: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, id, uid); break;
                    case 16: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, id, uid); break;
                    case 17: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, p16, id, uid); break;
                    case 18: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, p16, p17, id, uid); break;
                    case 19: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, p16, p17, p18, id, uid); break;
                    case 20: upd = trx->execSqlSync(sql, p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15, p16, p17, p18, p19, id, uid); break;
                    default: break;
                }
                if (upd.empty()) {
    try { trx->rollback(); } catch (...) {}
                    auto r=::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return;
                }
                if (!mediaToAttach.empty()) {
                    // One batched statement pair instead of two per media URL.
                    ::utils::MediaCleanup::attachUrls(trx, ::utils::AssetKind::Product, uid, "products", id, mediaToAttach);
                }
                }
                if (scheduleAsyncModeration) {
                    trx->execSqlSync("UPDATE products SET is_visible=false, moderation_status='pending', moderation_claimed_at=NULL, moderation_claim_token=NULL WHERE id=$1 AND merchant_id=$2 AND is_deleted=false", id, uid);
                }
                // Defer the response until PostgreSQL confirms the commit
                // (same pattern as create): answering first reported
                // "updated" for edits the commit then rejected, and already
                // invalidated caches / scheduled moderation for them.
                trx->setCommitCallback([id, cb, commitResponded, scheduleAsyncModeration, scheduleVisionScan, modTitle, modDesc, modCategory](bool ok) mutable {
                    if (!commitResponded->exchange(true)) {
                        if (!ok) {
                            LOG_ERROR << "product update commit FAILED, product " << id << " was NOT saved";
                            auto r = ::utils::jsonError("commit_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r);
                            return;
                        }
                        ::utils::LruCache::instance().del("product:" + id);
                        ::utils::RedisCache::instance().del("product:" + id);
                        ::utils::LruCache::incrementProductVersion();
                        ::utils::JsonBuilder out;
                        out.beginObj().strField("id", id).strField("message", "updated");
                        if (scheduleAsyncModeration) {
                            out.strField("moderation_status", "pending").boolField("is_visible", false);
                        }
                        out.endObj();
                        if (scheduleVisionScan)
                            scheduleProductVisualModeration(id, modTitle, modDesc, modCategory);
                        cb(::utils::jsonResponse(std::move(out)));
                    }
                });
                trx.reset();  // commit
                return;
            } catch (const std::exception& e) {
                if (trx) { try { trx->rollback(); } catch (...) {} }
                LOG_ERROR << "product update failed: " << e.what();
                auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError);
                if (!commitResponded->exchange(true)) cb(r);
                return;
            }
        }
        // Success is reported from the commit callback above; reaching this
        // point without it means an exception path already responded.
    } catch (const std::exception& e) {
        if (trx) { try { trx->rollback(); } catch (...) {} }
        LOG_ERROR << "Product update error: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError); cb(r);
    }
}
void ProductController::remove(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    ::utils::offloadCallback(::utils::WorkerPools::criticalPool(),
        [this, req, id](auto&& workerCb) {
            this->removeBlocking(req, std::move(workerCb), id);
        },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ProductController::removeBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id) {
    const std::string uid = ::utils::bearerUid(req);
    if (uid.empty()) { auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return; }
    if (!::utils::callerActive(uid)) { cb(::utils::accountSuspendedResponse()); return; }
    if (id.empty() || id.size() > 128) { auto r = ::utils::jsonError("invalid id"); r->setStatusCode(k400BadRequest); cb(r); return; }
    auto commitResponded = std::make_shared<std::atomic<bool>>(false);
    try {
        auto db = g_db ? g_db : drogon::app().getDbClient();
        if (!db) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        auto chk = db->execSqlSync("SELECT merchant_id FROM products WHERE id=$1 AND is_deleted=false", id);
        if (chk.empty()) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        if (chk[0]["merchant_id"].as<std::string>() != uid) { auto r = ::utils::jsonError("not found"); r->setStatusCode(k404NotFound); cb(r); return; }
        // The row and its media bookkeeping must succeed or fail together:
        // marking media first and then failing the UPDATE scheduled a purge
        // for a still-live product.
        auto trx = db->newTransaction();
        if (!trx) { auto r = ::utils::jsonError("service_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return; }
        try {
            trx->execSqlSync("UPDATE products SET is_deleted=true WHERE id=$1", id);
            ::utils::MediaCleanup::markDeletedByRef(trx, "products", id);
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
                    LOG_ERROR << "product delete commit FAILED, product " << id << " was NOT deleted";
                    auto r = ::utils::jsonError("commit_failed"); r->setStatusCode(k503ServiceUnavailable); cb(r);
                    return;
                }
                ::utils::LruCache::instance().del("product:" + id);
                ::utils::RedisCache::instance().del("product:" + id);
                ::utils::LruCache::incrementProductVersion();
                ::utils::JsonBuilder out;
                out.beginObj().strField("message", "deleted").strField("id", id).strField("media_purge", "scheduled").endObj();
                cb(::utils::jsonResponse(std::move(out)));
            }
        });
        trx.reset();  // commit
    } catch (const std::exception& e) {
        LOG_ERROR << "Product delete error: " << e.what();
        auto r = ::utils::jsonError("internal"); r->setStatusCode(k500InternalServerError);
        if (!commitResponded->exchange(true)) cb(r);
    }
}
