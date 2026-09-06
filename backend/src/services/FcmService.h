#pragma once
#include <atomic>
#include <condition_variable>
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
    // P1: service-account identity, parsed once in the ctor and immutable
    // afterwards (const) — no unsynchronised lazy re-parse on the hot path.
    struct ServiceAccount { std::string clientEmail; std::string privateKey; bool ok = false; };
    static ServiceAccount parseServiceAccountOnce(const std::string& rawJsonOrPath);
    const std::string projectId_;
    const ServiceAccount sa_;
    std::string cachedToken_;
    long tokenExpiry_ = 0; // guarded by tokenMtx_
    std::mutex tokenMtx_;
    std::mutex refreshMtx_; // guards refreshing_ + refreshCv_ (short critical sections only — never held across network I/O, see .cc)
    std::condition_variable refreshCv_; // P1: concurrent senders wait efficiently for the in-flight refresh (no sleep polling)
    std::atomic<bool> refreshing_{false}; // P0 FIX: true while one thread performs the OAuth exchange outside the lock
    // Thread-safe by design: HttpClient keeps no per-request state and reuses
    // a thread-local CURL handle, so sharing one instance across pool threads
    // needs no extra locking.
    std::unique_ptr<::utils::HttpClient> http_;
};

} // namespace services
