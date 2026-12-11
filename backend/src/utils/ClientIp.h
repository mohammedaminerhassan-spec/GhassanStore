#pragma once
#include <drogon/HttpRequest.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <cstdint>
#include <string>
#include <vector>
namespace utils {
inline bool parseIpBytes(const std::string& ip, bool& isV6, unsigned char (&bytes)[16], size_t& nbytes) {
    if (ip.empty() || ip.size() > 45) return false;
    if (inet_pton(AF_INET, ip.c_str(), bytes) == 1) {
        isV6 = false;
        nbytes = 4;
        return true;
    }
    if (inet_pton(AF_INET6, ip.c_str(), bytes) == 1) {
        isV6 = true;
        nbytes = 16;
        return true;
    }
    return false;
}
inline bool isValidIpAddress(const std::string& ip) {
    bool isV6 = false;
    unsigned char bytes[16] = {0};
    size_t nbytes = 0;
    return parseIpBytes(ip, isV6, bytes, nbytes);
}
inline bool isPrivateAddress(const std::string& ip) {
    if (ip.empty() || ip.size() > 45) return false;
    if (ip.rfind("::ffff:", 0) == 0) return isPrivateAddress(ip.substr(7));
    bool isV6 = false;
    unsigned char b[16] = {0};
    size_t nbytes = 0;
    if (!parseIpBytes(ip, isV6, b, nbytes)) return false;
    if (!isV6) {
        if (b[0] == 10) return true;
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;
        if (b[0] == 192 && b[1] == 168) return true;
        if (b[0] == 127) return true;
        if (b[0] == 169 && b[1] == 254) return true;
        if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return true;
        if (b[0] == 0) return true;
        return false;
    }
    bool allZero = true;
    for (size_t i = 0; i < 16; ++i) if (b[i] != 0) { allZero = false; break; }
    if (allZero) return true;
    bool loopback = true;
    for (size_t i = 0; i < 15; ++i) if (b[i] != 0) { loopback = false; break; }
    if (loopback && b[15] == 1) return true;
    if ((b[0] & 0xFE) == 0xFC) return true;
    if (b[0] == 0xFE && (b[1] & 0xC0) == 0x80) return true;
    return false;
}
inline std::string trimAddress(std::string s) {
    const auto a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return {};
    const auto b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}
inline std::vector<std::string> splitAddresses(const std::string& list) {
    std::vector<std::string> out;
    if (list.size() > 1024) return out;
    size_t pos = 0;
    while (pos <= list.size()) {
        const size_t comma = list.find(',', pos);
        out.push_back(trimAddress(list.substr(
            pos, comma == std::string::npos ? std::string::npos : comma - pos)));
        if (comma == std::string::npos) break;
        pos = comma + 1;
    }
    return out;
}
inline std::string clientAddress(const drogon::HttpRequestPtr& req) {
    if (!req) return {};
    const std::string peer = req->peerAddr().toIp();
    if (!isPrivateAddress(peer)) return peer;
    const std::vector<std::string> chain = splitAddresses(req->getHeader("x-forwarded-for"));
    for (auto it = chain.rbegin(); it != chain.rend(); ++it) {
        if (!it->empty() && isValidIpAddress(*it)) return *it;
    }
    return peer;
}
}
