#pragma once
#include <atomic>
#include <string>
#include <memory>
#include <mutex>
#include "../utils/HttpClient.h"

/**
 * FCM HTTP v1 via libcurl — no Firebase Admin SDK.
 * Needs service account JSON path or FCM_SERVICE_ACCOUNT_JSON env.
 * Caches OAuth2 access token (1h).
 */
namespace services {

class FcmService {
public:
    explicit FcmService(std::string projectId, std::string serviceAccountJson);
    // send to single token
    bool sendToToken(const std::string& token, const std::string& title,
                     const std::string& body, const std::string& type,
                     const std::string& extraJson = "{}");

    bool sendCallIncoming(const std::string& token, long callId, const std::string& channel,
                          const std::string& callType, const std::string& peerId,
                          const std::string& peerName, const std::string& peerAvatar);

private:
    std::string getAccessToken();
    // P0 FIX: network half of getAccessToken — runs with NO lock held.
    std::string refreshAccessTokenNow();
    // P1-5 FIX: parse service-account JSON مرة واحدة في constructor (لا في كل refresh)
    void parseServiceAccount();
    std::string projectId_;
    std::string serviceAccountJson_;
    std::string clientEmail_;
    std::string privateKey_;
    bool saParsed_ = false;
    std::string cachedToken_;
    long tokenExpiry_ = 0;
    std::mutex tokenMtx_;
    std::mutex refreshMtx_; // single-flight لـ 50k burst (short critical section only — never held across network I/O, see .cc)
    std::atomic<bool> refreshing_{false}; // P0 FIX: true while one thread performs the OAuth exchange outside the lock
    std::unique_ptr<::utils::HttpClient> http_;
};

} // namespace services
