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
    uint32_t crcChannel = crc32(channel);
    uint32_t crcUid = crc32(std::to_string(uid));
    // message = pack(appId) + pack(channel) + pack(uidStr) + pack(privileges)
    // privileges: 1=join_channel, 4=publish_audio, 5=publish_video, 6=publish_data
    std::string privilege = packUint32(1) + packUint32((uint32_t)expireTs);
    privilege += packUint32(4) + packUint32((uint32_t)expireTs);
    privilege += packUint32(5) + packUint32((uint32_t)expireTs);
    privilege += packUint32(6) + packUint32((uint32_t)expireTs);
    // pack map size
    std::string msg = packString(appId) + packString(channel) + packString(std::to_string(uid));
    // pack privileges map: size + entries
    std::string privPacked = packUint16(4) + privilege;
    msg += privPacked;
    // HMAC SHA256
    unsigned char md[EVP_MAX_MD_SIZE]; unsigned int len=0;
    HMAC(EVP_sha256(), cert.data(), (int)cert.size(),
         reinterpret_cast<const unsigned char*>(msg.data()), msg.size(), md, &len);
    std::string sig(reinterpret_cast<char*>(md), len);
    // token = version(3) + appId(32) + pack(crcChannel) + pack(crcUid) + pack(sig) + pack(expire)
    std::string content = packUint32(crcChannel) + packUint32(crcUid) + packString(sig) + packUint32((uint32_t)expireTs) + packUint16(4) + privilege;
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
