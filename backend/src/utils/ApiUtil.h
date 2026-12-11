#pragma once
#include "Globals.h"
#include "JsonWrite.h"
#include "JwtUtil.h"
#include <drogon/drogon.h>
#include <algorithm>
#include <drogon/orm/DbClient.h>
#include <limits>
#include <string>
namespace utils {
inline drogon::orm::DbClientPtr resolveDb() {
    if (g_db) return g_db;
    try { return drogon::app().getDbClient(); } catch (...) { return nullptr; }
}
inline drogon::HttpResponsePtr errorResponse(drogon::HttpStatusCode code, const char* token) {
    ::utils::JsonBuilder b(128);
    b.beginObj().strField("error", token ? token : "").endObj();
    auto r = ::utils::jsonResponseStr(b.take());
    r->setStatusCode(code);
    return r;
}
inline drogon::HttpResponsePtr errorResponse(drogon::HttpStatusCode code, const std::string& token) {
    ::utils::JsonBuilder b(128 + token.size());
    b.beginObj().strField("error", token).endObj();
    auto r = ::utils::jsonResponseStr(b.take());
    r->setStatusCode(code);
    return r;
}
// H-2 handler-entry pattern (controller owners): acquire the Governor
// ticket FIRST (RequestOffload tryAdmit), then requestBodyTooLarge(req)
// Content-Length pre-check, then bearerUid(req), then JsonIn::parseBody
// (which itself enforces the <=1MB gate). bearerUid must never precede the
// ticket: token floods would otherwise burn HMAC on the reactor unenforced.
inline bool requestBodyTooLarge(const drogon::HttpRequestPtr& req, std::size_t limit = 1024 * 1024) {
    if (!req) return false;
    const std::string& cl = req->getHeader("Content-Length");
    if (cl.empty()) return req->body().size() > limit;
    long long v = -1;
    for (char c : cl) {
        if (c < '0' || c > '9') return req->body().size() > limit;
        v = v * 10 + (c - '0');
        if (v > static_cast<long long>(limit)) return true;
    }
    return v > static_cast<long long>(limit);
}
inline std::string bearerUid(const drogon::HttpRequestPtr& req) {
    if (!g_jwt || !req) return {};
    const std::string auth = req->getHeader("Authorization");
    // RFC 7235: the auth scheme is case-insensitive ("Bearer"/"bearer"/...).
    if (auth.size() < 8 || auth[6] != ' ') return {};
    for (size_t i = 0; i < 6; ++i) {
        const char c = auth[i];
        const char want = "bearer"[i];
        if (c != want && !(c >= 'A' && c <= 'Z' && static_cast<char>(c - 'A' + 'a') == want))
            return {};
    }
    // String-view token: avoids the auth.substr(7) copy; the view stays
    // valid because `auth` outlives the verify call.
    const std::string_view token(auth.data() + 7, auth.size() - 7);
    if (token.empty() || token.size() > 8192) return {};
    return g_jwt->verifyAccessTokenWithExp(token).userId;
}
inline std::string escapeLike(const std::string& s) {
    std::string o;
    o.reserve(s.size());
    for (char c : s) {
        if (c == '%' || c == '_' || c == '!') o.push_back('!');
        o.push_back(c);
    }
    return o;
}
inline long long parseCents(const std::string& v) {
    // Currency amounts must be a plain decimal representation. std::stoll
    // accepts a numeric prefix (for example "49junk"), so validate every
    // character before converting and guard the multiplication against overflow.
    if (v.empty() || v.size() > 32) return -1;
    const size_t dot = v.find('.');
    if (dot != std::string::npos && v.find('.', dot + 1) != std::string::npos) return -1;
    const std::string whole = dot == std::string::npos ? v : v.substr(0, dot);
    std::string frac = dot == std::string::npos ? std::string{} : v.substr(dot + 1);
    const auto digitsOnly = [](const std::string& s) {
        return !s.empty() && std::all_of(s.begin(), s.end(), [](unsigned char ch) {
            return ch >= '0' && ch <= '9';
        });
    };
    if (!digitsOnly(whole)) return -1;
    if (dot != std::string::npos &&
        (frac.empty() || !digitsOnly(frac) || frac.size() > 2)) return -1;
    try {
        const long long units = std::stoll(whole);
        while (frac.size() < 2) frac.push_back('0');
        const long long minor = std::stoll(frac);
        if (units < 0 || minor < 0 || minor > 99 ||
            units > (std::numeric_limits<long long>::max() - minor) / 100) return -1;
        return units * 100 + minor;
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
    // Canonical identities only: optional leading '+', then 7-15 digits.
    // Anything else (letters, malformed prefixes) yields empty instead of a
    // non-canonical identity that would silently duplicate accounts.
    // Callers that need the raw input fall back to it explicitly.
    const std::string digits = (!d.empty() && d[0] == '+') ? d.substr(1) : d;
    if (digits.size() < 7 || digits.size() > 15) return {};
    for (char c : digits) {
        if (c < '0' || c > '9') return {};
    }
    return d;
}
inline std::string trimAscii(const std::string& s) {
    const size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) return {};
    const size_t b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}
}