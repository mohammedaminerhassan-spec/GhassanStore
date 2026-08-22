#include "FcmService.h"
#include "../utils/JwtUtil.h"
#include <json/json.h>
#include <openssl/evp.h>
#include <openssl/bio.h>
#include <openssl/pem.h>
#include <chrono>
#include <fstream>
#include <sstream>

namespace services {

FcmService::FcmService(std::string projectId, std::string serviceAccountJson)
    : projectId_(std::move(projectId)), serviceAccountJson_(std::move(serviceAccountJson)),
      http_(std::make_unique<apputils::HttpClient>()) {}

std::string FcmService::getAccessToken() {
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    {
        std::lock_guard<std::mutex> lk(tokenMtx_);
        if (!cachedToken_.empty() && tokenExpiry_ > now + 60) return cachedToken_;
    }

    // Parse service account JSON
    Json::CharReaderBuilder rb;
    Json::Value sa;
    std::string errs;
    std::istringstream iss(serviceAccountJson_);
    if (!Json::parseFromStream(rb, iss, &sa, &errs)) {
        // Try as file path
        std::ifstream f(serviceAccountJson_);
        if (f) {
            sa.clear();
            Json::parseFromStream(rb, f, &sa, &errs);
        }
    }
    std::string client_email = sa.get("client_email","").asString();
    std::string private_key = sa.get("private_key","").asString();
    if (client_email.empty() || private_key.empty()) return "";

    // Create JWT for Google OAuth2
    Json::Value header; header["alg"]="RS256"; header["typ"]="JWT";
    Json::Value payload;
    payload["iss"]=client_email;
    payload["scope"]="https://www.googleapis.com/auth/firebase.messaging";
    payload["aud"]="https://oauth2.googleapis.com/token";
    payload["iat"]=Json::Value::Int64(now);
    payload["exp"]=Json::Value::Int64(now + 3600);
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string encH = apputils::JwtUtil::base64UrlEncode(Json::writeString(wb, header));
    std::string encP = apputils::JwtUtil::base64UrlEncode(Json::writeString(wb, payload));
    std::string signing = encH + "." + encP;

    // RS256 sign with private_key (simplified: use EVP)
    BIO* bio = BIO_new_mem_buf(private_key.data(), (int)private_key.size());
    EVP_PKEY* pkey = PEM_read_bio_PrivateKey(bio, nullptr, nullptr, nullptr);
    BIO_free(bio);
    if (!pkey) return "";
    EVP_MD_CTX* ctx = EVP_MD_CTX_new();
    EVP_DigestSignInit(ctx, nullptr, EVP_sha256(), nullptr, pkey);
    EVP_DigestSignUpdate(ctx, signing.data(), signing.size());
    size_t sigLen=0;
    EVP_DigestSignFinal(ctx, nullptr, &sigLen);
    std::string sig; sig.resize(sigLen);
    EVP_DigestSignFinal(ctx, reinterpret_cast<unsigned char*>(sig.data()), &sigLen);
    sig.resize(sigLen);
    EVP_MD_CTX_free(ctx);
    EVP_PKEY_free(pkey);
    std::string encSig = apputils::JwtUtil::base64UrlEncode(sig);
    std::string jwt = signing + "." + encSig;

    // Exchange for access token
    std::string body = "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + jwt;
    std::vector<std::string> hdrs = {"Content-Type: application/x-www-form-urlencoded"};
    auto resp = http_->postJsonWithHeaders("https://oauth2.googleapis.com/token", body, hdrs);
    if (resp.code != 200) return "";
    Json::Value j;
    std::istringstream iss2(resp.body);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss2, &j, &errs)) return "";
    {
        std::lock_guard<std::mutex> lk(tokenMtx_);
        cachedToken_ = j.get("access_token","").asString();
        tokenExpiry_ = now + j.get("expires_in", 3600).asInt64();
        return cachedToken_;
    }
}

bool FcmService::sendToToken(const std::string& token, const std::string& title,
                             const std::string& body, const std::string& type,
                             const std::string& extraJson) {
    std::string access = getAccessToken();
    if (access.empty() || token.empty()) return false;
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
    auto resp = http_->postJsonWithHeaders(url, jsonStr, hdrs);
    return resp.code == 200;
}

bool FcmService::sendCallIncoming(const std::string& token, long callId, const std::string& channel,
                                  const std::string& callType, long peerId,
                                  const std::string& peerName, const std::string& peerAvatar) {
    Json::Value extra;
    extra["call_id"]=std::to_string(callId);
    extra["channel"]=channel;
    extra["call_type"]=callType;
    extra["peer_id"]=std::to_string(peerId);
    extra["peer_name"]=peerName;
    extra["peer_avatar"]=peerAvatar;
    extra["actor_id"]=std::to_string(peerId);
    extra["actor_name"]=peerName;
    extra["actor_avatar"]=peerAvatar;
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string ej = Json::writeString(wb, extra);
    std::string title = peerName;
    std::string body = (callType=="video"?"مكالمة فيديو / Video call":"مكالمة صوتية / Voice call");
    return sendToToken(token, title, body, "call_incoming", ej);
}

} // namespace services
