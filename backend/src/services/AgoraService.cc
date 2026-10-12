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

static bool isUuid(const std::string& s){
    if (s.size() != 32) return false;
    for (char c : s){
        const bool hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
        if (!hex) return false;
    }
    return true;
}

std::string AgoraService::buildToken(const std::string& appId, const std::string& cert,
                                     const std::string& channel, int uid, long expireTs) {
    if (!isUuid(appId) || !isUuid(cert) || channel.empty() || channel.size() > 255) return "";

    std::string uidStr = std::to_string(uid);
    if (uid == 0) uidStr = "";

    uint32_t now = (uint32_t)std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    uint32_t ts = (uint32_t)expireTs;
    if (ts < now) ts = now + 3600;

    uint32_t salt = 0;
    if (RAND_bytes(reinterpret_cast<unsigned char*>(&salt), sizeof(salt)) != 1 || salt == 0) {
        std::random_device rd;
        salt = (static_cast<uint32_t>(rd()) << 16) ^ static_cast<uint32_t>(rd());
        if (salt == 0) salt = 0xA3D42F7B;
    }

    uint32_t privExp = (uint32_t)expireTs;
    if (privExp < now) privExp = now + 3600;
    std::string privilege;
    privilege += packUint16(1) + packUint32(privExp);
    privilege += packUint16(2) + packUint32(privExp);
    privilege += packUint16(3) + packUint32(privExp);
    privilege += packUint16(4) + packUint32(privExp);
    std::string privPacked = packUint16(4) + privilege;

    std::string rawMessage = packUint32(salt) + packUint32(ts) + privPacked;

    std::string signInput = appId + channel + uidStr + rawMessage;
    unsigned char md[EVP_MAX_MD_SIZE]; unsigned int len=0;
    if (HMAC(EVP_sha256(), cert.data(), (int)cert.size(),
             reinterpret_cast<const unsigned char*>(signInput.data()), signInput.size(), md, &len) == nullptr
        || len == 0 || len > EVP_MAX_MD_SIZE) {
        return "";
    }
    std::string sig(reinterpret_cast<char*>(md), len);

    uint32_t crcChannel = crc32(channel);
    uint32_t crcUid = crc32(uidStr);

    std::string content = packString(sig) + packUint32(crcChannel) + packUint32(crcUid) + packString(rawMessage);

    std::string b64;
    int outLen = 4 * ((int)content.size() + 2) / 3;
    b64.resize(outLen);
    int actual = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(b64.data()),
                                 reinterpret_cast<const unsigned char*>(content.data()), (int)content.size());
    b64.resize(actual);

    return "006" + appId + b64;
}

}
