#include "FcmService.h"
#include "../utils/FastJson.h"
#include "../utils/TextUtil.h"
#include "../utils/JwtUtil.h"
#include "../utils/Globals.h"
#include "../utils/WorkerPools.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <openssl/evp.h>
#include <openssl/bio.h>
#include <openssl/pem.h>
#include <chrono>
#include <atomic>
#include <fstream>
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
    if (type == "reel") return "OPEN_REEL";
    if (type == "product") return "OPEN_PRODUCT";
    return "";
}
void flattenExtraData(const std::string& extraJson, Json::Value& data) {
    if (extraJson.empty() || extraJson.size() > 4096) return;
    Json::Value extra;
    if (!::utils::parseFast(extraJson, extra) || !extra.isObject()) return;
    for (auto& k : extra.getMemberNames()) {
        if (k.size() > 64) continue;
        const Json::Value& v = extra[k];
        std::string s;
        if (v.isString()) s = v.asString();
        else if (v.isBool()) s = v.asBool() ? "true" : "false";
        else if (v.isIntegral()) s = std::to_string(v.asInt64());
        else if (v.isDouble()) s = std::to_string(v.asDouble());
        else if (v.isNumeric()) s = v.asString();
        else if (v.isNull()) s.clear();
        else {
            thread_local Json::StreamWriterBuilder nested;
            nested["indentation"] = "";
            s = Json::writeString(nested, v);
        }
        data[k] = ::utils::truncateUtf8(s, 256);
    }
}
Json::Value buildMessage(const std::string& token, const std::string& title,
                         const std::string& body, const std::string& type,
                         const std::string& extraJson) {
    Json::Value msg;
    msg["message"]["token"] = token;
    msg["message"]["notification"]["title"] = ::utils::truncateUtf8(title, 200);
    msg["message"]["notification"]["body"] = ::utils::truncateUtf8(body, 500);
    msg["message"]["data"]["type"] = ::utils::truncateUtf8(type, 64);
    flattenExtraData(extraJson, msg["message"]["data"]);
    msg["message"]["android"]["priority"] = "HIGH";
    msg["message"]["android"]["notification"]["channel_id"] = channelIdFor(type);
    const char* clickAction = clickActionFor(type);
    if (clickAction && *clickAction) {
        msg["message"]["android"]["notification"]["click_action"] = clickAction;
    }
    return msg;
}
Json::Value buildCallDataOnlyMessage(const std::string& token,
                                     const std::string& extraJson) {
    Json::Value msg;
    msg["message"]["token"] = token;
    msg["message"]["data"]["type"] = "call_incoming";
    flattenExtraData(extraJson, msg["message"]["data"]);
    msg["message"]["android"]["priority"] = "HIGH";
    msg["message"]["android"]["direct_boot_ok"] = true;
    msg["message"]["apns"]["headers"]["apns-priority"] = "10";
    msg["message"]["apns"]["payload"]["aps"]["content-available"] = 1;
    return msg;
}
void pruneStaleToken(const std::string& token) {
    // Never log the full device token - it is a push credential.
    LOG_WARN << "FCM stale token detected, scheduling removal: " << token.substr(0, 12) << "...(" << token.size() << " chars)";
    ::utils::WorkerPools::metricsPool().enqueue([token] {
        try {
            auto db = g_db;
            if (db) db->execSqlSync("DELETE FROM push_tokens WHERE token=$1", token);
        } catch (const std::exception& e) {
            LOG_WARN << "FCM stale token cleanup failed: " << e.what();
        } catch (...) {}
    });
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
        Json::CharReaderBuilder rb;
        Json::Value sa;
        std::string errs;
        if (!utils::parseFast(rawJsonOrPath, sa)) {
            std::ifstream f(rawJsonOrPath);
            if (f) {
                sa.clear();
                Json::parseFromStream(rb, f, &sa, &errs);
            }
        }
        out.clientEmail = sa.get("client_email","").asString();
        out.privateKey = sa.get("private_key","").asString();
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
    const long afterWait = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    {
        std::lock_guard<std::mutex> lk(tokenMtx_);
        if (!cachedToken_.empty() && tokenExpiry_ > afterWait + 60) return cachedToken_;
    }
    // Do not hand a caller the expired token after a failed or timed-out refresh.
    return "";
}
std::string FcmService::refreshAccessTokenNow() {
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty() && tokenExpiry_ > now + 60) return cachedToken_; }
    if (!sa_.ok) return "";
    const std::string& client_email = sa_.clientEmail;
    const std::string& private_key = sa_.privateKey;
    if (client_email.empty() || private_key.empty()) return "";
    Json::Value header; header["alg"]="RS256"; header["typ"]="JWT";
    Json::Value payload;
    payload["iss"]=client_email;
    payload["scope"]="https://www.googleapis.com/auth/firebase.messaging";
    payload["aud"]="https://oauth2.googleapis.com/token";
    payload["iat"]=Json::Int64(now);
    payload["exp"]=Json::Int64(now + 3600);
    thread_local Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string encH = ::utils::JwtUtil::base64UrlEncode(Json::writeString(wb, header));
    std::string encP = ::utils::JwtUtil::base64UrlEncode(Json::writeString(wb, payload));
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
    if (resp.code != 200) return "";
    Json::Value j;
    if (!utils::parseFast(resp.body, j)) return "";
    { std::lock_guard<std::mutex> lk(tokenMtx_); cachedToken_ = j.get("access_token","").asString(); tokenExpiry_ = now + j.get("expires_in", 3600).asInt64(); return cachedToken_; }
}
bool FcmService::sendToToken(const std::string& token, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson) {
    if (token.empty() || projectId_.empty() || token.size() > 4096) return false;
    std::string access = getAccessToken();
    if (access.empty()) return false;
    std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";
    Json::Value msg = buildMessage(token, title, body, type, extraJson);
    thread_local Json::StreamWriterBuilder wb; wb["indentation"]="";
    const std::string jsonStr = Json::writeString(wb, msg);
    std::vector<std::string> hdrs = {"Content-Type: application/json", "Authorization: Bearer " + access};
    const std::string authHeaderPrefix = "Authorization: Bearer ";
    auto isRetriable = [](long code) {
        return code == 0 || code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
    };
    ::utils::HttpClient::Response resp;
    bool didRefresh = false;
    for (int attempt = 0; attempt < 3; ++attempt) {
        resp = http_->postJsonWithHeaders(url, jsonStr, hdrs);
        if (resp.code == 200) return true;
        if (resp.code == 404 || resp.code == 410) {
            pruneStaleToken(token);
            return false;
        }
        if (resp.code == 401 && !didRefresh) {
            didRefresh = true;
            {
                std::lock_guard<std::mutex> lk(tokenMtx_);
                // A concurrent request may already have refreshed this token.
                // Invalidate only the exact credential rejected by FCM.
                if (cachedToken_ == access) tokenExpiry_ = 0;
            }
            access = getAccessToken();
            if (access.empty()) return false;
            hdrs[1] = authHeaderPrefix + access;
            continue;
        }
        if (!isRetriable(resp.code)) return false;
        if (attempt == 2) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(200LL * (attempt + 1)));
    }
    return false;
}
bool FcmService::sendBatch(const std::vector<std::string>& tokens, const std::string& title,
                           const std::string& body, const std::string& type,
                           const std::string& extraJson) {
    if (tokens.empty() || projectId_.empty()) return false;
    const std::string initialAccess = getAccessToken();
    if (initialAccess.empty()) return false;
    const std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";

    std::vector<std::string> validTokens;
    validTokens.reserve(tokens.size());
    for (const auto& token : tokens) {
        if (!token.empty() && token.size() <= 4096) validTokens.push_back(token);
    }
    if (validTokens.empty()) return false;

    // FCM HTTP v1 requires one messages:send request per device token; it does
    // not provide a single-request multicast operation. Build the common payload
    // once, then dispatch a small bounded number of concurrent requests instead
    // of serially paying one network round-trip per token.
    Json::Value baseMsg;
    baseMsg["message"]["notification"]["title"] = ::utils::truncateUtf8(title, 200);
    baseMsg["message"]["notification"]["body"] = ::utils::truncateUtf8(body, 500);
    baseMsg["message"]["data"]["type"] = ::utils::truncateUtf8(type, 64);
    flattenExtraData(extraJson, baseMsg["message"]["data"]);
    baseMsg["message"]["android"]["priority"] = "HIGH";
    baseMsg["message"]["android"]["notification"]["channel_id"] = channelIdFor(type);
    const char* clickAction = clickActionFor(type);
    if (clickAction && *clickAction) {
        baseMsg["message"]["android"]["notification"]["click_action"] = clickAction;
    }

    std::atomic<std::size_t> nextIndex{0};
    std::atomic<std::size_t> delivered{0};
    const std::size_t concurrency = std::min<std::size_t>(4, validTokens.size());

    auto sendWorker = [&]() {
        for (;;) {
            const std::size_t index = nextIndex.fetch_add(1, std::memory_order_relaxed);
            if (index >= validTokens.size()) break;
            const std::string& token = validTokens[index];
            try {
                Json::Value msg = baseMsg;
                msg["message"]["token"] = token;
                thread_local Json::StreamWriterBuilder wb;
                wb["indentation"] = "";
                const std::string bodyStr = Json::writeString(wb, msg);
                std::string access = initialAccess;
                bool didRefresh = false;

                // Keep per-token retry state local to its worker. Retry transient
                // transport/server errors and HTTP 429 once; never retry invalid
                // payloads or silently reuse an expired access token.
                for (int attempt = 0; attempt < 2; ++attempt) {
                    const std::vector<std::string> headers = {
                        "Content-Type: application/json",
                        "Authorization: Bearer " + access
                    };
                    const auto resp = http_->postJsonWithHeaders(url, bodyStr, headers, 8L);
                    if (resp.code == 200) {
                        delivered.fetch_add(1, std::memory_order_relaxed);
                        break;
                    }
                    if (resp.code == 404 || resp.code == 410) {
                        pruneStaleToken(token);
                        break;
                    }
                    if (resp.code == 401 && !didRefresh) {
                        didRefresh = true;
                        {
                            std::lock_guard<std::mutex> lk(tokenMtx_);
                            // Avoid invalidating a fresh token another worker has
                            // already obtained while this request was in flight.
                            if (cachedToken_ == access) tokenExpiry_ = 0;
                        }
                        access = getAccessToken();
                        if (access.empty()) break;
                        continue;
                    }
                    const bool retryable = resp.code == 0 || resp.code == 429 || resp.code >= 500;
                    if (!retryable || attempt + 1 >= 2) break;
                    std::this_thread::sleep_for(std::chrono::milliseconds(200LL * (attempt + 1)));
                }
            } catch (const std::exception& e) {
                LOG_WARN << "FCM batch token send failed: " << e.what();
            } catch (...) {
                LOG_WARN << "FCM batch token send failed: unknown exception";
            }
        }
    };

    std::vector<std::jthread> workers;
    try {
        workers.reserve(concurrency > 0 ? concurrency - 1 : 0);
        for (std::size_t i = 1; i < concurrency; ++i) workers.emplace_back(sendWorker);
    } catch (const std::exception& e) {
        // Continue with the threads already created plus the calling thread. The
        // atomic work index keeps token processing unique and bounded.
        LOG_WARN << "FCM batch concurrency reduced: " << e.what();
    } catch (...) {
        LOG_WARN << "FCM batch concurrency reduced: unknown thread creation error";
    }
    sendWorker();
    for (auto& worker : workers) {
        if (worker.joinable()) worker.join();
    }

    const std::size_t deliveredCount = delivered.load(std::memory_order_relaxed);
    if (deliveredCount) {
        LOG_DEBUG << "FCM batch delivered " << deliveredCount << "/" << validTokens.size();
    }
    return deliveredCount > 0;
}
bool FcmService::sendCallIncoming(const std::string& token, long callId, const std::string& channel,
                                  const std::string& callType, const std::string& peerId,
                                  const std::string& peerName, const std::string& peerAvatar) {
    Json::Value extra;
    extra["call_id"]=std::to_string(callId);
    extra["channel"]=channel;
    extra["call_type"]=callType;
    extra["peer_id"]=peerId;
    extra["peer_name"]=peerName;
    extra["peer_avatar"]=peerAvatar;
    extra["actor_id"]=peerId;
    extra["actor_name"]=peerName;
    extra["actor_avatar"]=peerAvatar;
    thread_local Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string ej = Json::writeString(wb, extra);
    if (token.empty() || projectId_.empty() || token.size() > 4096) return false;
    std::string access = getAccessToken();
    if (access.empty()) return false;
    std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";
    Json::Value msg = buildCallDataOnlyMessage(token, ej);
    const std::string jsonStr = Json::writeString(wb, msg);
    std::vector<std::string> hdrs = {"Content-Type: application/json", "Authorization: Bearer " + access};
    bool didRefresh = false;
    // Incoming-call pushes are best-effort; WebSocket signaling is the primary
    // path. Bound provider latency to one request, plus one retry only when the
    // cached OAuth token was rejected and can be refreshed.
    for (int attempt = 0; attempt < 2; ++attempt) {
        const auto resp = http_->postJsonWithHeaders(url, jsonStr, hdrs, 5L);
        if (resp.code == 200) return true;
        if (resp.code == 404 || resp.code == 410) {
            pruneStaleToken(token);
            return false;
        }
        if (resp.code == 401 && !didRefresh) {
            didRefresh = true;
            {
                std::lock_guard<std::mutex> lk(tokenMtx_);
                // Do not invalidate a fresh token that another worker already
                // fetched while this request was in flight.
                if (cachedToken_ == access) tokenExpiry_ = 0;
            }
            access = getAccessToken();
            if (access.empty()) return false;
            hdrs[1] = "Authorization: Bearer " + access;
            continue;
        }
        // Do not retry transport failures, 429, or 5xx for call alerts: doing so
        // would hold a notification worker for many seconds during provider trouble.
        return false;
    }
    return false;
}
}
