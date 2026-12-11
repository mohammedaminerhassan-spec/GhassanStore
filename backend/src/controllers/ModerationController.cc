#include "ModerationController.h"
#include <drogon/drogon.h>
#include "../services/AiService.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/AiQuota.h"
#include "../utils/AuthGuard.h"
#include "../utils/MediaCleanup.h"
#include "../utils/JwtUtil.h"
#include "../utils/Cache.h"
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>
#include <unordered_map>
#include <mutex>
#include <iterator>
#include <chrono>
#include <cctype>
#include "../utils/JsonWrite.h"
#include "../utils/JsonIn.h"
#include "../utils/TextUtil.h"
using namespace drogon;
namespace {
std::string userIdOf(const HttpRequestPtr& req) {
    return ::utils::bearerUid(req);
}
// The callback is taken by value on purpose: the quota check is also called
// from inside an offload callback, where the argument is a temporary built
// from the worker's lambda. A non-const lvalue reference cannot bind to
// that temporary. Delegates to the shared utils::aiQuotaCheck (one
// budget per user across Ai + Moderation endpoints).
bool aiQuotaAllow(const std::string& uid, std::function<void(const HttpResponsePtr&)> cb,
                  int cap = 200, const std::string& endpoint = "chat") {
    switch (::utils::aiQuotaCheck(uid, cap, endpoint.c_str(), 1)) {
        case ::utils::AiQuotaResult::Allowed: return true;
        case ::utils::AiQuotaResult::NoUser: {
            auto r = ::utils::jsonError("unauthorized");
            r->setStatusCode(k401Unauthorized);
            cb(r);
            return false;
        }
        case ::utils::AiQuotaResult::Suspended:
            cb(::utils::accountSuspendedResponse());
            return false;
        case ::utils::AiQuotaResult::Exceeded:
        default: {
            auto r = ::utils::jsonError("ai_quota_exceeded");
            r->setStatusCode(k429TooManyRequests);
            cb(r);
            return false;
        }
    }
}
}
void ModerationController::check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = userIdOf(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req, uid](auto&& workerCb){ checkBlocking(req, std::move(workerCb), uid); },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ModerationController::checkBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string uid) {
    std::string title = req->getParameter("title");
    std::string cat = req->getParameter("category");
    std::string desc = req->getParameter("description");
    std::string lang = req->getParameter("language");
    if (auto j = ::utils::JsonIn::parseBody(req)) {
        const std::string jt = (*j).get("title", "").asString();
        const std::string jc = (*j).get("category", "").asString();
        const std::string jd = (*j).get("description", (*j).get("caption", "")).asString();
        const std::string jl = (*j).get("language", "").asString();
        if (!jt.empty()) title = jt;
        if (!jc.empty()) cat = jc;
        if (!jd.empty()) desc = jd;
        if (!jl.empty()) lang = jl;
        if (desc.empty()) desc = (*j).get("video_url", "").asString();
    }
    if (lang.empty()) lang="ar";
    if (title.size() > 500) title = ::utils::truncateUtf8(title, 500);
    if (cat.size() > 200) cat = ::utils::truncateUtf8(cat, 200);
    if (desc.size() > 4000) desc = ::utils::truncateUtf8(desc, 4000);
    // Provider availability BEFORE charging quota (shared "moderation"
    // bucket with analyze-images: one Gemini budget per user, not two
    // additive ones).
    {
        const char* gk = std::getenv("GEMINI_API_KEY");
        if (!g_ai || !gk || !*gk) {
            auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable);
            cb(r); return;
        }
    }
    if (!aiQuotaAllow(uid, cb, 60, "moderation")) return;
    auto r = g_ai->moderate(title, cat, desc, lang);
    ::utils::JsonBuilder out;
    out.beginObj().boolField("evaluated", !r.providerFailed);
    if (r.providerFailed) {
        out.boolField("is_safe", false).strField("verdict", "unavailable");
    } else {
        out.boolField("is_safe", r.isSafe).strField("verdict", r.isSafe ? "safe" : "unsafe");
    }
    out.strField("reason", r.reason).strField("generated_description", r.generatedDescription)
       .key("violations").beginArr();
    for (const auto& v : r.violations) out.str(v);
    out.endArr().numField("confidence_score", r.confidenceScore).endObj();
    cb(::utils::jsonResponse(std::move(out)));
}
void ModerationController::salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = userIdOf(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req, uid](auto&& workerCb){ salesCoachBlocking(req, std::move(workerCb), uid); },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ModerationController::salesCoachBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string uid) {
    auto j = ::utils::JsonIn::parseBody(req);
    std::string merchant = j?(*j)["merchant_name"].asString():"";
    int products = j?::utils::asIntClamped((*j)["products_count"], 0, 0, 1000000000):0;
    int reels = j?::utils::asIntClamped((*j)["reels_count"], 0, 0, 1000000000):0;
    int followers = j?::utils::asIntClamped((*j)["followers_count"], 0, 0, 1000000000):0;
    int totalViews = j?::utils::asIntClamped((*j)["total_views"], 0, 0, 2000000000):0;
    int totalLikes = j?::utils::asIntClamped((*j)["total_likes"], 0, 0, 2000000000):0;
    std::string language = j?(*j)["language"].asString():"";
    std::string msg = j?(*j)["message"].asString():"";
    if (merchant.size() > 200) merchant = ::utils::truncateUtf8(merchant, 200);
    if (msg.size() > 4000) msg = ::utils::truncateUtf8(msg, 4000);
    if (language.size() > 60) language = ::utils::truncateUtf8(language, 60);
    if (msg.empty()) {
        auto r = ::utils::jsonError("message_required"); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    // Sales-coach is an NVIDIA provider call: with no key configured it must
    // fail 503 BEFORE quota is charged (previously a canned "not configured"
    // sentence was returned as a 200 AI reply, and quota was burned anyway).
    {
        const char* nk = std::getenv("NVIDIA_API_KEY");
        if (!g_ai || !nk || !*nk) {
            auto r = ::utils::jsonError("ai_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
        }
    }
    if (!aiQuotaAllow(uid, cb, 200, "chat")) return;
    ::utils::JsonBuilder aiHistB;
    aiHistB.beginArr();
    if (j && (*j).isMember("history") && (*j)["history"].isArray()) {
        const auto& h = (*j)["history"];
        const size_t start = h.size() > 12 ? h.size() - 12 : 0;
        for (size_t i = start; i < h.size(); ++i) {
            const auto& turn = h[static_cast<int>(i)];
            std::string sender = turn.get("sender","user").asString();
            std::string content = turn.get("message","").asString();
            if (content.size() > 1000) content = ::utils::truncateUtf8(content, 1000);
            if (content.empty()) continue;
            aiHistB.beginObj()
                   .strField("role", (sender == "assistant" || sender == "ai") ? "assistant" : "user")
                   .strField("content", content).endObj();
        }
    }
    aiHistB.endArr();
    std::string histStr = aiHistB.take();
    std::string storeCtx = "Merchant: " + merchant +
        " | products:" + std::to_string(products) +
        " reels:" + std::to_string(reels) +
        " followers:" + std::to_string(followers) +
        " total_views:" + std::to_string(totalViews) +
        " total_likes:" + std::to_string(totalLikes) +
        " language:" + (language.empty() ? "ar" : language);
    auto appendItems = [&](const char* key, const char* label, int maxItems) {
        if (!j) return;
        const auto& arr = (*j)[key];
        if (!arr.isArray()) return;
        std::string s = std::string(" ") + label + ":";
        int n = 0;
        for (std::size_t i = 0; i < arr.size() && n < maxItems; ++i) {
            const auto& it = arr[static_cast<int>(i)];
            std::string t = it.get("title", it.get("description", "")).asString();
            if (t.empty()) continue;
            if (t.size() > 80) t = ::utils::truncateUtf8(t, 80);
            s += " [" + std::to_string(++n) + "] " + t;
            if (it.isMember("price")) {
                try { s += " " + std::to_string(it["price"].asDouble()) + " " + it.get("currency","").asString(); } catch (...) {}
            }
            if (it.isMember("category")) {
                std::string c = it["category"].asString();
                if (!c.empty()) { if (c.size() > 30) c = ::utils::truncateUtf8(c, 30); s += " (" + c + ")"; }
            }
            if (it.isMember("description") && it.isMember("title")) {
                std::string d = it["description"].asString();
                if (!d.empty()) { if (d.size() > 80) d = ::utils::truncateUtf8(d, 80); s += " - " + d; }
            }
            if (it.isMember("views")) { s += " views:" + std::to_string(::utils::asIntClamped(it["views"], 0, 0, 2000000000)); }
            if (it.isMember("likes")) { s += " likes:" + std::to_string(::utils::asIntClamped(it["likes"], 0, 0, 2000000000)); }
            if (s.size() > 1500) break;
        }
        if (n > 0 && storeCtx.size() + s.size() < 1900) storeCtx += s;
    };
    appendItems("products", "Products", 10);
    appendItems("reels", "Reels", 10);
    // Enrich AI context directly from PostgreSQL based on account_type
    // (professional_merchant vs personal_shopper) so the model reads live store/marketplace data.
    try {
        auto db = ::utils::resolveDb();
        if (!uid.empty() && db) {
            auto ures = db->execSqlSync(
                "SELECT name, COALESCE(account_type,'personal') AS account_type, "
                "COALESCE(store_description,'') AS store_description, "
                "COALESCE(store_address,'') AS store_address, "
                "followers_count, products_count, reels_count "
                "FROM merchants WHERE id=$1 LIMIT 1", uid);
            if (!ures.empty()) {
                const auto& urow = ures[0];
                const std::string acctType = urow["account_type"].isNull() ? "personal" : urow["account_type"].as<std::string>();
                const bool isPro = (acctType == "professional");
                std::string dbCtx = std::string("role=") + (isPro ? "professional_merchant" : "personal_shopper");
                if (isPro) {
                    dbCtx += " | store_name=" + urow["name"].as<std::string>();
                    const std::string desc = urow["store_description"].as<std::string>();
                    const std::string addr = urow["store_address"].as<std::string>();
                    if (!desc.empty()) dbCtx += " | store_desc=" + ::utils::truncateUtf8(desc, 200);
                    if (!addr.empty()) dbCtx += " | store_addr=" + ::utils::truncateUtf8(addr, 120);
                    // One round-trip for products + reels + order totals
                    // (was three sequential queries on the aiPool thread).
                    auto agg = db->execSqlSync(
                        "SELECT "
                        "(SELECT COALESCE(jsonb_agg(jsonb_build_object('title',title,'price',price,'currency',currency,'quantity',quantity) ORDER BY date_added DESC),'[]'::jsonb) FROM (SELECT title,price,currency,quantity,date_added FROM products WHERE merchant_id=$1 AND is_deleted=false ORDER BY date_added DESC LIMIT 12) s) AS prods_json, "
                        "(SELECT COALESCE(jsonb_agg(jsonb_build_object('description',description,'views_count',views_count,'likes_count',likes_count) ORDER BY date_added DESC),'[]'::jsonb) FROM (SELECT description,views_count,likes_count,date_added FROM reels WHERE merchant_id=$1 AND is_deleted=false ORDER BY date_added DESC LIMIT 8) s) AS reels_json, "
                        "(SELECT COUNT(*) FROM orders WHERE merchant_id=$1) AS cnt, "
                        "(SELECT COALESCE(SUM(total_price),0) FROM orders WHERE merchant_id=$1) AS rev", uid);
                    if (!agg.empty()) {
                        const auto& arow = agg[0];
                        if (const auto pj = ::utils::JsonIn::parse(arow["prods_json"].isNull() ? std::string{} : arow["prods_json"].as<std::string>()); pj && pj->isArray() && !pj->empty()) {
                            dbCtx += " | MyProducts:";
                            for (const auto& pr : *pj) {
                                const std::string t = pr["title"].isString() ? ::utils::truncateUtf8(pr["title"].asString(), 50) : std::string{};
                                const std::string cur = pr["currency"].isString() ? pr["currency"].asString() : std::string{};
                                dbCtx += " [" + t + " "
                                      + ::utils::centsToStr(std::llround(pr["price"].isNumeric() ? pr["price"].asDouble() * 100.0 : 0.0)) + cur
                                      + " qty:" + std::to_string(pr["quantity"].isNumeric() ? pr["quantity"].asInt64() : 0) + "]";
                            }
                        }
                        if (const auto rj = ::utils::JsonIn::parse(arow["reels_json"].isNull() ? std::string{} : arow["reels_json"].as<std::string>()); rj && rj->isArray() && !rj->empty()) {
                            dbCtx += " | MyReels:";
                            for (const auto& rl : *rj) {
                                const std::string d = rl["description"].isString() ? ::utils::truncateUtf8(rl["description"].asString(), 50) : std::string{};
                                dbCtx += " [" + d
                                      + " v:" + std::to_string(rl["views_count"].isNumeric() ? rl["views_count"].asInt64() : 0)
                                      + " l:" + std::to_string(rl["likes_count"].isNumeric() ? rl["likes_count"].asInt64() : 0) + "]";
                            }
                        }
                        long long cnt = 0;
                        try { cnt = arow["cnt"].as<long long>(); } catch (...) {}
                        double rev = 0.0;
                        try { rev = arow["rev"].as<double>(); } catch (...) {}
                        dbCtx += " | Orders:" + std::to_string(cnt) + " Rev:" + ::utils::centsToStr(std::llround(rev * 100.0));
                    }
                } else {
                    auto topProds = db->execSqlSync(
                        "SELECT title, price, currency, category, merchant_name "
                        "FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' AND NOT EXISTS (SELECT 1 FROM merchants m WHERE m.id=products.merchant_id AND m.is_banned) "
                        "ORDER BY date_added DESC, id DESC LIMIT 12");
                    if (!topProds.empty()) {
                        dbCtx += " | MarketplaceProducts:";
                        for (const auto& pr : topProds) {
                            dbCtx += " [" + ::utils::truncateUtf8(pr["title"].as<std::string>(), 45)
                                  + " " + ::utils::centsToStr(std::llround(pr["price"].as<double>() * 100.0)) + pr["currency"].as<std::string>()
                                  + " by " + ::utils::truncateUtf8(pr["merchant_name"].as<std::string>(), 30) + "]";
                        }
                    }
                }
                if (dbCtx.size() > 2600) dbCtx = ::utils::truncateUtf8(dbCtx, 2600);
                storeCtx = dbCtx + " | " + storeCtx;
            }
        }
    } catch (const std::exception& e) {
        LOG_WARN << "salesCoach DB enrich failed: " << e.what();
    } catch (...) {
        LOG_WARN << "salesCoach DB enrich failed: unknown exception";
    }
    std::string reply;
    bool is_plan = false;
    {
        std::string lower;
        lower.reserve(msg.size());
        for (unsigned char c : msg) lower.push_back(static_cast<char>(std::tolower(c)));
        is_plan = lower.find("Ø®Ø·Ø©") != std::string::npos ||
                  lower.find("Ø®Ø·Ù‡") != std::string::npos ||
                  lower.find("Ø§Ø³ØªØ±Ø§ØªÙŠØ¬ÙŠØ©") != std::string::npos ||
                  lower.find("Ø§Ø³ØªØ±Ø§ØªÙŠØ¬Ø©") != std::string::npos ||
                  lower.find("Ø®Ø§Ø±Ø·Ø©") != std::string::npos ||
                  lower.find("plan") != std::string::npos;
    }
    if (reply.empty() && g_ai) {
        try { reply = g_ai->chat(msg, histStr, storeCtx); }
        catch (...) { reply.clear(); }
    }
    if (reply.empty()) {
        auto r = ::utils::jsonError("ai_unavailable"); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
    }
    ::utils::JsonBuilder out;
    out.beginObj().strField("reply", reply).boolField("is_business_plan", is_plan).endObj();
    cb(::utils::jsonResponse(std::move(out)));
}
void ModerationController::moderateContentCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    check(req, std::move(cb));
}
void ModerationController::analyzeImagesCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    const std::string uid = userIdOf(req);
    if (uid.empty()) {
        auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    // URL-based vision keeps image bytes out of backend RAM. Admission is heavy
    // because up to 12 images may require four provider calls.
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(), [req, uid](auto&& done) {
        const auto j = ::utils::JsonIn::parseBody(req);
        if (!j || !j->isObject()) {
            auto r = ::utils::jsonError("invalid_json"); r->setStatusCode(k400BadRequest); done(r); return;
        }

        std::string title = (*j).get("title", "").asString();
        std::string category = (*j).get("category", "").asString();
        std::string description = (*j).get("description", "").asString();
        std::string lang = (*j).get("language", "ar").asString();
        if (lang.empty() || lang.size() > 16) lang = "ar";
        if (title.size() > 500) title = ::utils::truncateUtf8(title, 500);
        if (category.size() > 200) category = ::utils::truncateUtf8(category, 200);
        if (description.size() > 4000) description = ::utils::truncateUtf8(description, 4000);

        std::vector<std::string> imageUrls;
        if (j->isMember("image_urls")) {
            const auto& supplied = (*j)["image_urls"];
            if (!supplied.isArray()) {
                auto r = ::utils::jsonError("invalid_image_urls"); r->setStatusCode(k400BadRequest); done(r); return;
            }
            if (supplied.size() > 12) {
                auto r = ::utils::jsonError("too_many_images"); r->setStatusCode(k413RequestEntityTooLarge); done(r); return;
            }
            for (std::size_t i = 0; i < supplied.size(); ++i) {
                if (!supplied[static_cast<int>(i)].isString()) {
                    auto r = ::utils::jsonError("invalid_image_url"); r->setStatusCode(k400BadRequest); done(r); return;
                }
                std::string imageUrl = supplied[static_cast<int>(i)].asString();
                if (imageUrl.empty()) continue;
                if (!::utils::MediaCleanup::isAllowedPublicMediaUrl(imageUrl, false)) {
                    auto r = ::utils::jsonError("invalid_image_url"); r->setStatusCode(k400BadRequest); done(r); return;
                }
                // Local product uploads are allowed by the media validator, but
                // the provider requires an absolute, publicly fetchable URL.
                if (!imageUrl.empty() && imageUrl.front() == '/') {
                    std::string base = ::utils::MediaCleanup::publicBaseUrl();
                    while (!base.empty() && base.back() == '/') base.pop_back();
                    if (base.rfind("https://", 0) != 0) {
                        auto r = ::utils::jsonError("public_image_base_unavailable"); r->setStatusCode(k503ServiceUnavailable); done(r); return;
                    }
                    imageUrl = base + imageUrl;
                }
                if (imageUrl.size() > 2048 || imageUrl.rfind("https://", 0) != 0) {
                    auto r = ::utils::jsonError("invalid_image_url"); r->setStatusCode(k400BadRequest); done(r); return;
                }
                if (std::find(imageUrls.begin(), imageUrls.end(), imageUrl) == imageUrls.end())
                    imageUrls.push_back(std::move(imageUrl));
            }
        }

        // Provider availability BEFORE charging quota, and ONE atomic
        // multi-unit charge (was: a loop of 1-unit charges that could
        // partially consume budget, re-ran the ban check per unit, then
        // checked the provider). The shared "moderation" bucket unifies
        // text+vision Gemini spend per user.
        if (!g_ai) {
            auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable);
            r->addHeader("Retry-After", ::utils::retryAfterFor(::utils::Governor::Class::Heavy)); done(r); return;
        }
        {
            const char* gk = std::getenv("GEMINI_API_KEY");
            if (!gk || !*gk) {
                auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable);
                r->addHeader("Retry-After", ::utils::retryAfterFor(::utils::Governor::Class::Heavy)); done(r); return;
            }
        }
        {
            const int units = imageUrls.empty()
                ? 1
                : static_cast<int>((imageUrls.size() + 2) / 3);
            switch (::utils::aiQuotaCheck(uid, 60, "moderation", units)) {
                case ::utils::AiQuotaResult::Allowed: break;
                case ::utils::AiQuotaResult::NoUser: {
                    auto r = ::utils::jsonError("unauthorized"); r->setStatusCode(k401Unauthorized); done(r); return;
                }
                case ::utils::AiQuotaResult::Suspended:
                    done(::utils::accountSuspendedResponse()); return;
                case ::utils::AiQuotaResult::Exceeded:
                default: {
                    auto r = ::utils::jsonError("ai_quota_exceeded"); r->setStatusCode(k429TooManyRequests); done(r); return;
                }
            }
        }

        // With no images this endpoint intentionally falls back to text-only
        // moderation. The client distinguishes this from a completed image scan
        // using image_count=0 and images_analyzed=false.
        if (imageUrls.empty()) {
            const auto result = g_ai->moderate(title, category, description, lang, 8L);
            if (result.providerFailed) {
                auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable);
                r->addHeader("Retry-After", ::utils::retryAfterFor(::utils::Governor::Class::Heavy)); done(r); return;
            }
            ::utils::JsonBuilder out;
            out.beginObj().boolField("is_safe", result.isSafe).strField("reason", result.reason)
               .key("violations").beginArr();
            if (!result.isSafe && !result.reason.empty()) out.str(result.reason);
            out.endArr().strField("generated_description", result.generatedDescription)
               .numField("confidence_score", 0.75).boolField("evaluated", true).intField("image_count", 0)
               .key("image_urls").beginArr().endArr().boolField("text_evaluated", true)
               .boolField("images_analyzed", false).boolField("images_inspected", false)
               .strField("scope", "text_only").strField("note", "no images supplied; only the text description was moderated").endObj();
            done(::utils::jsonResponse(std::move(out)));
            return;
        }

        bool allSafe = true;
        float minConfidence = 1.0f;
        std::string safeReason;
        std::string unsafeReason;
        std::string generated;
        std::vector<std::string> seenViolations;
        for (std::size_t start = 0; start < imageUrls.size(); start += 3) {
            const std::size_t end = std::min(imageUrls.size(), start + 3);
            const std::vector<std::string> batch(imageUrls.begin() + static_cast<std::ptrdiff_t>(start),
                                                  imageUrls.begin() + static_cast<std::ptrdiff_t>(end));
            const auto result = g_ai->moderateImages(batch, title, category, description, lang, 8L);
            if (result.providerFailed) {
                auto r = ::utils::jsonError("moderation_unavailable"); r->setStatusCode(k503ServiceUnavailable);
                r->addHeader("Retry-After", ::utils::retryAfterFor(::utils::Governor::Class::Heavy)); done(r); return;
            }
            allSafe = allSafe && result.isSafe;
            minConfidence = std::min(minConfidence, result.confidenceScore);
            if (!result.reason.empty()) {
                if (!result.isSafe && unsafeReason.empty()) unsafeReason = result.reason;
                else if (result.isSafe && safeReason.empty()) safeReason = result.reason;
            }
            if (generated.empty() && !result.generatedDescription.empty())
                generated = result.generatedDescription;
            for (const auto& violation : result.violations) {
                if (seenViolations.size() >= 8) break;
                if (std::find(seenViolations.begin(), seenViolations.end(), violation) != seenViolations.end()) continue;
                seenViolations.push_back(violation);
            }
            // First unsafe batch decides: remaining batches only burn quota.
            if (!allSafe) break;
        }

        ::utils::JsonBuilder out;
        out.beginObj().boolField("is_safe", allSafe)
           .strField("reason", unsafeReason.empty() ? safeReason : unsafeReason)
           .key("violations").beginArr();
        for (const auto& v : seenViolations) out.str(v);
        out.endArr().strField("generated_description", ::utils::truncateUtf8(generated, 200))
           .numField("confidence_score", minConfidence).boolField("evaluated", true)
           .intField("image_count", static_cast<long long>(imageUrls.size()))
           .key("image_urls").beginArr();
        for (const auto& url : imageUrls) out.str(url);
        out.endArr().boolField("text_evaluated", true).boolField("images_analyzed", true).boolField("images_inspected", true)
           .strField("scope", "text_and_images").strField("note", "the listing text and every supplied image were inspected").endObj();
        done(::utils::jsonResponse(std::move(out)));
    }, std::move(cb), ::utils::Governor::Class::Heavy);
}
