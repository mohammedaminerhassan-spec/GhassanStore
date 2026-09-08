#include "FcmService.h"
#include "../utils/JwtUtil.h"
#include <json/json.h>
#include <openssl/evp.h>
#include <openssl/bio.h>
#include <openssl/pem.h>
#include <chrono>
#include <fstream>
#include <sstream>
#include <memory>

namespace services {

FcmService::FcmService(std::string projectId, std::string serviceAccountJson)
    : projectId_(std::move(projectId)),
      sa_(parseServiceAccountOnce(serviceAccountJson)),
      http_(std::make_unique<::utils::HttpClient>()) {
}

FcmService::ServiceAccount FcmService::parseServiceAccountOnce(const std::string& rawJsonOrPath) {
    // P1-5 FIX: تُستدعى مرة واحدة فقط من constructor — النتيجة const بعد ذلك
    ServiceAccount out;
    try {
        Json::CharReaderBuilder rb;
        Json::Value sa;
        std::string errs;
        std::istringstream iss(rawJsonOrPath);
        if (!Json::parseFromStream(rb, iss, &sa, &errs)) {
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
    // P1: single-flight election without sleep polling. The winner performs the
    // OAuth exchange with NO lock held; losers wait efficiently on refreshCv_
    // (bounded 20s) and then re-read the cache. Wakes via notify_all, so a 50k
    // burst parks instead of spinning 100ms sleeps x200 per sender.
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
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty()) return cachedToken_; }
    return "";
}

// Extracted verbatim from the old getAccessToken body below the election point:
// builds the RS256 assertion and exchanges it — called with NO lock held.
std::string FcmService::refreshAccessTokenNow() {
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    // double-check after winning election — another winner may have just finished
    { std::lock_guard<std::mutex> lk(tokenMtx_); if (!cachedToken_.empty() && tokenExpiry_ > now + 60) return cachedToken_; }

    // P1: identity comes from the ctor-parsed immutable ServiceAccount — no lazy
    // re-parse (and no unsynchronised mutation) on the hot path. Fail closed.
    if (!sa_.ok) return "";
    const std::string& client_email = sa_.clientEmail;
    const std::string& private_key = sa_.privateKey;
    if (client_email.empty() || private_key.empty()) return "";

    // Create JWT for Google OAuth2
    Json::Value header; header["alg"]="RS256"; header["typ"]="JWT";
    Json::Value payload;
    payload["iss"]=client_email;
    payload["scope"]="https://www.googleapis.com/auth/firebase.messaging";
    payload["aud"]="https://oauth2.googleapis.com/token";
    payload["iat"]=Json::Int64(now);
    payload["exp"]=Json::Int64(now + 3600);
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string encH = ::utils::JwtUtil::base64UrlEncode(Json::writeString(wb, header));
    std::string encP = ::utils::JwtUtil::base64UrlEncode(Json::writeString(wb, payload));
    std::string signing = encH + "." + encP;

    // RS256 sign — RAII, no leak on early return (P0 leak fix)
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

    // Exchange for access token
    std::string body = "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + jwt;
    std::vector<std::string> hdrs = {"Content-Type: application/x-www-form-urlencoded"};
    auto resp = http_->postJsonWithHeaders("https://oauth2.googleapis.com/token", body, hdrs);
    if (resp.code != 200) return "";
    Json::Value j;
    std::string errs;
    std::istringstream iss2(resp.body);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss2, &j, &errs)) return "";
    { std::lock_guard<std::mutex> lk(tokenMtx_); cachedToken_ = j.get("access_token","").asString(); tokenExpiry_ = now + j.get("expires_in", 3600).asInt64(); return cachedToken_; }
}

bool FcmService::sendToToken(const std::string& token, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson) {
    if (token.empty()) return false;
    std::string access = getAccessToken();
    if (access.empty()) return false;
    std::string url = "https://fcm.googleapis.com/v1/projects/" + projectId_ + "/messages:send";
    Json::Value msg;
    msg["message"]["token"]=token;
    msg["message"]["notification"]["title"]=title;
    msg["message"]["notification"]["body"]=body;
    msg["message"]["data"]["type"]=type;
    // merge extraJson
    Json::Value extra;
    std::istringstream iss(extraJson);
    Json::CharReaderBuilder rb;
    std::string errs;
    if (Json::parseFromStream(rb, iss, &extra, &errs) && extra.isObject()) {
        for (auto &k : extra.getMemberNames()) msg["message"]["data"][k]=extra[k];
    }
    msg["message"]["android"]["priority"]="HIGH";
    msg["message"]["android"]["notification"]["channel_id"]=(type=="call_incoming"?"calls":"follows");
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string jsonStr = Json::writeString(wb, msg);
    std::vector<std::string> hdrs = {"Content-Type: application/json", "Authorization: Bearer " + access};
    auto isRetriable = [](long code) {
        return code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
    };
    ::utils::HttpClient::Response resp;
    bool didRefresh = false;
    for (int attempt = 0; attempt < 3; ++attempt) {
        resp = http_->postJsonWithHeaders(url, jsonStr, hdrs);
        if (resp.code == 200) return true;
        if (resp.code == 401 && !didRefresh) {
            // token expired race — force refresh once (not counted as backoff attempt)
            didRefresh = true;
            { std::lock_guard<std::mutex> lk(tokenMtx_); tokenExpiry_ = 0; }
            access = getAccessToken();
            if (access.empty()) return false;
            hdrs[1] = "Authorization: Bearer " + access;
            resp = http_->postJsonWithHeaders(url, jsonStr, hdrs);
            if (resp.code == 200) return true;
            // 401-after-refresh is permanent (bad SA / revoked) — never retry.
            if (resp.code == 401) return false;
        }
        // Permanent client errors (400/404/...) — never retry.
        if (!isRetriable(resp.code)) return false;
        if (attempt == 2) break;
        // P0 FIX: NO sleep/backoff on the caller thread. The old code did
        // sleep(1s/2s/4s+jitter) here while running on notificationPool
        // (2 threads) — two slow FCM sends froze ALL notifications up to 7s
        // per task and piled the bounded queue. Notifications are P2
        // non-critical → fail-fast with bounded immediate retries; the HTTP
        // call itself already has connect/read timeouts in HttpClient.
        // Delayed retry with backoff belongs to a dedicated background
        // scheduler, not the request/notification path.
    }
    // FCM 429/503 -> false after bounded retries (caller logs only, never blocks)
    return false;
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
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string ej = Json::writeString(wb, extra);
    std::string title = peerName;
    std::string body = (callType=="video"?"مكالمة فيديو / Video call":"مكالمة صوتية / Voice call");
    return sendToToken(token, title, body, "call_incoming", ej);
}

} // namespace services
