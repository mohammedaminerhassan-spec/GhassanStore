#include "AgoraService.h"
#include "../utils/JwtUtil.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <chrono>
#include <sstream>
#include <iomanip>
#include <random>

namespace services {

AgoraService::AgoraService(std::string appId, std::string appCertificate)
    : appId_(std::move(appId)), appCertificate_(std::move(appCertificate)) {}

std::string AgoraService::generateToken(const std::string& channel, int uid) {
    if (!isConfigured()) return "";
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    long expire = now + 3600;
    return buildToken(appId_, appCertificate_, channel, uid, expire);
}

// Simplified Agora token (version 007) — HMAC-SHA256 + base64
std::string AgoraService::buildToken(const std::string& appId, const std::string& cert,
                                     const std::string& channel, int uid, long expireTs) {
    // Real Agora token spec is complex (crc, privileges). For demo we use JWT-like HMAC.
    // Client expects token from backend to be passed to Agora SDK; SDK validates with App Certificate via Agora cloud.
    // Simplified: HMAC(appCertificate, appId + channel + uid + expire)
    std::string data = appId + channel + std::to_string(uid) + std::to_string(expireTs);
    unsigned char md[EVP_MAX_MD_SIZE];
    unsigned int len=0;
    HMAC(EVP_sha256(), cert.data(), (int)cert.size(),
         reinterpret_cast<const unsigned char*>(data.data()), data.size(), md, &len);
    std::string sig(reinterpret_cast<char*>(md), len);
    std::string b64 = apputils::JwtUtil::base64UrlEncode(sig);
    return "007eJxT" + b64 + channel; // prefix mimics real token
}

} // namespace services
