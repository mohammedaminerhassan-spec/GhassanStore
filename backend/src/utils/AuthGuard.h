#pragma once
#include "ApiUtil.h"
#include "Cache.h"
#include <trantor/utils/Logger.h>
#include <string>
namespace utils {
inline std::string banCacheKey(const std::string& uid) { return "gs_ban:" + uid; }
inline void invalidateBanCache(const std::string& uid) {
    try { LruCache::instance().del(banCacheKey(uid)); } catch (...) {}
    try { RedisCache::instance().del(banCacheKey(uid)); } catch (...) {}
}
inline bool parsePgBool(const drogon::orm::Field& field, bool& known) {
    known = false;
    try {
        if (field.isNull()) return false;
    } catch (...) { return false; }
    try {
        const std::string s = field.as<std::string>();
        if (s == "t" || s == "true" || s == "1") { known = true; return true; }
        if (s == "f" || s == "false" || s == "0") { known = true; return false; }
    } catch (...) {}
    try {
        const bool v = field.as<bool>();
        known = true;
        return v;
    } catch (...) {}
    return false;
}
inline bool callerBannedState(const std::string& uid, bool& known) {
    known = false;
    if (uid.empty()) return false;
    const std::string key = banCacheKey(uid);
    try {
        if (auto cached = LruCache::instance().get(key)) {
            if (*cached == "1") { known = true; return true; }
            if (*cached == "0") { known = true; return false; }
            try { LruCache::instance().del(key); } catch (...) {}
        }
    } catch (...) {}
    try {
        std::string val;
        if (RedisCache::instance().get(key, val)) {
            if (val == "1" || val == "0") {
                known = true;
                LruCache::instance().put(key, val, 60);
                return val == "1";
            }
            try { RedisCache::instance().del(key); } catch (...) {}
        }
    } catch (...) {}
    auto db = resolveDb();
    if (!db) return false;
    bool banned = false;
    try {
        auto rows = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", uid);
        if (rows.empty() || rows[0]["is_banned"].isNull()) return false;
        bool parsed = false;
        banned = parsePgBool(rows[0]["is_banned"], parsed);
        if (!parsed) return false;
    } catch (const std::exception& e) {
        LOG_WARN << "ban check failed for user " << uid.substr(0, 8) << "...: " << e.what();
        return false;
    } catch (...) {
        LOG_WARN << "ban check failed for user " << uid.substr(0, 8) << "...: unknown exception";
        return false;
    }
    const std::string banStr = banned ? "1" : "0";
    try { LruCache::instance().put(key, banStr, 60); } catch (...) {}
    try { RedisCache::instance().set(key, banStr, 60); } catch (...) {}
    known = true;
    return banned;
}
inline bool callerActive(const std::string& uid) {
    bool known = false;
    const bool banned = callerBannedState(uid, known);
    return known && !banned;
}
inline drogon::HttpResponsePtr accountSuspendedResponse() {
    return errorResponse(drogon::k403Forbidden, "account_suspended");
}
}