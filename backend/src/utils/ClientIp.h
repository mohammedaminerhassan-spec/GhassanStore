#pragma once

#include <drogon/HttpRequest.h>
#include <cstdio>
#include <string>
#include <vector>

namespace utils {

inline bool isPrivateAddress(const std::string& ip) {
    if (ip.empty() || ip.size() > 45) return false;
    if (ip == "::1" || ip == "::ffff:127.0.0.1" || ip.rfind("127.", 0) == 0) return true;
    if (ip.rfind("::ffff:", 0) == 0) return isPrivateAddress(ip.substr(7));
    if (ip.rfind("fc", 0) == 0 || ip.rfind("fd", 0) == 0) return true;
    if (ip.rfind("fe80:", 0) == 0) return true;
    unsigned a = 0, b = 0, c = 0, d = 0;
    char extra = 0;
    if (std::sscanf(ip.c_str(), "%u.%u.%u.%u%c", &a, &b, &c, &d, &extra) != 4) return false;
    if (a > 255 || b > 255 || c > 255 || d > 255) return false;
    if (a == 10) return true;
    if (a == 172 && b >= 16 && b <= 31) return true;
    if (a == 192 && b == 168) return true;
    if (a == 169 && b == 254) return true;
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
    size_t pos = 0;
    while (pos <= list.size() && list.size() <= 1024) {
        const size_t comma = list.find(',', pos);
        out.push_back(trimAddress(list.substr(
            pos, comma == std::string::npos ? std::string::npos : comma - pos)));
        if (comma == std::string::npos) break;
        pos = comma + 1;
    }
    return out;
}

// Every request reaches the backend through nginx (and, in this deployment,
// through a tunnel container), so the peer address is always a private hop.
// Walk the forwarded chain from right to left and return the first hop that is
// not one of our own containers, which is the address a rate limiter or an
// audit log should key on. X-Real-IP alone is never trusted because the edge
// rewrites it from $remote_addr, which is a container address here.
inline std::string clientAddress(const drogon::HttpRequestPtr& req) {
    const std::string peer = req->peerAddr().toIp();
    if (!isPrivateAddress(peer)) return peer;

    const std::vector<std::string> chain = splitAddresses(req->getHeader("x-forwarded-for"));
    for (auto it = chain.rbegin(); it != chain.rend(); ++it) {
        if (!it->empty() && !isPrivateAddress(*it)) return *it;
    }
    return peer;
}

}  // namespace utils