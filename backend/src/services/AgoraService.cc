#include "AgoraService.h"
#include "../utils/JwtUtil.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/rand.h>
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

// Agora RTC Token 006 implementation - compatible with Agora SDK 4.x
// Based on Agora token spec: https://github.com/AgoraIO/Tools
static uint32_t crc32(const std::string &data){
    uint32_t crc = 0xFFFFFFFF;
    for (unsigned char c : data){
        crc ^= c;
        for(int i=0;i<8;i++) crc = (crc>>1) ^ (0xEDB88320 & -(crc & 1));
    }
    return ~crc;
}
static std::string packUint16(uint16_t v){ std::string s; s.push_back(v & 0xFF); s.push_back((v>>8)&0xFF); return s; }
static std::string packUint32(uint32_t v){ std::string s; for(int i=0;i<4;i++) s.push_back((v>>(i*8))&0xFF); return s; }
static std::string packString(const std::string &s){ return packUint16((uint16_t)s.size()) + s; }

std::string AgoraService::buildToken(const std::string& appId, const std::string& cert,
                                     const std::string& channel, int uid, long expireTs) {
    if (appId.empty() || cert.empty() || channel.empty()) return "";
    // P1-6 FIX: Token 006 الرسمي حسب Agora Tools/AccessToken.h
    // PrivilegeMessage = salt(4) + ts(4) + privileges_map
    // signature = HMAC-SHA256(cert, appId + channel + uidStr + rawMessage)
    // PackContent = packString(sig) + packUint32(crcChannel) + packUint32(crcUid) + packString(rawMessage)
    // token = "006" + appId + base64(PackContent)
    std::string uidStr = std::to_string(uid);
    if (uid == 0) uidStr = "";

    uint32_t now = (uint32_t)std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    uint32_t ts = (uint32_t)expireTs;
    if (ts < now) ts = now + 3600;

    // P1 FIX: salt عشوائي (4 bytes) — RAND_bytes (OpenSSL CSPRNG) بدل
    // random_device<<16^rd() الضعيف (predictable على بعض المنصات).
    uint32_t salt = 0;
    if (RAND_bytes(reinterpret_cast<unsigned char*>(&salt), sizeof(salt)) != 1 || salt == 0) {
        std::random_device rd;
        salt = (static_cast<uint32_t>(rd()) << 16) ^ static_cast<uint32_t>(rd());
        if (salt == 0) salt = 0xA3D42F7B;
    }

    // privileges: 1=join_channel, 2=publish_audio, 3=publish_video, 4=publish_data
    // (نستخدم نفس expireTs لكل الصلاحيات — 1h)
    // P1 FIX (least-privilege note): granting all 4 privs for 1h is kept for
    // the call flow (both peers publish audio/video), but prefer narrowing when
    // the role is known: audience/livestream-viewer -> privilege 1 only;
    // voice-only -> 1+2; 1:1 video without data channel -> 1+2+3. Narrow at
    // the CallController call-site when roles land (no token-format change).
    uint32_t privExp = (uint32_t)expireTs;
    std::string privilege;
    privilege += packUint32(1) + packUint32(privExp);
    privilege += packUint32(2) + packUint32(privExp);
    privilege += packUint32(3) + packUint32(privExp);
    privilege += packUint32(4) + packUint32(privExp);
    std::string privPacked = packUint16(4) + privilege;

    // rawMessage = salt + ts + privileges_map
    std::string rawMessage = packUint32(salt) + packUint32(ts) + privPacked;

    // signature input = appId + channel + uidStr + rawMessage (concatenation خام بدون length-prefix)
    std::string signInput = appId + channel + uidStr + rawMessage;
    unsigned char md[EVP_MAX_MD_SIZE]; unsigned int len=0;
    HMAC(EVP_sha256(), cert.data(), (int)cert.size(),
         reinterpret_cast<const unsigned char*>(signInput.data()), signInput.size(), md, &len);
    std::string sig(reinterpret_cast<char*>(md), len);

    uint32_t crcChannel = crc32(channel);
    uint32_t crcUid = crc32(uidStr);
    // content = packString(sig) + crcChannel + crcUid + packString(rawMessage)
    std::string content = packString(sig) + packUint32(crcChannel) + packUint32(crcUid) + packString(rawMessage);
    // base64
    std::string b64;
    int outLen = 4 * ((int)content.size() + 2) / 3;
    b64.resize(outLen);
    int actual = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(b64.data()),
                                 reinterpret_cast<const unsigned char*>(content.data()), (int)content.size());
    b64.resize(actual);
    // remove padding
    while(!b64.empty() && b64.back()=='=') b64.pop_back();
    return "006" + appId + b64;
}

} // namespace services
