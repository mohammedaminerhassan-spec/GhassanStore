#include "AgoraService.h"
#include <trantor/utils/Logger.h>
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/rand.h>
#include <chrono>
#include <random>
namespace services {
AgoraService::AgoraService(std::string appId, std::string appCertificate)
    : appId_(std::move(appId)), appCertificate_(std::move(appCertificate)) {}
std::string AgoraService::generateToken(const std::string& channel, int uid) {
    if (!isConfigured()) {
        LOG_WARN << "Agora generateToken: service not configured (appId/cert missing)";
        return "";
    }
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
static bool isHex(char c){
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}
// Agora ids are 32 hex chars, but operators routinely paste the hyphenated
// 36-char UUID form; normalize that to the wire form instead of failing.
static bool normalizeHexId(const std::string& s, std::string& out){
    if (s.size() == 32){
        for (char c : s) if (!isHex(c)) return false;
        out = s;
        return true;
    }
    if (s.size() == 36 && s[8] == '-' && s[13] == '-' && s[18] == '-' && s[23] == '-'){
        out.reserve(32);
        for (size_t i = 0; i < s.size(); ++i){
            if (i == 8 || i == 13 || i == 18 || i == 23) continue;
            if (!isHex(s[i])) return false;
            out.push_back(s[i]);
        }
        return out.size() == 32;
    }
    return false;
}
std::string AgoraService::buildToken(const std::string& appId, const std::string& cert,
                                     const std::string& channel, int uid, long expireTs) {
    std::string normAppId, normCert;
    if (!normalizeHexId(appId, normAppId) || !normalizeHexId(cert, normCert)) {
        LOG_WARN << "Agora buildToken: malformed appId/certificate (expected 32 hex chars)";
        return "";
    }
    if (channel.empty() || channel.size() > 255) {
        LOG_WARN << "Agora buildToken: invalid channel (len=" << channel.size() << ")";
        return "";
    }
    // Reject non-positive uids outright: uid==0 used to mint an empty-uid
    // (wildcard) token that Agora accepts for ANY uid — a leaked token could
    // join calls as arbitrary users. Every legitimate caller has a real
    // positive account id.
    if (uid <= 0) {
        LOG_WARN << "Agora buildToken: invalid uid (must be > 0)";
        return "";
    }
    std::string uidStr = std::to_string(uid);
    uint32_t now = (uint32_t)std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    uint32_t ts = (uint32_t)expireTs;
    // Fail closed on an already-expired timestamp: silently extending it to
    // now+3600 masked caller clock/contract bugs and minted live tokens
    // for calls that were meant to be dead.
    if (ts <= now) {
        LOG_WARN << "Agora buildToken: expireTs not in the future";
        return "";
    }
    uint32_t salt = 0;
    if (RAND_bytes(reinterpret_cast<unsigned char*>(&salt), sizeof(salt)) != 1 || salt == 0) {
        std::random_device rd;
        salt = (static_cast<uint32_t>(rd()) << 16) ^ static_cast<uint32_t>(rd());
        if (salt == 0) salt = 0xA3D42F7B;
    }
    const uint32_t privExp = ts;
    std::string privilege;
    privilege += packUint16(1) + packUint32(privExp);
    privilege += packUint16(2) + packUint32(privExp);
    privilege += packUint16(3) + packUint32(privExp);
    privilege += packUint16(4) + packUint32(privExp);
    std::string privPacked = packUint16(4) + privilege;
    std::string rawMessage = packUint32(salt) + packUint32(ts) + privPacked;
    std::string signInput = normAppId + channel + uidStr + rawMessage;
    unsigned char md[EVP_MAX_MD_SIZE]; unsigned int len=0;
    if (HMAC(EVP_sha256(), normCert.data(), (int)normCert.size(),
             reinterpret_cast<const unsigned char*>(signInput.data()), signInput.size(), md, &len) == nullptr
        || len == 0 || len > EVP_MAX_MD_SIZE) {
        LOG_WARN << "Agora buildToken: HMAC signing failed";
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
    if (actual < 0) {
        LOG_WARN << "Agora buildToken: base64 encode failed";
        return "";
    }
    b64.resize(static_cast<size_t>(actual));
    return "006" + normAppId + b64;
}
}
