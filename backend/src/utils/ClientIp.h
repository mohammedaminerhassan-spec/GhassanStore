#pragma once
#include <drogon/HttpRequest.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <cstdint>
#include <string>
#include <vector>
namespace utils {
// Strict IP parse: true only for a well-formed IPv4 or IPv6 literal.
// String-prefix tricks ("fc...", "127." + garbage) never parse.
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
    // IPv4-mapped IPv6 literal: classify by the embedded IPv4 address.
    if (ip.rfind("::ffff:", 0) == 0) return isPrivateAddress(ip.substr(7));
    bool isV6 = false;
    unsigned char b[16] = {0};
    size_t nbytes = 0;
    if (!parseIpBytes(ip, isV6, b, nbytes)) return false;
    if (!isV6) {
        if (b[0] == 10) return true;                                    // 10/8
        if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return true;       // 172.16/12
        if (b[0] == 192 && b[1] == 168) return true;                    // 192.168/16
        if (b[0] == 127) return true;                                   // 127/8 loopback
        if (b[0] == 169 && b[1] == 254) return true;                    // 169.254/16 link-local
        if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return true;      // 100.64/10 CGNAT (Docker/cloud LB hops)
        if (b[0] == 0) return true;                                     // 0/8 "this host"
        return false;
    }
    // IPv6: ::1 loopback, ::/128 unspecified.
    bool allZero = true;
    for (size_t i = 0; i < 16; ++i) if (b[i] != 0) { allZero = false; break; }
    if (allZero) return true;
    bool loopback = true;
    for (size_t i = 0; i < 15; ++i) if (b[i] != 0) { loopback = false; break; }
    if (loopback && b[15] == 1) return true;
    if ((b[0] & 0xFE) == 0xFC) return true;                             // fc00::/7 unique-local
    if (b[0] == 0xFE && (b[1] & 0xC0) == 0x80) return true;             // fe80::/10 link-local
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
        // Stop at the FIRST strictly-parsed entry from the right, private or
        // public: that is the client identity as reported by the closest
        // trusted proxy. Continuing left past a private entry let a spoofed
        // left-hand XFF value win whenever the real client sat behind a
        // private hop. Malformed/non-IP entries are skipped, never trusted.
        if (!it->empty() && isValidIpAddress(*it)) return *it;
    }
    return peer;
}
}
