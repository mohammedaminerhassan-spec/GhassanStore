#pragma once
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
                          const std::string& callType, long peerId,
                          const std::string& peerName, const std::string& peerAvatar);

private:
    std::string getAccessToken();
    std::string projectId_;
    std::string serviceAccountJson_;
    std::string cachedToken_;
    long tokenExpiry_ = 0;
    std::mutex tokenMtx_;
    std::unique_ptr<::apputils::HttpClient> http_;
};

} // namespace services
