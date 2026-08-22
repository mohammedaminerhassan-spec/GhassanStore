#include "JwtUtil.h"
#include <openssl/hmac.h>
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <json/json.h>
#include <chrono>
#include <sstream>
#include <iomanip>

namespace apputils {

JwtUtil::JwtUtil(std::string secret) : secret_(std::move(secret)) {}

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
    std::string b64 = input;
    for (auto &c : b64) { if (c == '-') c = '+'; else if (c == '_') c = '/'; }
    while (b64.size() % 4) b64 += '=';
    std::string out;
    out.resize(b64.size());
    int len = EVP_DecodeBlock(reinterpret_cast<unsigned char*>(out.data()),
                              reinterpret_cast<const unsigned char*>(b64.data()), static_cast<int>(b64.size()));
    if (len < 0) return "";
    out.resize(len);
    while (!out.empty() && out.back() == '\0') out.pop_back();
    return out;
}

std::string JwtUtil::hmacSha256(const std::string& key, const std::string& data) {
    unsigned char result[EVP_MAX_MD_SIZE];
    unsigned int len = 0;
    HMAC(EVP_sha256(),
         reinterpret_cast<const unsigned char*>(key.data()), static_cast<int>(key.size()),
         reinterpret_cast<const unsigned char*>(data.data()), data.size(),
         result, &len);
    return std::string(reinterpret_cast<char*>(result), len);
}

std::string JwtUtil::generateAccessToken(const std::string& userId, const std::string& email) {
    Json::Value header; header["alg"]="HS256"; header["typ"]="JWT";
    Json::StreamWriterBuilder w; w["indentation"]="";
    auto now = std::chrono::system_clock::now();
    auto exp = now + std::chrono::minutes(15);
    long expSec = std::chrono::duration_cast<std::chrono::seconds>(exp.time_since_epoch()).count();
    long iatSec = std::chrono::duration_cast<std::chrono::seconds>(now.time_since_epoch()).count();
    Json::Value payload;
    payload["sub"]=userId; payload["email"]=email; payload["iat"]=Json::Value::Int64(iatSec); payload["exp"]=Json::Value::Int64(expSec); payload["type"]="access";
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
    payload["sub"]=userId; payload["iat"]=Json::Value::Int64(iatSec); payload["exp"]=Json::Value::Int64(expSec); payload["type"]="refresh";
    std::string h = Json::writeString(w, header);
    std::string p = Json::writeString(w, payload);
    std::string encH = base64UrlEncode(h);
    std::string encP = base64UrlEncode(p);
    std::string signing = encH + "." + encP;
    std::string sig = base64UrlEncode(hmacSha256(secret_, signing));
    return signing + "." + sig;
}

std::string JwtUtil::verifyAccessToken(const std::string& token) const {
    size_t p1 = token.find('.');
    size_t p2 = token.find('.', p1+1);
    if (p1==std::string::npos || p2==std::string::npos) return "";
    std::string encH = token.substr(0,p1);
    std::string encP = token.substr(p1+1, p2-p1-1);
    std::string sig = token.substr(p2+1);
    std::string signing = encH + "." + encP;
    std::string expected = base64UrlEncode(hmacSha256(secret_, signing));
    // Timing-safe compare to prevent timing attacks
    if (expected.size() != sig.size()) return "";
    if (CRYPTO_memcmp(expected.data(), sig.data(), expected.size()) != 0) return "";
    std::string payloadJson = base64UrlDecode(encP);
    Json::CharReaderBuilder r;
    Json::Value payload;
    std::string errs;
    std::istringstream iss(payloadJson);
    if (!Json::parseFromStream(r, iss, &payload, &errs)) return "";
    long exp = payload.get("exp", 0).asInt64();
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    if (exp < now) return "";
    if (payload.get("type","").asString() != "access") return "";
    return payload.get("sub","").asString();
}

std::string JwtUtil::verifyRefreshToken(const std::string& token) const {
    size_t p1 = token.find('.');
    size_t p2 = token.find('.', p1+1);
    if (p1==std::string::npos || p2==std::string::npos) return "";
    std::string encH = token.substr(0,p1);
    std::string encP = token.substr(p1+1, p2-p1-1);
    std::string sig = token.substr(p2+1);
    std::string signing = encH + "." + encP;
    std::string expected = base64UrlEncode(hmacSha256(secret_, signing));
    if (expected.size() != sig.size()) return "";
    if (CRYPTO_memcmp(expected.data(), sig.data(), expected.size()) != 0) return "";
    std::string payloadJson = base64UrlDecode(encP);
    Json::CharReaderBuilder r;
    Json::Value payload;
    std::string errs;
    std::istringstream iss(payloadJson);
    if (!Json::parseFromStream(r, iss, &payload, &errs)) return "";
    long exp = payload.get("exp", 0).asInt64();
    long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
    if (exp < now) return "";
    if (payload.get("type","").asString() != "refresh") return "";
    return payload.get("sub","").asString();
}

} // namespace apputils
