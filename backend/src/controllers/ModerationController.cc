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
#include <unordered_map>
#include <mutex>
#include <iterator>
#include <chrono>
#include <cctype>
#include "../utils/JsonWrite.h"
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
    if (auto j = req->getJsonObject()) {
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
    if (title.size() > 500) title.resize(500);
    if (cat.size() > 200) cat.resize(200);
    if (desc.size() > 4000) desc.resize(4000);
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
    auto j = req->getJsonObject();
    std::string merchant = j?(*j)["merchant_name"].asString():"";
    int products = j?::utils::asIntClamped((*j)["products_count"], 0, 0, 1000000000):0;
    int reels = j?::utils::asIntClamped((*j)["reels_count"], 0, 0, 1000000000):0;
    int followers = j?::utils::asIntClamped((*j)["followers_count"], 0, 0, 1000000000):0;
    int totalViews = j?::utils::asIntClamped((*j)["total_views"], 0, 0, 2000000000):0;
    int totalLikes = j?::utils::asIntClamped((*j)["total_likes"], 0, 0, 2000000000):0;
    std::string language = j?(*j)["language"].asString():"";
    std::string msg = j?(*j)["message"].asString():"";
    if (merchant.size() > 200) merchant.resize(200);
    if (msg.size() > 4000) msg.resize(4000);
    if (language.size() > 60) language.resize(60);
    Json::Value groqHist(Json::arrayValue);
    if (j && (*j).isMember("history") && (*j)["history"].isArray()) {
        const auto& h = (*j)["history"];
        const size_t start = h.size() > 12 ? h.size() - 12 : 0;
        for (size_t i = start; i < h.size(); ++i) {
            const auto& turn = h[(Json::ArrayIndex)i];
            std::string sender = turn.get("sender","user").asString();
            std::string content = turn.get("message","").asString();
            if (content.size() > 1000) content.resize(1000);
            if (content.empty()) continue;
            Json::Value m;
            m["role"] = (sender == "assistant" || sender == "ai") ? "assistant" : "user";
            m["content"] = content;
            groqHist.append(std::move(m));
        }
    }
    thread_local Json::StreamWriterBuilder hwb; hwb["indentation"]="";
    std::string histStr = Json::writeString(hwb, groqHist);
    std::string storeCtx = "Merchant: " + merchant +
        " | products:" + std::to_string(products) +
        " reels:" + std::to_string(reels) +
        " followers:" + std::to_string(followers) +
        " total_views:" + std::to_string(totalViews) +
        " total_likes:" + std::to_string(totalLikes) +
        " language:" + (language.empty() ? "ar" : language);
    auto appendItems = [&](const char* key, const char* label, int maxItems) {
        if (!j || !(*j).isMember(key) || !(*j)[key].isArray()) return;
        const auto& arr = (*j)[key];
        std::string s = std::string(" ") + label + ":";
        int n = 0;
        for (Json::ArrayIndex i = 0; i < arr.size() && n < maxItems; ++i) {
            const auto& it = arr[i];
            std::string t = it.get("title", it.get("description", "")).asString();
            if (t.empty()) continue;
            if (t.size() > 80) t.resize(80);
            s += " [" + std::to_string(++n) + "] " + t;
            if (it.isMember("price")) {
                try { s += " " + std::to_string(it["price"].asDouble()) + " " + it.get("currency","").asString(); } catch (...) {}
            }
            if (it.isMember("category")) {
                std::string c = it["category"].asString();
                if (!c.empty()) { if (c.size() > 30) c.resize(30); s += " (" + c + ")"; }
            }
            if (it.isMember("description") && it.isMember("title")) {
                std::string d = it["description"].asString();
                if (!d.empty()) { if (d.size() > 80) d.resize(80); s += " - " + d; }
            }
            if (it.isMember("views")) { s += " views:" + std::to_string(::utils::asIntClamped(it["views"], 0, 0, 2000000000)); }
            if (it.isMember("likes")) { s += " likes:" + std::to_string(::utils::asIntClamped(it["likes"], 0, 0, 2000000000)); }
            if (s.size() > 1500) break;
        }
        if (n > 0 && storeCtx.size() + s.size() < 1900) storeCtx += s;
    };
    appendItems("products", "Products", 10);
    appendItems("reels", "Reels", 10);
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
    auto j = req->getJsonObject();
    std::string msg = j?(*j)["message"].asString():"";
    std::string storeCtx = j?(*j)["store_context"].asString():"";
    std::string history = "[]";
    if (j && (*j).isMember("history")) {
        const auto& h = (*j)["history"];
        if (h.isArray()) {
            thread_local Json::StreamWriterBuilder wb; wb["indentation"]="";
            history = Json::writeString(wb, h);
            if (history.size() > 16000) history.resize(16000);
        } else if (h.isString()) {
            history = h.asString();
            if (history.empty()) history = "[]";
            if (history.size() > 16000) history.resize(16000);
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
    if (!requireAuth(req)) { Json::Value e; e["error"]="unauthorized"; auto r=::utils::jsonResponse(e); r->setStatusCode(k401Unauthorized); cb(r); return; }
    // The quota probe is a blocking Redis round-trip, so it must run on the
    // worker thread and never on a Drogon I/O thread.
    ::utils::offloadCallback(::utils::WorkerPools::aiPool(), [req](auto&& done) {
        if (!aiQuotaAllow(req, done, 60, "analyze_images")) return;
        auto j = req->getJsonObject();
        Json::Value urls(Json::arrayValue);
        int count = 0;
        if (j && (*j).isMember("image_urls") && (*j)["image_urls"].isArray()) {
            for (Json::ArrayIndex i = 0; i < (*j)["image_urls"].size() && i < 12; ++i) {
                const Json::Value& u = (*j)["image_urls"][i];
                if (!u.isString()) continue;
                const std::string s = u.asString();
                if (!::utils::MediaCleanup::isAllowedMediaUrl(s, false)) continue;
                urls.append(s);
                ++count;
            }
        }
        std::string desc;
        if (j && (*j).isMember("description") && (*j)["description"].isString()) desc = (*j)["description"].asString();
        Json::Value out;
        services::ModerationResult r;
        if (g_groq) r = g_groq->moderate("تحليل صور", "", desc, "ar");
        else { r.providerFailed = true; r.reason = "moderation provider unavailable"; }
        out["is_safe"] = r.isSafe;
        out["reason"] = r.reason;
        out["generated_description"] = r.generatedDescription;
        out["evaluated"] = !r.providerFailed;
        out["image_count"] = count;
        out["image_urls"] = urls;
        out["text_evaluated"] = !r.providerFailed;
        out["images_analyzed"] = false;
        out["images_inspected"] = false;
        out["scope"] = "text_only";
        out["note"] = count > 0 ? "image bytes are not inspected by this endpoint; only the text description was moderated" : "no image urls received; only the text description was moderated";
        done(::utils::jsonResponse(out));
    }, std::move(cb), ::utils::Governor::Class::Heavy);
}
