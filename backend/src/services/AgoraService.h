#pragma once
#include <string>
#include <memory>

/**
 * Agora token generation (RTC) — HMAC SHA256, no network.
 * Server only generates token + DB connection, FFmpeg stays on Android.
 */
namespace services {

class AgoraService {
public:
    AgoraService(std::string appId, std::string appCertificate);
    // generate token for channel, uid=0 (user agnostic), expiry 1h
    std::string generateToken(const std::string& channel, int uid = 0);
    std::string getAppId() const { return appId_; }
    bool isConfigured() const { return !appId_.empty() && !appCertificate_.empty(); }
private:
    std::string appId_;
    std::string appCertificate_;
    static std::string buildToken(const std::string& appId, const std::string& cert,
                                  const std::string& channel, int uid, long expireTs);
};

} // namespace services
