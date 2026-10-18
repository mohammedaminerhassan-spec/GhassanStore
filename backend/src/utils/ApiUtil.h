#pragma once
#include "Globals.h"
#include "JsonWrite.h"
#include "JwtUtil.h"
#include <drogon/drogon.h>
#include <drogon/orm/DbClient.h>
#include <json/json.h>
#include <string>
namespace utils {
inline drogon::orm::DbClientPtr resolveDb() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
inline drogon::HttpResponsePtr errorResponse(drogon::HttpStatusCode code, const char* token) {
    Json::Value e;
    e["error"] = token;
    auto r = ::utils::jsonResponse(e);
    r->setStatusCode(code);
    return r;
}
inline drogon::HttpResponsePtr errorResponse(drogon::HttpStatusCode code, const std::string& token) {
    Json::Value e;
    e["error"] = token;
    auto r = ::utils::jsonResponse(e);
    r->setStatusCode(code);
    return r;
}
inline std::string bearerUid(const drogon::HttpRequestPtr& req) {
    if (!g_jwt || !req) return {};
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0) return {};
    const std::string token = auth.substr(7);
    if (token.empty() || token.size() > 8192) return {};
    return g_jwt->verifyAccessToken(token);
}
inline std::string bearerToken(const drogon::HttpRequestPtr& req) {
    if (!req) return {};
    const std::string auth = req->getHeader("Authorization");
    if (auth.rfind("Bearer ", 0) != 0) return {};
    const std::string token = auth.substr(7);
    if (token.size() > 8192) return {};
    return token;
}
inline std::string escapeLike(const std::string& s) {
    std::string o;
    o.reserve(s.size());
    for (char c : s) {
        if (c == '%' || c == '_' || c == '\\') o.push_back('\\');
        o.push_back(c);
    }
    return o;
}
inline std::string fnv1aHex(const std::string& s) {
    unsigned long long h = 1469598103934665603ULL;
    for (unsigned char c : s) {
        h ^= static_cast<unsigned long long>(c);
        h *= 1099511628211ULL;
    }
    static const char* hex = "0123456789abcdef";
    std::string out(16, '0');
    for (int i = 15; i >= 0; --i) {
        out[static_cast<size_t>(i)] = hex[h & 0xFULL];
        h >>= 4;
    }
    return out;
}
inline long long parseCents(const std::string& v) {
    if (v.empty() || v.size() > 32) return -1;
    const size_t dot = v.find('.');
    try {
        if (dot == std::string::npos) return std::stoll(v) * 100;
        std::string whole = v.substr(0, dot);
        std::string frac = v.substr(dot + 1);
        if (frac.size() > 2) return -1;
        while (frac.size() < 2) frac.push_back('0');
        const long long w = whole.empty() ? 0 : std::stoll(whole);
        const long long f = std::stoll(frac);
        if (w < 0 || f < 0 || f > 99) return -1;
        return w * 100 + f;
    } catch (...) {
        return -1;
    }
}
inline std::string centsToStr(long long c) {
    if (c < 0) c = 0;
    std::string s = std::to_string(c / 100);
    s.push_back('.');
    const long long r = c % 100;
    if (r < 10) s.push_back('0');
    s += std::to_string(r);
    return s;
}
inline std::string normalizePhone(const std::string& in) {
    std::string d;
    d.reserve(in.size());
    for (char c : in) {
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '-' ||
            c == '(' || c == ')' || c == '.' || c == '/')
            continue;
        d.push_back(c);
    }
    if (d.empty()) return {};
    if (d.rfind("00212", 0) == 0) d = "+212" + d.substr(5);
    else if (d.rfind("+212", 0) == 0) {}
    else if (d.rfind("212", 0) == 0 && d.size() > 9) d = "+" + d;
    else if (d.size() == 10 && d[0] == '0') d = "+212" + d.substr(1);
    else if (d.size() == 9 && (d[0] == '6' || d[0] == '7')) d = "+212" + d;
    return d;
}
inline std::string trimAscii(const std::string& s) {
    const size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return {};
    const size_t b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}
}