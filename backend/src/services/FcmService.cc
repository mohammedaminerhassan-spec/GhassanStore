#include "FcmService.h"
#include "../utils/JsonIn.h"
#include "../utils/JsonWrite.h"
#include "../utils/TextUtil.h"
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/ApiUtil.h"
#include "../utils/WorkerPools.h"
#include <drogon/drogon.h>
#include <openssl/evp.h>
#include <openssl/bio.h>
#include <openssl/pem.h>
#include <chrono>
#include <fstream>
#include <iterator>
#include <memory>
#include <thread>
#include <vector>
#include <algorithm>
namespace services {
namespace {
const char* channelIdFor(const std::string& type) {
    if (type == "call_incoming") return "calls";
    if (type == "message" || type == "new_message" || type == "chat") return "messages";
    if (type == "comment" || type == "like" || type == "social") return "social";
    if (type == "follow") return "follows";
    return "social";
}
// Without a click_action the SDK renders the notification itself when the app
// is backgrounded and onMessageReceived never runs, so the client's
// contentIntent (conversation_id / reel_id / peer_id) was built but discarded
// and every tap just opened MainActivity on Home. Routing the tap back through
// the messaging service carries the data payload as intent extras, which
// MainActivity.handleNotificationDeepLink already understands.
const char* clickActionFor(const std::string& type) {
    if (type == "message" || type == "new_message" || type == "chat") return "OPEN_CHAT";
    if (type == "follow") return "OPEN_FOLLOW";
    // Comment/like pushes carry reel_id in their extra data.
    if (type == "reel" || type == "comment" || type == "like") return "OPEN_REEL";
    if (type == "product") return "OPEN_PRODUCT";
    if (type == "order") return "OPEN_ORDERS";
    return "";
}
// Adds flattened string fields into the currently-open `data` object.
// Callers already emit "type" (and, for regular messages, "title"/"body")
// into the same object; extra keys with those names must be skipped or the
// payload would carry duplicate JSON keys with caller-controlled values
// winning over the routing fields.
void flattenExtraData(const std::string& extraJson, ::utils::JsonBuilder& data, bool reserveTitleBody) {
    if (extraJson.empty() || extraJson.size() > 4096) return;
    const auto extra = ::utils::JsonIn::parse(extraJson);
    if (!extra || !extra->isObject()) return;
    // Flattened-size cap: per-value truncation (256B) alone still allowed
    // dozens of fields to emit a multi-KB data payload. Bound the TOTAL
    // flattened size; later fields are dropped once the budget is spent.
    constexpr size_t kMaxFlattenedBytes = 2048;
    size_t flattenedBytes = 0;
    for (auto& [k, v] : extra->members()) {
        if (k.size() > 64) continue;
        if (k == "type") continue;
        if (reserveTitleBody && (k == "title" || k == "body")) continue;
        std::string s;
        if (v.isString()) s = v.asString();
        else if (v.isBool()) s = v.asBool() ? "true" : "false";
        else if (v.isIntegral()) s = std::to_string(v.asInt64());
        else if (v.isDouble()) s = std::to_string(v.asDouble());
        else if (v.isNull()) s.clear();
        else {
            s = v.toJsonString();
        }
        s = ::utils::truncateUtf8(s, 256);
        const size_t cost = k.size() + s.size() + 8;
        if (flattenedBytes + cost > kMaxFlattenedBytes) break;
        flattenedBytes += cost;
        data.strField(k, s);
    }
}
std::string buildMessage(const std::string& token, const std::string& title,
                         const std::string& body, const std::string& type,
                         const std::string& extraJson) {
    const std::string truncTitle = ::utils::truncateUtf8(title, 200);
    const std::string truncBody = ::utils::truncateUtf8(body, 500);
    ::utils::JsonBuilder msg;
    msg.beginObj().key("message").beginObj().strField("token", token)
       .key("notification").beginObj().strField("title", truncTitle).strField("body", truncBody).endObj()
       .key("data").beginObj().strField("type", ::utils::truncateUtf8(type, 64));
    flattenExtraData(extraJson, msg, true);
    // Foreground deliveries never render the notification payload, so the
    // service only sees the data map; mirror title/body there as well.
    msg.strField("title", truncTitle).strField("body", truncBody).endObj()
       .key("android").beginObj().strField("priority", "HIGH")
       .key("notification").beginObj().strField("channel_id", channelIdFor(type));
    const char* clickAction = clickActionFor(type);
    if (clickAction && *clickAction) {
        msg.strField("click_action", clickAction);
    }
    msg.endObj().endObj().endObj().endObj();
    return msg.take();
}
std::string buildCallDataOnlyMessage(const std::string& token,
                                     const std::string& extraJson) {
    ::utils::JsonBuilder msg;
    msg.beginObj().key("message").beginObj().strField("token", token)
       .key("data").beginObj().strField("type", "call_incoming");
    flattenExtraData(extraJson, msg, false);
    msg.endObj()
       .key("android").beginObj().strField("priority", "HIGH").boolField("direct_boot_ok", true).endObj()
       .key("apns").beginObj().key("headers").beginObj().strField("apns-priority", "10").endObj()
       .key("payload").beginObj().key("aps").beginObj().intField("content-available", 1).endObj().endObj().endObj()
       .endObj().endObj();
    return msg.take();
}
// FCM v1 reports a dead registration token as HTTP 404 with
// error.status="UNREGISTERED" (and a details[].errorCode of "UNREGISTERED").
// A bare 404/410 can also mean a wrong project/sender configuration, which
// must NOT prune every row. Parse the body and prune only on the explicit
// UNREGISTERED status.
bool isUnregisteredFcmError(const std::string& body) {
    if (body.empty()) return false;
    const auto j = ::utils::JsonIn::parse(body);
    if (!j || !j->isObject()) return false;
    const auto err = (*j)["error"];
    if (!err.isObject()) return false;
    if (err.get("status", "").asStringSafe() == "UNREGISTERED") return true;
    if (err.get("errorCode", err.get("code", "")).asStringSafe() == "UNREGISTERED") return true;
    const auto details = err["details"];
    if (details.isArray()) {
        for (const auto& d : details) {
            if (d.isObject() && d.get("errorCode", "").asStringSafe() == "UNREGISTERED") return true;
        }
    }
    return false;
}
void pruneStaleToken(const std::string& token) {
    // Never log any part of the device token - it is a push credential.
    LOG_WARN << "FCM stale token detected, scheduling removal (len=" << token.size() << ")";
    if (!::utils::WorkerPools::metricsPool().enqueue([token] {
            try {
                auto db = ::utils::resolveDb();
                if (db) db->execSqlSync("DELETE FROM push_tokens WHERE token=$1", token);
            } catch (const std::exception& e) {
                LOG_WARN << "FCM stale token cleanup failed: " << e.what();
            } catch (...) {}
        })) {
        LOG_WARN << "FCM stale token cleanup dropped (metricsPool saturated)";
    }
}
}
FcmService::FcmService(std::string projectId, std::string serviceAccountJson)
    : projectId_(std::move(projectId)),
      sa_(parseServiceAccountOnce(serviceAccountJson)),
      http_(std::make_unique<::utils::HttpClient>()) {
}
FcmService::ServiceAccount FcmService::parseServiceAccountOnce(const std::string& rawJsonOrPath) {
    ServiceAccount out;
    try {
        auto sa = utils::JsonIn::parse(rawJsonOrPath);
        if (!sa) {
            std::ifstream f(rawJsonOrPath);
            if (f) {
                std::string text((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
                sa = utils::JsonIn::parse(text);
            }
        }
        if (sa) {
            out.clientEmail = (*sa).get("client_email","").asString();
            out.privateKey = (*sa).get("private_key","").asString();
        }
        out.ok = !out.clientEmail.empty() && !out.privateKey.empty();
    } catch (...) { out.ok = false; }
    return out;
}
std::string FcmService::getAccessToken() {
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty() && tokenExpiry_ > now + 60) return cachedToken_; }
    {
        std::unique_lock<std::mutex> lk(refreshMtx_);
        if (!refreshing_.load(std::memory_order_acquire)) {
            refreshing_.store(true, std::memory_order_release);
            lk.unlock();
            std::string result;
            try {
                result = refreshAccessTokenNow();
            } catch (...) { result = ""; }
            {
                std::lock_guard<std::mutex> wlk(refreshMtx_);
                refreshing_.store(false, std::memory_order_release);
            }
            refreshCv_.notify_all();
            return result;
        }
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(20);
        while (refreshing_.load(std::memory_order_acquire)) {
            if (refreshCv_.wait_until(lk, deadline) == std::cv_status::timeout) break;
        }
    }
    // Waiters must re-check expiry too: returning any non-empty cached token
    // handed out an expired credential for up to the full refresh window.
    const long nowAfterWait = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty() && tokenExpiry_ > nowAfterWait + 60) return cachedToken_; }
    return "";
}
std::string FcmService::refreshAccessTokenNow() {
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty() && tokenExpiry_ > now + 60) return cachedToken_; }
    if (!sa_.ok) return "";
    const std::string& client_email = sa_.clientEmail;
    const std::string& private_key = sa_.privateKey;
    if (client_email.empty() || private_key.empty()) return "";
    ::utils::JsonBuilder headerB;
    headerB.beginObj().strField("alg", "RS256").strField("typ", "JWT").endObj();
    ::utils::JsonBuilder payloadB;
    payloadB.beginObj().strField("iss", client_email)
            .strField("scope", "https://www.googleapis.com/auth/firebase.messaging")
            .strField("aud", "https://oauth2.googleapis.com/token")
            .intField("iat", now).intField("exp", now + 3600).endObj();
    std::string encH = ::utils::JwtUtil::base64UrlEncode(headerB.take());
    std::string encP = ::utils::JwtUtil::base64UrlEncode(payloadB.take());
    std::string signing = encH + "." + encP;
    std::unique_ptr<BIO, decltype(&BIO_free)> bio(BIO_new_mem_buf(private_key.data(), (int)private_key.size()), BIO_free);
    if (!bio) return "";
    EVP_PKEY* rawPkey = PEM_read_bio_PrivateKey(bio.get(), nullptr, nullptr, nullptr);
    if (!rawPkey) return "";
    std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)> pkey(rawPkey, EVP_PKEY_free);
    std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> ctx(EVP_MD_CTX_new(), EVP_MD_CTX_free);
    if (!ctx) return "";
    if (EVP_DigestSignInit(ctx.get(), nullptr, EVP_sha256(), nullptr, pkey.get()) != 1) return "";
    if (EVP_DigestSignUpdate(ctx.get(), signing.data(), signing.size()) != 1) return "";
    size_t sigLen=0;
    if (EVP_DigestSignFinal(ctx.get(), nullptr, &sigLen) != 1) return "";
    std::string sig; sig.resize(sigLen);
    if (EVP_DigestSignFinal(ctx.get(), reinterpret_cast<unsigned char*>(sig.data()), &sigLen) != 1) return "";
    sig.resize(sigLen);
    std::string encSig = ::utils::JwtUtil::base64UrlEncode(sig);
    std::string jwt = signing + "." + encSig;
    std::string body = "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + jwt;
    std::vector<std::string> hdrs = {"Content-Type: application/x-www-form-urlencoded"};
    auto resp = http_->postJsonWithHeaders("https://oauth2.googleapis.com/token", body, hdrs);
    if (resp.code != 200) {
        LOG_WARN << "FCM token refresh failed: HTTP " << resp.code << " err=" << resp.error;
        return "";
    }
    const auto j = utils::JsonIn::parse(resp.body);
    if (!j) return "";
    std::string freshToken;
    long long expiresIn = 3600;
    try {
        if (j->isMember("access_token") && (*j)["access_token"].isString()) freshToken = (*j)["access_token"].asString();
        if (j->isMember("expires_in") && (*j)["expires_in"].isNumeric()) expiresIn = (*j)["expires_in"].asInt64();
    } catch (...) { return ""; }
    if (freshToken.empty()) return "";
    if (expiresIn < 300) expiresIn = 300;
    if (expiresIn > 86400) expiresIn = 86400;
    { std::lock_guard<std::mutex> lk(tokenMtx_); cachedToken_ = freshToken; tokenExpiry_ = now + expiresIn; return cachedToken_; }
}
bool FcmService::sendBatch(const std::vector<std::string>& tokens, const std::string& title,
                           const std::string& body, const std::string& type,
                           const std::string& extraJson) {
    if (tokens.empty() || projectId_.empty()) return false;
    std::string access = getAccessToken();
    if (access.empty()) return false;
    const std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";
    std::atomic<size_t> delivered{0};
    std::atomic<bool> anyOk{false};
    std::atomic<bool> didRefresh{false};
    // Shared access token for concurrent senders; refreshed at most once
    // per batch under accessMtx (getAccessToken has its own locking).
    std::mutex accessMtx;
    std::string accessToken = access;

    std::vector<std::string> validTokens;
    validTokens.reserve(tokens.size());
    for (const auto& t : tokens) {
        if (!t.empty() && t.size() <= 4096) {
            validTokens.push_back(t);
        }
    }
    if (validTokens.empty()) return false;

    // FCM targets are per-device, so a batch is N independent sends. Run
    // them concurrently with a bounded fan-out: sequentially, one slow
    // Google outage (8s x 2 attempts x tokens) starved the notification
    // pool. HttpClient handles are thread-local and
    // getAccessToken/pruneStaleToken are already thread-safe.
    auto sendOne = [&](const std::string& t) {
      try {
        const std::string bodyStr = buildMessage(t, title, body, type, extraJson);
        for (int attempt = 0; attempt < 2; ++attempt) {
            std::string curAccess;
            { std::lock_guard<std::mutex> lk(accessMtx); curAccess = accessToken; }
            std::vector<std::string> hdrs = {"Content-Type: application/json",
                                              "Authorization: Bearer " + curAccess};
            auto resp = http_->postJsonWithHeaders(url, bodyStr, hdrs, 8L);
            if (resp.code == 200) {
                delivered.fetch_add(1, std::memory_order_relaxed);
                anyOk.store(true, std::memory_order_relaxed);
                break;
            }
            if ((resp.code == 404 || resp.code == 410) && isUnregisteredFcmError(resp.body)) {
                pruneStaleToken(t);
                break;
            }
            if (resp.code == 401) {
                if (!didRefresh.exchange(true)) {
                    { std::lock_guard<std::mutex> lk(tokenMtx_); tokenExpiry_ = 0; }
                    std::string fresh = getAccessToken();
                    if (fresh.empty()) return;
                    { std::lock_guard<std::mutex> lk(accessMtx); accessToken = std::move(fresh); }
                }
                // Every sender retries once with the (possibly just-refreshed)
                // token instead of dropping its message on a 401 race.
                continue;
            }
            if (resp.code == 429) {
                // Unified with sendToToken: 429 is retriable (batch used to
                // drop the token on the first 429 while single sends retried).
                if (attempt == 0) std::this_thread::sleep_for(std::chrono::milliseconds(300));
                continue;
            }
            if (resp.code == 0 || resp.code >= 500) continue;
            break;
        }
      } catch (const std::exception& e) {
        // An exception escaping a raw worker thread calls std::terminate.
        LOG_WARN << "FCM batch sendOne failed: " << e.what();
      } catch (...) {
        LOG_WARN << "FCM batch sendOne failed: unknown exception";
      }
    };
    {
        const size_t workers = std::min<size_t>(8, validTokens.size());
        std::atomic<size_t> next{0};
        // Global fan-out budget: concurrent batches (many users notified at
        // once) must not multiply into hundreds of raw threads. Over budget
        // sends inline on the calling thread instead.
        static std::atomic<int> activeBatchWorkers{0};
        const int kMaxBatchWorkers = 24;
        const int prevActive = activeBatchWorkers.fetch_add(static_cast<int>(workers), std::memory_order_relaxed);
        if (prevActive + static_cast<int>(workers) > kMaxBatchWorkers) {
            activeBatchWorkers.fetch_sub(static_cast<int>(workers), std::memory_order_relaxed);
            for (const auto& t : validTokens) sendOne(t);
        } else {
            std::vector<std::thread> threads;
            threads.reserve(workers);
            size_t spawned = 0;
            try {
                for (size_t w = 0; w < workers; ++w) {
                    threads.emplace_back([&] {
                        for (;;) {
                            const size_t i = next.fetch_add(1, std::memory_order_relaxed);
                            if (i >= validTokens.size()) break;
                            sendOne(validTokens[i]);
                        }
                    });
                    ++spawned;
                }
            } catch (...) {
                // Thread creation failed under resource pressure. Spawned
                // workers still drain the shared queue; if none spawned,
                // the inline pass below sends everything. (Unguarded, the
                // exception destroyed joinable threads -> std::terminate,
                // i.e. a crash exactly under overload.)
                LOG_WARN << "FCM batch: thread spawn failed after " << spawned << " workers; continuing";
            }
            for (auto& th : threads) {
                if (th.joinable()) th.join();
            }
            activeBatchWorkers.fetch_sub(static_cast<int>(workers), std::memory_order_relaxed);
            if (spawned == 0) {
                for (const auto& t : validTokens) sendOne(t);
            }
        }
    }
    if (delivered.load(std::memory_order_relaxed)) LOG_DEBUG << "FCM batch delivered " << delivered.load(std::memory_order_relaxed) << "/" << tokens.size();
    return anyOk.load(std::memory_order_relaxed);
}
bool FcmService::sendCallIncoming(const std::string& token, long callId, const std::string& channel,
                                  const std::string& callType, const std::string& peerId,
                                  const std::string& peerName, const std::string& peerAvatar) {
    ::utils::JsonBuilder extraB;
    extraB.beginObj().strField("call_id", std::to_string(callId)).strField("channel", channel)
          .strField("call_type", callType).strField("peer_id", peerId).strField("peer_name", peerName)
          .strField("peer_avatar", peerAvatar).strField("actor_id", peerId).strField("actor_name", peerName)
          .strField("actor_avatar", peerAvatar).endObj();
    std::string ej = extraB.take();
    if (token.empty() || projectId_.empty() || token.size() > 4096) return false;
    std::string access = getAccessToken();
    if (access.empty()) return false;
    std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";
    const std::string jsonStr = buildCallDataOnlyMessage(token, ej);
    std::vector<std::string> hdrs = {"Content-Type: application/json", "Authorization: Bearer " + access};
    bool didRefresh = false;
    for (int attempt = 0; attempt < 3; ++attempt) {
        auto resp = http_->postJsonWithHeaders(url, jsonStr, hdrs);
        if (resp.code == 200) return true;
        if ((resp.code == 404 || resp.code == 410) && isUnregisteredFcmError(resp.body)) { pruneStaleToken(token); return false; }
        if (resp.code == 401 && !didRefresh) {
            didRefresh = true;
            { std::lock_guard<std::mutex> lk(tokenMtx_); tokenExpiry_ = 0; }
            access = getAccessToken();
            if (access.empty()) return false;
            hdrs[1] = "Authorization: Bearer " + access;
            continue;
        }
        if (resp.code != 0 && resp.code != 429 && resp.code < 500) return false;
        if (attempt < 2) std::this_thread::sleep_for(std::chrono::milliseconds(200LL * (attempt + 1)));
    }
    return false;
}
}
