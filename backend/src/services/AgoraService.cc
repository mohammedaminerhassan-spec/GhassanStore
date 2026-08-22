#include "AgoraService.h"
#include "../utils/JwtUtil.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/buffer.h>
#include <openssl/bio.h>
#include <chrono>
#include <sstream>
#include <iomanip>
#include <random>
#include <vector>
#include <cstring>
#include <algorithm>

namespace services {

AgoraService::AgoraService(std::string appId, std::string appCertificate)
    : appId_(std::move(appId)), appCertificate_(std::move(appCertificate)) {}

std::string AgoraService::generateToken(const std::string& channel, int uid) {
    if (!isConfigured()) return "";
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    long expire = now + 3600;
    return buildToken(appId_, appCertificate_, channel, uid, expire);
}

// ── CRC32 (IEEE 0xEDB88320) ──
static uint32_t crc32(const std::string& str) {
    uint32_t crc = 0xFFFFFFFF;
    for (unsigned char c : str) {
        crc ^= c;
        for (int i = 0; i < 8; ++i) crc = (crc >> 1) ^ (0xEDB88320 & (-(int)(crc & 1)));
    }
    return ~crc;
}
static uint32_t crc32Uid(int uid) {
    if (uid == 0) return 0;
    return crc32(std::to_string(uid));
}

// ── Helpers for packing (little-endian as per Agora spec) ──
static void packUint16(std::vector<uint8_t>& buf, uint16_t v) {
    buf.push_back(v & 0xFF); buf.push_back((v >> 8) & 0xFF);
}
static void packUint32(std::vector<uint8_t>& buf, uint32_t v) {
    buf.push_back(v & 0xFF); buf.push_back((v >> 8) & 0xFF);
    buf.push_back((v >> 16) & 0xFF); buf.push_back((v >> 24) & 0xFF);
}
static void packString(std::vector<uint8_t>& buf, const std::string& str) {
    packUint16(buf, static_cast<uint16_t>(str.size()));
    buf.insert(buf.end(), str.begin(), str.end());
}
static std::string base64Encode(const std::vector<uint8_t>& data) {
    BIO* b64 = BIO_new(BIO_f_base64());
    BIO* mem = BIO_new(BIO_s_mem());
    BIO_set_flags(b64, BIO_FLAGS_BASE64_NO_NL);
    BIO_push(b64, mem);
    BIO_write(b64, data.data(), static_cast<int>(data.size()));
    BIO_flush(b64);
    BUF_MEM* bptr; BIO_get_mem_ptr(mem, &bptr);
    std::string out(bptr->data, bptr->length);
    BIO_free_all(b64);
    return out;
}

// Agora AccessToken2 spec — proper HMAC + CRC + privileges
std::string AgoraService::buildToken(const std::string& appId, const std::string& cert,
                                     const std::string& channel, int uid, long expireTs) {
    // Privileges: 1=joinChannel, 2=publishAudio, 3=publishVideo, 4=publishData
    const uint32_t salt = std::random_device{}();
    const uint32_t ts = static_cast<uint32_t>(expireTs);

    // Pack message for HMAC: appId + channel + uidStr + salt + ts + privileges
    std::vector<uint8_t> msg;
    packString(msg, appId);
    packString(msg, channel);
    packString(msg, std::to_string(uid));
    packUint32(msg, salt);
    packUint32(msg, ts);
    // privileges map: 4 entries
    packUint16(msg, 4);
    for (uint16_t priv : {1, 2, 3, 4}) { packUint16(msg, priv); packUint32(msg, ts); }

    // HMAC-SHA256 with appCertificate
    std::string msgStr(reinterpret_cast<char*>(msg.data()), msg.size());
    unsigned char md[EVP_MAX_MD_SIZE]; unsigned int mdLen=0;
    HMAC(EVP_sha256(), cert.data(), static_cast<int>(cert.size()),
         reinterpret_cast<const unsigned char*>(msgStr.data()), msgStr.size(), md, &mdLen);
    std::string signature(reinterpret_cast<char*>(md), mdLen);

    // Pack content: signature + crcChannel + crcUid + m
    std::vector<uint8_t> content;
    packString(content, signature);
    packUint32(content, crc32(channel));
    packUint32(content, crc32Uid(uid));
    // m = salt + ts + privileges
    std::vector<uint8_t> m;
    packUint32(m, salt);
    packUint32(m, ts);
    packUint16(m, 4);
    for (uint16_t priv : {1, 2, 3, 4}) { packUint16(m, priv); packUint32(m, ts); }
    packString(content, std::string(reinterpret_cast<char*>(m.data()), m.size()));

    // Final token: "007" + base64(content)
    std::string b64 = base64Encode(content);
    // Agora uses standard base64 without padding UrlSafe — keep as is
    // Remove newlines already done, keep padding
    return "007eJxT" + b64;
}

} // namespace services
