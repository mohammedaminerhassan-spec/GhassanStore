#include "ModerationController.h"
#include <drogon/drogon.h>
#include "../services/GroqService.h"
#include "../utils/WorkerPools.h"
#include "../utils/RequestOffload.h"
#include "../utils/Globals.h"
#include "../utils/AuthGuard.h"
#include "../utils/MediaCleanup.h"
#include "../utils/JwtUtil.h"
#include "../utils/Cache.h"
#include <json/json.h>
#include <algorithm>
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
bool requireAuth(const HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0 || !g_jwt) return false;
    return !g_jwt->verifyAccessToken(auth.substr(7)).empty();
}
std::string userIdOf(const HttpRequestPtr& req) {
    std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0 || !g_jwt) return {};
    return g_jwt->verifyAccessToken(auth.substr(7));
}
class AiQuota {
public:
    bool allow(const std::string& userId, int cap) {
        if (userId.empty()) return false;
        const long day = std::chrono::duration_cast<std::chrono::hours>(
            std::chrono::system_clock::now().time_since_epoch()).count() / 24;
        std::lock_guard<std::mutex> lk(mtx_);
        if (counts_.size() >= 50000) {
            purgeLocked(day);
            if (counts_.size() >= 50000)
                counts_.erase(counts_.begin(),
                              std::next(counts_.begin(),
                                        static_cast<long>(counts_.size() / 4)));
        }
        auto& e = counts_[userId];
        if (e.day != day) { e.day = day; e.n = 0; }
        if (e.n >= cap) return false;
        ++e.n;
        return true;
    }
private:
    void purgeLocked(long day) {
        for (auto it = counts_.begin(); it != counts_.end();) {
            if (it->second.day != day) it = counts_.erase(it);
            else ++it;
        }
    }
    struct Entry { long day{-1}; int n{0}; };
    std::mutex mtx_;
    std::unordered_map<std::string, Entry> counts_;
};
// The callback is taken by value on purpose: the quota check is also called
// from inside an offload callback, where the argument is a temporary built
// from the worker's lambda. A non-const lvalue reference cannot bind to
// that temporary, which is what broke the build.
bool aiQuotaAllow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)> cb,
                  int cap = 200, const std::string& endpoint = "chat") {
    static AiQuota quota;
    long long n = 0;
    const std::string uid = userIdOf(req);
    if (!uid.empty() && !::utils::callerActive(uid)) {
        cb(::utils::accountSuspendedResponse());
        return false;
    }
    if (!uid.empty()) {
        const std::string key = "ai:quota:" + endpoint + ":" + uid;
        if (::utils::RedisCache::instance().incrWithTtl(key, 86400, n) && n <= cap)
            return true;
        if (n > cap) {
            Json::Value e; e["error"] = "ai_quota_exceeded";
            auto r = ::utils::jsonResponse(e);
            r->setStatusCode(k429TooManyRequests);
            cb(r);
            return false;
        }
    }
    if (quota.allow(uid, cap)) return true;
    Json::Value e; e["error"] = "ai_quota_exceeded";
    auto r = ::utils::jsonResponse(e);
    r->setStatusCode(k429TooManyRequests);
    cb(r);
    return false;
}
}
void ModerationController::check(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ checkBlocking(req, std::move(workerCb)); },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ModerationController::checkBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!aiQuotaAllow(req, cb, 60, "check")) return;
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
    if (!g_groq) {
        Json::Value e; e["error"] = "moderation_unavailable";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable);
        cb(r); return;
    }
    services::ModerationResult r;
    if (g_groq) r = g_groq->moderate(title, cat, desc, lang);
    Json::Value out;
    out["evaluated"] = !r.providerFailed;
    if (r.providerFailed) {
        out["is_safe"] = false;
        out["verdict"] = "unavailable";
    } else {
        out["is_safe"] = r.isSafe;
        out["verdict"] = r.isSafe ? "safe" : "unsafe";
    }
    out["reason"]=r.reason;
    out["generated_description"]=r.generatedDescription;
    cb(::utils::jsonResponse(out));
}
void ModerationController::salesCoach(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ salesCoachBlocking(req, std::move(workerCb)); },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ModerationController::salesCoachBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!aiQuotaAllow(req, cb, 200, "chat")) return;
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
    Json::Value groqHist(Json::arrayValue);
    if (j && (*j).isMember("history") && (*j)["history"].isArray()) {
        const auto& h = (*j)["history"];
        const size_t start = h.size() > 12 ? h.size() - 12 : 0;
        for (size_t i = start; i < h.size(); ++i) {
            const auto& turn = h[(Json::ArrayIndex)i];
            std::string sender = turn.get("sender","user").asString();
            std::string content = turn.get("message","").asString();
            if (content.size() > 1000) content = ::utils::truncateUtf8(content, 1000);
            if (content.empty()) continue;
            Json::Value m;
            m["role"] = (sender == "assistant" || sender == "ai") ? "assistant" : "user";
            m["content"] = content;
            groqHist.append(std::move(m));
        }
    }
    std::string histStr = ::utils::jsonString(groqHist);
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
        for (Json::ArrayIndex i = 0; i < arr.size() && n < maxItems; ++i) {
            const auto& it = arr[i];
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
        const std::string uid = userIdOf(req);
        auto db = g_db ? g_db : drogon::app().getDbClient();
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
                    if (!desc.empty()) dbCtx += " | store_desc=" + desc.substr(0, 200);
                    if (!addr.empty()) dbCtx += " | store_addr=" + addr.substr(0, 120);
                    auto prods = db->execSqlSync(
                        "SELECT title, price, currency, category, quantity "
                        "FROM products WHERE merchant_id=$1 AND is_deleted=false "
                        "ORDER BY date_added DESC LIMIT 12", uid);
                    if (!prods.empty()) {
                        dbCtx += " | MyProducts:";
                        for (const auto& pr : prods) {
                            dbCtx += " [" + pr["title"].as<std::string>().substr(0, 50) + " "
                                  + std::to_string(pr["price"].as<double>()) + pr["currency"].as<std::string>()
                                  + " qty:" + std::to_string(pr["quantity"].as<int>()) + "]";
                        }
                    }
                    auto rls = db->execSqlSync(
                        "SELECT description, views, likes FROM reels WHERE merchant_id=$1 AND is_deleted=false "
                        "ORDER BY date_added DESC LIMIT 8", uid);
                    if (!rls.empty()) {
                        dbCtx += " | MyReels:";
                        for (const auto& rl : rls) {
                            dbCtx += " [" + rl["description"].as<std::string>().substr(0, 50)
                                  + " v:" + std::to_string(rl["views"].as<long long>())
                                  + " l:" + std::to_string(rl["likes"].as<int>()) + "]";
                        }
                    }
                    try {
                        auto ords = db->execSqlSync(
                            "SELECT COUNT(*) AS cnt, COALESCE(SUM(total_price),0) AS rev FROM orders WHERE seller_id=$1", uid);
                        if (!ords.empty()) {
                            dbCtx += " | Orders:" + std::to_string(ords[0]["cnt"].as<long long>())
                                  + " Rev:" + std::to_string(ords[0]["rev"].as<double>());
                        }
                    } catch (...) {}
                } else {
                    auto topProds = db->execSqlSync(
                        "SELECT title, price, currency, category, merchant_name "
                        "FROM products WHERE is_deleted=false AND is_visible=true AND moderation_status='approved' "
                        "ORDER BY likes DESC, date_added DESC LIMIT 12");
                    if (!topProds.empty()) {
                        dbCtx += " | MarketplaceProducts:";
                        for (const auto& pr : topProds) {
                            dbCtx += " [" + pr["title"].as<std::string>().substr(0, 45)
                                  + " " + std::to_string(pr["price"].as<double>()) + pr["currency"].as<std::string>()
                                  + " by " + pr["merchant_name"].as<std::string>().substr(0, 30) + "]";
                        }
                    }
                }
                if (dbCtx.size() > 2600) dbCtx = ::utils::truncateUtf8(dbCtx, 2600);
                storeCtx = dbCtx + " | " + storeCtx;
            }
        }
    } catch (...) {}
    if (msg.empty()) {
        Json::Value e; e["error"]="message_required";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); cb(r); return;
    }
    std::string reply;
    bool is_plan = false;
    {
        std::string lower;
        lower.reserve(msg.size());
        for (unsigned char c : msg) lower.push_back(static_cast<char>(std::tolower(c)));
        is_plan = lower.find("خطة") != std::string::npos ||
                  lower.find("خطه") != std::string::npos ||
                  lower.find("استراتيجية") != std::string::npos ||
                  lower.find("استراتيجة") != std::string::npos ||
                  lower.find("خارطة") != std::string::npos ||
                  lower.find("plan") != std::string::npos;
    }
    if (reply.empty() && g_groq) {
        try { reply = g_groq->chat(msg, histStr, storeCtx); }
        catch (...) { reply.clear(); }
    }
    if (reply.empty()) {
        Json::Value e; e["error"]="ai_unavailable";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
    }
    Json::Value out; out["reply"]=reply;
    out["is_business_plan"]=is_plan;
    cb(::utils::jsonResponse(out));
}
void ModerationController::groqChat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"]="unauthorized";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(),
        [req](auto&& workerCb){ groqChatBlocking(req, std::move(workerCb)); },
        std::move(cb), ::utils::Governor::Class::Heavy);
}
void ModerationController::groqChatBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!aiQuotaAllow(req, cb, 200, "chat")) return;
    if (!g_groq) {
        Json::Value e; e["error"]="ai_unavailable";
        auto r=::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); cb(r); return;
    }
    auto j = ::utils::JsonIn::parseBody(req);
    std::string msg = j?(*j)["message"].asString():"";
    if (msg.size() > 4000) msg.resize(::utils::utf8SafeCut(msg, 4000));
    std::string storeCtx = j?(*j)["store_context"].asString():"";
    if (storeCtx.size() > 2000) storeCtx.resize(::utils::utf8SafeCut(storeCtx, 2000));
    std::string history = "[]";
    if (j && (*j).isMember("history")) {
        const auto& h = (*j)["history"];
        if (h.isArray()) {
            history = ::utils::jsonString(h.toValue());
            if (history.size() > 16000) history = ::utils::truncateUtf8(history, 16000);
        } else if (h.isString()) {
            history = h.asString();
            if (history.empty()) history = "[]";
            if (history.size() > 16000) history = ::utils::truncateUtf8(history, 16000);
        }
    }
    std::string reply = g_groq->chat(msg, history, storeCtx);
    Json::Value out; out["reply"]=reply;
    cb(::utils::jsonResponse(out));
}
void ModerationController::moderateContentCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    check(req, std::move(cb));
}
void ModerationController::analyzeImagesCompat(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb) {
    if (!requireAuth(req)) {
        Json::Value e; e["error"] = "unauthorized";
        auto r = ::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return;
    }
    // URL-based vision keeps image bytes out of backend RAM. Admission is heavy
    // because up to 12 images may require four provider calls.
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(), [req](auto&& done) {
        if (!aiQuotaAllow(req, done, 60, "analyze_images")) return;
        const auto j = ::utils::JsonIn::parseBody(req);
        if (!j || !j->isObject()) {
            Json::Value e; e["error"] = "invalid_json";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); done(r); return;
        }

        std::string title = (*j).get("title", "").asString();
        std::string category = (*j).get("category", "").asString();
        std::string description = (*j).get("description", "").asString();
        if (title.size() > 500) title = ::utils::truncateUtf8(title, 500);
        if (category.size() > 200) category = ::utils::truncateUtf8(category, 200);
        if (description.size() > 4000) description = ::utils::truncateUtf8(description, 4000);

        std::vector<std::string> imageUrls;
        if (j->isMember("image_urls")) {
            const auto& supplied = (*j)["image_urls"];
            if (!supplied.isArray()) {
                Json::Value e; e["error"] = "invalid_image_urls";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); done(r); return;
            }
            if (supplied.size() > 12) {
                Json::Value e; e["error"] = "too_many_images";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k413RequestEntityTooLarge); done(r); return;
            }
            for (Json::ArrayIndex i = 0; i < supplied.size(); ++i) {
                if (!supplied[i].isString()) {
                    Json::Value e; e["error"] = "invalid_image_url";
                    auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); done(r); return;
                }
                std::string imageUrl = supplied[i].asString();
                if (imageUrl.empty()) continue;
                if (!::utils::MediaCleanup::isAllowedPublicMediaUrl(imageUrl, false)) {
                    Json::Value e; e["error"] = "invalid_image_url";
                    auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); done(r); return;
                }
                // Local product uploads are allowed by the media validator, but
                // the provider requires an absolute, publicly fetchable URL.
                if (!imageUrl.empty() && imageUrl.front() == '/') {
                    std::string base = ::utils::MediaCleanup::publicBaseUrl();
                    while (!base.empty() && base.back() == '/') base.pop_back();
                    if (base.rfind("https://", 0) != 0) {
                        Json::Value e; e["error"] = "public_image_base_unavailable";
                        auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable); done(r); return;
                    }
                    imageUrl = base + imageUrl;
                }
                if (imageUrl.size() > 2048 || imageUrl.rfind("https://", 0) != 0) {
                    Json::Value e; e["error"] = "invalid_image_url";
                    auto r = ::utils::jsonResponse(e); r->setStatusCode(k400BadRequest); done(r); return;
                }
                if (std::find(imageUrls.begin(), imageUrls.end(), imageUrl) == imageUrls.end())
                    imageUrls.push_back(std::move(imageUrl));
            }
        }

        if (!g_groq) {
            Json::Value e; e["error"] = "moderation_unavailable";
            auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable);
            r->addHeader("Retry-After", "30"); done(r); return;
        }

        // With no images this endpoint intentionally falls back to text-only
        // moderation. The client distinguishes this from a completed image scan
        // using image_count=0 and images_analyzed=false.
        if (imageUrls.empty()) {
            const auto result = g_groq->moderate(title, category, description, "ar", 8L);
            if (result.providerFailed) {
                Json::Value e; e["error"] = "moderation_unavailable";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable);
                r->addHeader("Retry-After", "30"); done(r); return;
            }
            Json::Value out;
            out["is_safe"] = result.isSafe;
            out["reason"] = result.reason;
            out["violations"] = Json::Value(Json::arrayValue);
            if (!result.isSafe && !result.reason.empty()) out["violations"].append(result.reason);
            out["generated_description"] = result.generatedDescription;
            out["confidence_score"] = 0.75;
            out["evaluated"] = true;
            out["image_count"] = 0;
            out["image_urls"] = Json::Value(Json::arrayValue);
            out["text_evaluated"] = true;
            out["images_analyzed"] = false;
            out["images_inspected"] = false;
            out["scope"] = "text_only";
            out["note"] = "no images supplied; only the text description was moderated";
            done(::utils::jsonResponse(out));
            return;
        }

        bool allSafe = true;
        float minConfidence = 1.0f;
        std::string safeReason;
        std::string unsafeReason;
        std::string generated = description;
        Json::Value violations(Json::arrayValue);
        std::vector<std::string> seenViolations;
        for (std::size_t start = 0; start < imageUrls.size(); start += 3) {
            const std::size_t end = std::min(imageUrls.size(), start + 3);
            const std::vector<std::string> batch(imageUrls.begin() + static_cast<std::ptrdiff_t>(start),
                                                  imageUrls.begin() + static_cast<std::ptrdiff_t>(end));
            const auto result = g_groq->moderateImages(batch, title, category, description, "ar", 8L);
            if (result.providerFailed) {
                Json::Value e; e["error"] = "moderation_unavailable";
                auto r = ::utils::jsonResponse(e); r->setStatusCode(k503ServiceUnavailable);
                r->addHeader("Retry-After", "30"); done(r); return;
            }
            allSafe = allSafe && result.isSafe;
            minConfidence = std::min(minConfidence, result.confidenceScore);
            if (!result.reason.empty()) {
                if (!result.isSafe && unsafeReason.empty()) unsafeReason = result.reason;
                else if (result.isSafe && safeReason.empty()) safeReason = result.reason;
            }
            if (generated == description && !result.generatedDescription.empty())
                generated = result.generatedDescription;
            for (const auto& violation : result.violations) {
                if (seenViolations.size() >= 8) break;
                if (std::find(seenViolations.begin(), seenViolations.end(), violation) != seenViolations.end()) continue;
                seenViolations.push_back(violation);
                violations.append(violation);
            }
        }

        Json::Value out;
        out["is_safe"] = allSafe;
        out["reason"] = unsafeReason.empty() ? safeReason : unsafeReason;
        out["violations"] = violations;
        out["generated_description"] = ::utils::truncateUtf8(generated, 200);
        out["confidence_score"] = minConfidence;
        out["evaluated"] = true;
        out["image_count"] = static_cast<Json::UInt>(imageUrls.size());
        out["image_urls"] = Json::Value(Json::arrayValue);
        for (const auto& url : imageUrls) out["image_urls"].append(url);
        out["text_evaluated"] = true;
        out["images_analyzed"] = true;
        out["images_inspected"] = true;
        out["scope"] = "text_and_images";
        out["note"] = "the listing text and every supplied image were inspected";
        done(::utils::jsonResponse(out));
    }, std::move(cb), ::utils::Governor::Class::Heavy);
}
