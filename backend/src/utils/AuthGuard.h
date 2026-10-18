#pragma once
#include "ApiUtil.h"
#include "Cache.h"
#include <trantor/utils/Logger.h>
#include <string>
namespace utils {
inline bool callerBannedState(const std::string& uid, bool& known) {
    known = false;
    if (uid.empty()) return false;
    const std::string key = "gs_ban:" + uid;
    try {
        if (auto cached = LruCache::instance().get(key)) {
            known = true;
            return *cached == "1";
        }
    } catch (...) {}
    try {
        std::string val;
        if (RedisCache::instance().get(key, val)) {
            known = true;
            LruCache::instance().put(key, val, 60);
            return val == "1";
        }
    } catch (...) {}
    auto db = resolveDb();
    if (!db) return false;
    bool banned = false;
    try {
        auto rows = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", uid);
        if (rows.empty()) return false;
        try {
            banned = !rows[0]["is_banned"].isNull() && rows[0]["is_banned"].as<bool>();
        } catch (...) {
            try {
                const std::string s = rows[0]["is_banned"].as<std::string>();
                banned = (s == "t" || s == "true" || s == "1");
            } catch (...) {}
        }
    } catch (const std::exception& e) {
        LOG_WARN << "ban check failed for " << uid << ": " << e.what();
        return false;
    } catch (...) {
        LOG_WARN << "ban check failed for " << uid << ": unknown exception";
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
    return !callerBannedState(uid, known);
}
inline drogon::HttpResponsePtr accountSuspendedResponse() {
    return errorResponse(drogon::k403Forbidden, "account_suspended");
}
}