#pragma once
#include "ApiUtil.h"
#include "Cache.h"
#include <trantor/utils/Logger.h>
#include <string>
namespace utils {
// Single source of truth for the ban-cache key.
//
// The HTTP path and the WebSocket path used two different keys ("gs_ban:" and
// "ban:"). That meant every account was ban-checked against the database
// twice, and a ban (or an account deletion) only invalidated one of the two
// entries, so a banned user could still pass the check for up to 60 seconds.
inline std::string banCacheKey(const std::string& uid) { return "gs_ban:" + uid; }
// Drops both cache tiers for a user whose ban state just changed, so a ban
// (or unbanning) takes effect immediately instead of after the 60s TTL.
// Writers (admin ban/unban, account deletion) must call this after the DB
// update. Thread contract: callerBannedState()/callerActive() perform
// synchronous Redis+DB I/O and must only run on worker-pool threads, never
// on a Drogon I/O (reactor) thread.
inline void invalidateBanCache(const std::string& uid) {
    try { LruCache::instance().del(banCacheKey(uid)); } catch (...) {}
    try { RedisCache::instance().del(banCacheKey(uid)); } catch (...) {}
}
// THE single Postgres boolean parser for authorization decisions.
//
// libpq/Drogon reports boolean columns as text ("t"/"f") and Field::as<bool>()
// may throw on that form or (worse) return false for "t" without throwing, so
// as<bool>() must NEVER be tried first: an authorization boolean read through
// it could silently turn "banned" into "active". Parse the canonical text
// forms first, fall back to as<bool>(), and report unknown (null/malformed)
// via known=false so callers fail closed instead of treating garbage as "not
// banned". Returns the parsed value (meaningful only when known is true).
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
            // Cache entries are an authorization decision. Trust only the two
            // canonical encodings; malformed/stale values must trigger a fresh
            // lookup instead of being treated as "not banned".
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
            // A non-canonical value cannot authorize a mutation. Delete it so
            // every subsequent request can use the DB-backed source of truth.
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
        // Null or malformed authorization state is not proof that the account is active.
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
    // Fail closed: a missing account row or a failed DB/cache lookup is not
    // proof that the account is active. This keeps guarded mutations blocked
    // during an auth-state outage instead of silently allowing them.
    return known && !banned;
}
inline drogon::HttpResponsePtr accountSuspendedResponse() {
    return errorResponse(drogon::k403Forbidden, "account_suspended");
}
}