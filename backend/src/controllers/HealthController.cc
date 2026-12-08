#include "HealthController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/RequestOffload.h"
#include <json/json.h>
#include <chrono>
#include <mutex>
#include <condition_variable>
#include <utility>
#include "../utils/JsonWrite.h"
using namespace drogon;
namespace {
struct ReadinessProbe {
    Json::Value body;
    std::chrono::steady_clock::time_point at{};
    // True while one caller is running the real probe. Other callers wait for
    // it instead of being handed the previous (expired) body.
    bool refreshing = false;
};
std::mutex g_probeMtx;
std::condition_variable g_probeCv;
ReadinessProbe g_probe;
static const auto g_startTime = std::chrono::steady_clock::now();
constexpr auto kProbeTtl = std::chrono::seconds(2);
Json::Value runProbe() {
    Json::Value out;
    out["status"] = "ready";
    out["db"] = "down";
    out["redis"] = false;
    const auto now = std::chrono::steady_clock::now();
    out["uptime_sec"] = static_cast<Json::Int64>(
        std::chrono::duration_cast<std::chrono::seconds>(now - g_startTime).count());
    out["version"] = "1.0.0";
    try {
        out["redis"] = ::utils::RedisCache::instance().probe();
    } catch (...) {}
    auto db = g_db;
    if (!db) {
        try { db = drogon::app().getDbClient(); } catch (...) { db = nullptr; }
    }
    if (db) {
        try {
            auto ping = db->execSqlSync("SELECT 1");
            out["db"] = ping.empty() ? "down" : "up";
        } catch (...) {
            out["db"] = "down";
        }
    }
    const bool dbUp = out["db"].asString() == "up";
    const bool redisUp = out["redis"].asBool();
    out["redis_required"] = false;
    if (!dbUp) out["status"] = "not_ready";
    else if (!redisUp) out["status"] = "degraded";
    return out;
}
drogon::HttpResponsePtr probeResponse() {
    Json::Value out;
    // The timestamp is now published only together with the body it describes.
    // Previously an expired probe faked a fresh timestamp under the mutex, so a
    // concurrent caller could copy the stale body during the ~1 ms window
    // before the real probe finished. Only one caller refreshes at a time; the
    // others wait for the published result and re-check its freshness.
    for (;;) {
        bool refresh = false;
        {
            std::unique_lock<std::mutex> lk(g_probeMtx);
            const bool computed = g_probe.at.time_since_epoch().count() != 0;
            const bool fresh = computed &&
                               (std::chrono::steady_clock::now() - g_probe.at < kProbeTtl);
            if (fresh) {
                out = g_probe.body;
                break;
            }
            if (g_probe.refreshing) {
                g_probeCv.wait(lk, [] { return !g_probe.refreshing; });
                continue;  // re-evaluate freshness after the in-flight probe
            }
            g_probe.refreshing = true;
            refresh = true;
        }
        if (refresh) {
            Json::Value probed;
            try {
                probed = runProbe();
            } catch (...) {
                // Never leave waiters blocked and never publish a half probe.
                probed = Json::Value(Json::objectValue);
                probed["status"] = "not_ready";
                probed["db"] = "down";
                probed["redis"] = false;
            }
            {
                std::lock_guard<std::mutex> lk(g_probeMtx);
                g_probe.body = probed;
                g_probe.at = std::chrono::steady_clock::now();
                g_probe.refreshing = false;
            }
            g_probeCv.notify_all();
            out = std::move(probed);
            break;
        }
    }
    auto r = ::utils::jsonResponse(out);
    if (out["status"].asString() == "not_ready") r->setStatusCode(drogon::k503ServiceUnavailable);
    return r;
}
}
void HealthController::live(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value out;
    out["status"] = "ok";
    cb(::utils::jsonResponse(out));
}
void HealthController::ready(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ::utils::offloadResponse(::utils::WorkerPools::healthPool(), []() {
        return probeResponse();
    }, std::move(cb));
}
void HealthController::health(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    ready(req, std::move(cb));
}
namespace {
std::string sanitizeLinkId(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    for (unsigned char c : raw) {
        if (std::isalnum(c) || c == '-' || c == '_') out.push_back(static_cast<char>(c));
    }
    if (out.size() > 128) out.resize(128);
    return out;
}
drogon::HttpResponsePtr makeDeepLinkLanding(const std::string& kind, const std::string& id, const std::string& title) {
    const std::string safeId = sanitizeLinkId(id);
    const std::string appUri = "ghassanstore://" + kind + "/" + safeId;
    const std::string html =
        "<!doctype html><html lang=\"ar\" dir=\"rtl\"><head><meta charset=\"utf-8\">"
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
        "<title>" + title + " - Ghassanstore</title>"
        "<meta http-equiv=\"refresh\" content=\"0;url=" + appUri + "\">"
        "<style>body{background:#0b0a12;color:#fff;font-family:sans-serif;display:flex;align-items:center;"
        "justify-content:center;min-height:100vh;margin:0;text-align:center}"
        "a{display:inline-block;margin-top:16px;padding:12px 24px;background:#7c3aed;color:#fff;"
        "border-radius:12px;text-decoration:none;font-weight:bold}</style></head>"
        "<body><div><h2>Ghassanstore</h2><p>جاري فتح التطبيق...</p>"
        "<a href=\"" + appUri + "\">فتح في Ghassanstore</a></div>"
        "<script>window.location.replace('" + appUri + "');</script></body></html>";
    auto resp = drogon::HttpResponse::newHttpResponse();
    resp->setStatusCode(drogon::k200OK);
    resp->setContentTypeCode(drogon::CT_TEXT_HTML);
    resp->setBody(html);
    return resp;
}
}
void HealthController::assetLinks(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    Json::Value arr(Json::arrayValue);
    const char* fpEnv = std::getenv("ANDROID_SHA256_FINGERPRINT");
    auto validFingerprint = [](const std::string& s) {
        int hexDigits = 0;
        for (char c : s) {
            if (c == ':') continue;
            const bool hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
            ++hexDigits;
        }
        return hexDigits == 64;  // SHA-256 = 32 bytes
    };
    if (fpEnv && *fpEnv) {
        // Comma-separated list: debug and release certificates can both be
        // listed (the array is part of the App Links verification format).
        std::string list(fpEnv);
        Json::Value fingerprints(Json::arrayValue);
        std::size_t start = 0;
        while (start <= list.size()) {
            const std::size_t comma = list.find(',', start);
            std::string fp = list.substr(start, comma == std::string::npos ? std::string::npos : comma - start);
            const auto first = fp.find_first_not_of(" \t\r\n");
            const auto last = fp.find_last_not_of(" \t\r\n");
            fp = first == std::string::npos ? std::string{} : fp.substr(first, last - first + 1);
            if (!fp.empty()) {
                if (validFingerprint(fp)) fingerprints.append(fp);
                else LOG_WARN << "Ignoring malformed ANDROID_SHA256_FINGERPRINT entry";
            }
            if (comma == std::string::npos) break;
            start = comma + 1;
        }
        if (!fingerprints.empty()) {
            Json::Value entry;
            entry["relation"] = Json::Value(Json::arrayValue);
            entry["relation"].append("delegate_permission/common.handle_all_urls");
            entry["target"]["namespace"] = "android_app";
            entry["target"]["package_name"] = "com.example.ghassanstore";
            entry["target"]["sha256_cert_fingerprints"] = std::move(fingerprints);
            arr.append(entry);
        }
    }
    auto resp = ::utils::jsonResponse(arr);
    cb(resp);
}
void HealthController::shareReel(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    cb(makeDeepLinkLanding("reel", id, "ريلز"));
}
void HealthController::shareProduct(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&& cb, std::string id) {
    cb(makeDeepLinkLanding("product", id, "منتج"));
}
