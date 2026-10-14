#pragma once
#include <atomic>
#include <condition_variable>
#include <string>
#include <vector>
#include <memory>
#include <mutex>
#include "../utils/HttpClient.h"

namespace services {

class FcmService {
public:
    explicit FcmService(std::string projectId, std::string serviceAccountJson);

    bool sendToToken(const std::string& token, const std::string& title,
                     const std::string& body, const std::string& type,
                     const std::string& extraJson = "{}");

    bool sendBatch(const std::vector<std::string>& tokens, const std::string& title,
                   const std::string& body, const std::string& type,
                   const std::string& extraJson = "{}");

    bool sendCallIncoming(const std::string& token, long callId, const std::string& channel,
                          const std::string& callType, const std::string& peerId,
                          const std::string& peerName, const std::string& peerAvatar);

private:
    std::string getAccessToken();

    std::string refreshAccessTokenNow();

    struct ServiceAccount { std::string clientEmail; std::string privateKey; bool ok = false; };
    static ServiceAccount parseServiceAccountOnce(const std::string& rawJsonOrPath);
    const std::string projectId_;
    const ServiceAccount sa_;
    std::string cachedToken_;
    long tokenExpiry_ = 0;
    std::mutex tokenMtx_;
    std::mutex refreshMtx_;
    std::condition_variable refreshCv_;
    std::atomic<bool> refreshing_{false};

    std::unique_ptr<::utils::HttpClient> http_;
};

}
