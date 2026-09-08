#include "JwtUtil.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <json/json.h>
#include <chrono>
#include <sstream>
#include <iomanip>

namespace utils {

JwtUtil::JwtUtil(std::string secret) : secret_(std::move(secret)) {}

// P2 FIX: لا تترك مادة المفتاح في heap بعد التدمير (cold-boot/RAM analysis).
JwtUtil::~JwtUtil() {
    try { OPENSSL_cleanse(secret_.data(), secret_.size()); } catch (...) {}
}

std::string JwtUtil::base64UrlEncode(const std::string& input) {
    // smart pointer for BIO chain
    int inLen = static_cast<int>(input.size());
    int outLen = 4 * ((inLen + 2) / 3);
    std::string out;
    out.resize(outLen);
    int actual = EVP_EncodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                                 reinterpret_cast<const unsigned char*>(input.data()), inLen);
    out.resize(actual);
    for (auto &c : out) { if (c == '+') c = '-'; else if (c == '/') c = '_'; }
    while (!out.empty() && out.back() == '=') out.pop_back();
    return out;
}

std::string JwtUtil::base64UrlDecode(const std::string& input) {
    if (input.empty()) return "";
    // P1 FIX: unbounded decode turned a 10MB Authorization header into a ~7MB
    // heap alloc before any validation (DoS). JWT segments are tiny — reject
    // oversized input fail-fast (verifyAccessToken enforces the same 8192 cap).
    if (input.size() > 8192) return "";
    std::string b64 = input;
    for (auto &c : b64) { if (c == '-') c = '+'; else if (c == '_') c = '/'; }
    // pad to multiple of 4
    size_t mod = b64.size() % 4;
    if (mod) b64.append(4 - mod, '=');
    std::string out;
    out.resize((b64.size()/4)*3);
    int len = EVP_DecodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                              reinterpret_cast<const unsigned char*>(b64.data()), static_cast<int>(b64.size()));
    if (len < 0) return "";
    // EVP_DecodeBlock counts padding as bytes - subtract padding chars in input
    size_t padCount = 0;
    if (!b64.empty() && b64.back() == '=') padCount++;
    if (b64.size() >= 2 && b64[b64.size()-2] == '=') padCount++;
    if ((size_t)len >= padCount) len -= (int)padCount;
    out.resize(len);
    return out;
}

std::string JwtUtil::hmacSha256(const std::string& key, const std::string& data) {
    unsigned char result[EVP_MAX_MD_SIZE];
    unsigned int len = 0;
    HMAC(EVP_sha256(),
         reinterpret_cast<const unsigned char*>(key.data()), static_cast<int>(key.size()),
         reinterpret_cast<const unsigned char*>(data.data()), data.size(),
         result, &len);
    std::string out(reinterpret_cast<char*>(result), len);
    OPENSSL_cleanse(result, sizeof(result));
    return out;
}

std::string JwtUtil::generateAccessToken(const std::string& userId, const std::string& email) {
    Json::Value header; header["alg"]="HS256"; header["typ"]="JWT";
    Json::StreamWriterBuilder w; w["indentation"]="";
    auto now = std::chrono::system_clock::now();
    auto exp = now + std::chrono::minutes(15);
    long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
    long iatSec = std::chrono::duration_cast<std::chrono::seconds>(now.time_since_epoch()).count();
    Json::Value payload;
    payload["sub"]=userId; payload["email"]=email; payload["iat"]=Json::Int64(iatSec); payload["exp"]=Json::Int64(expSec); payload["type"]="access";
    std::string h = Json::writeString(w, header);
    std::string p = Json::writeString(w, payload);
    std::string encH = base64UrlEncode(h);
    std::string encP = base64UrlEncode(p);
    std::string signing = encH + "." + encP;
    std::string sig = base64UrlEncode(hmacSha256(secret_, signing));
    return signing + "." + sig;
}

std::string JwtUtil::generateRefreshToken(const std::string& userId) {
    Json::Value header; header["alg"]="HS256"; header["typ"]="JWT";
    Json::StreamWriterBuilder w; w["indentation"]="";
    auto now = std::chrono::system_clock::now();
    auto exp = now + std::chrono::hours(24*7);
    long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
    long iatSec = std::chrono::duration_cast<std::chrono::seconds>(now.time_since_epoch()).count();
    Json::Value payload;
    // Root-cause fix: jti makes every refresh token unique even when two are
    // minted in the same second (previously identical iat+sub produced
    // byte-identical tokens, breaking single-use rotation accounting).
    unsigned char jbuf[16] = {0};
    std::string jti;
    if (RAND_bytes(jbuf, sizeof(jbuf)) == 1) {
        static const char* hexd = "0123456789abcdef";
        jti.reserve(32);
        for (unsigned char c : jbuf) { jti.push_back(hexd[c >> 4]); jti.push_back(hexd[c & 15]); }
    } else {
        // P2 FIX: fail-closed — التخمين القديم (iat-userId) كان يعيد خلق ثغرة
        // تطابق التوكنات. المنادون يعالجون "" كفشل إصدار (buildSuccess يفشل).
        OPENSSL_cleanse(jbuf, sizeof(jbuf));
        return "";
    }
    OPENSSL_cleanse(jbuf, sizeof(jbuf));
    payload["sub"]=userId; payload["jti"]=jti; payload["iat"]=Json::Int64(iatSec); payload["exp"]=Json::Int64(expSec); payload["type"]="refresh";
    std::string h = Json::writeString(w, header);
    std::string p = Json::writeString(w, payload);
    std::string encH = base64UrlEncode(h);
    std::string encP = base64UrlEncode(p);
    std::string signing = encH + "." + encP;
    std::string sig = base64UrlEncode(hmacSha256(secret_, signing));
    return signing + "." + sig;
}

std::string JwtUtil::verifyAccessToken(const std::string& token) const {
    // P0 FIX: bound token size (DoS guard — huge Authorization headers).
    if (token.empty() || token.size() > 8192) return "";
    size_t p1 = token.find('.');
    size_t p2 = std::string::npos;
    if (p1 != std::string::npos) p2 = token.find('.', p1+1);
    if (p1==std::string::npos || p2==std::string::npos) return "";
    std::string encH = token.substr(0,p1);
    std::string encP = token.substr(p1+1, p2-p1-1);
    std::string sig = token.substr(p2+1);
    // alg header check — reject none / !=HS256
    std::string headerJson = base64UrlDecode(encH);
    if (!headerJson.empty()) {
        Json::Value h; std::string e; std::istringstream hs(headerJson);
        if (Json::parseFromStream(Json::CharReaderBuilder(), hs, &h, &e)) {
            if (h.get("alg","").asString() != "HS256") return "";
        }
    }
    std::string signing = encH + "." + encP;
    std::string expected = base64UrlEncode(hmacSha256(secret_, signing));
    if (expected.size() != sig.size() || CRYPTO_memcmp(expected.data(), sig.data(), expected.size()) != 0) return "";
    std::string payloadJson = base64UrlDecode(encP);
    if (payloadJson.empty()) return "";
    Json::CharReaderBuilder r;
    Json::Value payload;
    std::string errs;
    std::istringstream iss(payloadJson);
    if (!Json::parseFromStream(r, iss, &payload, &errs)) return "";
    long exp = payload.get("exp", 0).asInt64();
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    if (exp < now) return "";
    // P1 FIX: 60s iat leeway for clock skew between API hosts/mobile devices —
    // reject tokens issued more than 60s in the future (likely forged clock).
    long iat = payload.get("iat", 0).asInt64();
    if (iat > now + 60) return "";
    if (payload.get("type","").asString() != "access") return "";
    std::string sub = payload.get("sub","").asString();
    if (sub.empty()) return "";
    return sub;
}

} // namespace utils
