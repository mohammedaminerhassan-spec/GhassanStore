#include "AuthService.h"
#include <atomic>
#include "PasswordService.h"
#include "utils/HttpClient.h"
#include "../utils/CircuitBreaker.h"
#include "../utils/Globals.h"
#include "../utils/ApiUtil.h"
#include "../utils/AuthGuard.h"
#include "../utils/JsonIn.h"
#include "../utils/MediaCleanup.h"
#include <drogon/orm/Criteria.h>
#include <drogon/orm/Mapper.h>
#include <drogon/drogon.h>
#include <drogon/utils/Utilities.h>
#include <openssl/sha.h>
#include <openssl/x509.h>
#include <openssl/pem.h>
#include <openssl/evp.h>
#include <openssl/crypto.h>
#include <openssl/rand.h>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <mutex>
#include <memory>
#include <cstring>
#include <future>
namespace services {
namespace {
// Commits via Drogon's async commit and blocks the (worker) thread until
// PostgreSQL confirms, so callers never receive tokens whose DB rotation did
// not land (same pattern as OrderController). Bounded wait; false on failure.
bool commitAndWait(std::shared_ptr<drogon::orm::Transaction>& trx) {
    auto done = std::make_shared<std::promise<bool>>();
    trx->setCommitCallback([done](bool ok) {
        try { done->set_value(ok); } catch (...) {}
    });
    trx.reset();
    try {
        auto fut = done->get_future();
        if (fut.wait_for(std::chrono::seconds(10)) != std::future_status::ready) return false;
        return fut.get();
    } catch (...) {
        return false;
    }
}
}  // namespace
AuthService::AuthService(std::shared_ptr<drogon::orm::DbClient> db, std::shared_ptr<::utils::JwtUtil> jwt)
    : db_(std::move(db)), jwt_(std::move(jwt)) {}
AuthResult AuthService::buildSuccess(const std::string& userId, const UserFields& user, const char* provider) {
    AuthResult r;
    r.userId = userId;
    r.userEmail = user.email;
    if (!jwt_) return {false,"","","","session_persistence_failed",{},{}};
    // Uniform user schema (same fields as /me's appendUserJson), serialized
    // once here with JsonBuilder -- no value tree crosses to controllers.
    std::string name = user.name;
    std::string phone = user.phone;
    std::string avatar = user.avatarUri;
    std::string cover;
    std::string accountType = "personal";
    std::string storeDesc;
    std::string storeAddr;
    std::string storeRespTime;
    std::string storePaymentInfo;
    bool isGoogle = user.isGoogle;
    bool isVerified = false, hasSub = false, isBanned = false;
    try {
        if (db_) {
            auto meta = db_->execSqlSync(
                "SELECT name, COALESCE(phone,'') AS phone, COALESCE(avatar_uri,'') AS avatar_uri, COALESCE(cover_uri,'') AS cover_uri, "
                "COALESCE(is_verified,false) AS is_verified, COALESCE(has_subscription,false) AS has_subscription, "
                "COALESCE(is_banned,false) AS is_banned, COALESCE(is_google_account,false) AS is_google_account, "
                "COALESCE(account_type,'personal') AS account_type, "
                "COALESCE(store_description,'') AS store_description, "
                "COALESCE(store_address,'') AS store_address, COALESCE(store_response_time,'') AS store_response_time, COALESCE(store_payment_info,'') AS store_payment_info "
                "FROM merchants WHERE id=$1 LIMIT 1", userId);
            if (!meta.empty()) {
                const auto& row = meta[0];
                const auto strOr = [](const auto& f, const std::string& fb) {
                    try { return f.isNull() ? fb : f.template as<std::string>(); } catch (...) { return fb; }
                };
                const auto boolOr = [](const auto& f, bool fb) {
                    // Single canonical parser (AuthGuard.h): string-first,
                    // fail-visible via `known`. Never Field::as<bool>() first.
                    bool known = false;
                    const bool v = ::utils::parsePgBool(f, known);
                    return known ? v : fb;
                };
                const std::string dbName = strOr(row["name"], "");
                const std::string dbPhone = strOr(row["phone"], "");
                if (!dbPhone.empty()) phone = dbPhone;
                const std::string dbAvatar = strOr(row["avatar_uri"], "");
                const std::string dbCover = strOr(row["cover_uri"], "");
                const std::string acctType = strOr(row["account_type"], "personal");
                if (!dbName.empty()) name = dbName;
                if (!dbAvatar.empty()) avatar = dbAvatar;
                if (!dbCover.empty()) cover = dbCover;
                accountType = acctType.empty() ? "personal" : acctType;
                storeDesc = strOr(row["store_description"], "");
                storeAddr = strOr(row["store_address"], "");
                storeRespTime = strOr(row["store_response_time"], "");
                storePaymentInfo = strOr(row["store_payment_info"], "");
                isVerified = boolOr(row["is_verified"], false);
                hasSub = boolOr(row["has_subscription"], false);
                isBanned = boolOr(row["is_banned"], false);
                isGoogle = isGoogle || boolOr(row["is_google_account"], false);
            }
        }
    } catch (...) {}
    {
        ::utils::JsonBuilder u;
        u.beginObj().strField("id", userId).strField("email", user.email).strField("name", name)
         .strField("phone", phone).strField("avatar_uri", avatar).strField("avatar_url", avatar)
         .strField("cover_uri", cover)
         .boolField("is_verified", isVerified).boolField("has_subscription", hasSub)
         .boolField("is_banned", isBanned).boolField("is_google_account", isGoogle)
         .strField("account_type", accountType).strField("store_description", storeDesc)
         .strField("store_address", storeAddr).strField("store_response_time", storeRespTime)
         .strField("store_payment_info", storePaymentInfo).strField("auth_provider", provider ? provider : "local")
         .endObj();
        r.userJson = u.take();
    }
    r.accessToken = jwt_->generateAccessToken(userId, user.email);
    r.refreshToken = jwt_->generateRefreshToken(userId);
    if (r.accessToken.empty() || r.refreshToken.empty()) {
        return {false,"","","","session_persistence_failed",{}};
    }
    // A DB failure while storing the refresh token FAILS the login: issuing
    // an access token whose paired refresh token was never persisted would
    // strand the client at access-token expiry with no way to rotate (and
    // would silently desync the token family). Callers map this to a 503.
    if (!storeRefreshToken(userId, r.refreshToken)) {
        LOG_WARN << "auth: refresh-token persistence failed for user=" << userId
                 << "; failing login instead of issuing an unpaired access token";
        return {false,"","","","session_persistence_failed",{},{}};
    }
    r.ok = true;
    return r;
}
enum class BanState { Ok = 0, Banned = 1, Indeterminate = 2 };
static BanState accountBanState(const std::shared_ptr<drogon::orm::DbClient>& db, const std::string& userId) {
    if (!db || userId.empty()) return BanState::Indeterminate;
    try {
        auto ban = db->execSqlSync("SELECT is_banned FROM merchants WHERE id=$1 LIMIT 1", userId);
        // A successful query without a matching merchant is not proof that the
        // account is active: OAuth flows must not mint tokens for a vanished
        // or concurrently deleted account.
        if (ban.empty() || ban[0]["is_banned"].isNull()) return BanState::Indeterminate;
        bool known = false;
        const bool banned = ::utils::parsePgBool(ban[0]["is_banned"], known);
        if (!known) return BanState::Indeterminate;
        return banned ? BanState::Banned : BanState::Ok;
    } catch (const std::exception&) {
        LOG_WARN << "ban check unavailable — failing closed (no token will issue)";
        return BanState::Indeterminate;
    } catch (...) {
        LOG_WARN << "ban check unavailable — failing closed (no token will issue)";
        return BanState::Indeterminate;
    }
}
static inline std::string normalizePhoneAuth(const std::string& in) {
    return ::utils::normalizePhone(in);
}
// OAuth avatar allowlist for Facebook/Firebase picture claims: the general
// public-media allowlist (MediaCleanup) OR a known OAuth CDN host, https
// only, no userinfo. Anything else is dropped by callers, never stored.
static bool isAllowedOAuthAvatar(const std::string& url) {
    if (url.empty()) return true;
    if (::utils::MediaCleanup::isAllowedPublicMediaReference(url, false)) return true;
    if (url.rfind("https://", 0) != 0) return false;
    std::string host = url.substr(8);
    const auto end = host.find_first_of("/?#");
    if (end != std::string::npos) host = host.substr(0, end);
    if (host.empty() || host.find('@') != std::string::npos) return false;
    const auto colon = host.find(':');
    if (colon != std::string::npos) host = host.substr(0, colon);
    for (auto& c : host) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    const auto endsWith = [&host](const char* suffix) {
        const std::string s(suffix);
        return host.size() > s.size() && host.compare(host.size() - s.size(), s.size(), s) == 0 &&
               host[host.size() - s.size() - 1] == '.';
    };
    return host == "graph.facebook.com" || host == "platform-lookaside.fbsbx.com" ||
           endsWith(".fbcdn.net") || endsWith(".facebook.com") || endsWith(".googleusercontent.com");
}
AuthResult AuthService::loginNormal(const std::string& identifier, const std::string& password) {
    try {
        std::string login = identifier;
        login.erase(0, login.find_first_not_of(" \t\n\r"));
        login.erase(login.find_last_not_of(" \t\n\r") + 1);
        if (login.empty() || password.empty() || login.size() > 320) return {false,"","","","Invalid credentials",{}};
        std::string normEmail = login;
        for (auto &c : normEmail) c = std::tolower((unsigned char)c);
        const std::string normPhone = normalizePhoneAuth(login);
        auto res = db_->execSqlSync(
            "SELECT id,COALESCE(email,'') AS email,COALESCE(name,'') AS name,COALESCE(phone,'') AS phone,COALESCE(avatar_uri,'') AS avatar_uri,password_hash,is_banned FROM merchants "
            "WHERE lower(email)=$1 OR phone=NULLIF($2,'') OR phone=NULLIF($3,'') "
            "ORDER BY (phone=NULLIF($2,'')) DESC, (lower(email)=$1) DESC, (phone=NULLIF($3,'')) DESC, id LIMIT 1",
            normEmail, normPhone, login);
        if (res.empty()) {
            // Burn the same amount of CPU as a real verification so that a
            // missing account cannot be told apart from a wrong password by
            // timing. The dummy hash used to be rejected by the verifier
            // before deriving anything, which made this path instant.
            try { services::PasswordService::verify("dummy-timing-burn-0123456789", services::PasswordService::dummyHash()); } catch (...) {}
            return {false,"","","","Invalid credentials",{}};
        }
        auto row = res[0];
        // Unknown/malformed ban state fails closed (treated as banned, revealed
        // only after a correct password below, like a real suspension).
        bool banned = true;
        {
            bool known = false;
            const bool parsed = ::utils::parsePgBool(row["is_banned"], known);
            if (known) banned = parsed;
        }
        std::string stored;
        try { stored = row["password_hash"].isNull() ? std::string{} : row["password_hash"].as<std::string>(); } catch (...) { stored.clear(); }
        std::string uid = row["id"].as<std::string>();
        if (stored.empty()) {
            try { services::PasswordService::verify("dummy-timing-burn-0123456789", services::PasswordService::dummyHash()); } catch (...) {}
            return {false,"","","","Invalid credentials",{}};
        }
        const bool ok = services::PasswordService::verify(password, stored);
        if (!ok) return {false,"","","","Invalid credentials",{}};
        // Suspension is revealed only after a correct password: answering
        // before verification let anyone enumerate banned accounts.
        if (banned) return {false,"","","","Account suspended",{}};
        // Upgrade a hash that was created with fewer iterations than the
        // current policy. This is what makes it safe to lower
        // PBKDF2_ITERATIONS on a small instance and raise it again later:
        // nothing is lost while it is lowered, and every account is upgraded
        // to the stronger setting on its next successful login.
        if (services::PasswordService::needsRehash(stored)) {
            try {
                std::string upgraded;
                if (services::PasswordService::hash(password, upgraded)) {
                    db_->execSqlSync("UPDATE merchants SET password_hash=$1 WHERE id=$2", upgraded, uid);
                }
            } catch (...) {}
        }
        return buildSuccess(uid,
            UserFields{row["email"].as<std::string>(), row["name"].as<std::string>(),
                       row["phone"].as<std::string>(), row["avatar_uri"].as<std::string>(), false},
            "local");
    } catch (const std::exception& e) {
        return {false,"","","","internal_error",{}};
    }
}
AuthResult AuthService::signupNormal(const std::string& email, const std::string& name, const std::string& phone, const std::string& password) {
    try {
        if (email.empty() || email.size() > 200 || password.empty() || password.size() > 256) {
            return {false,"","","","Invalid credentials",{}};
        }
        if (name.size() > 200) {
            return {false,"","","","Name too long",{}};
        }
        if (phone.size() > 32) {
            return {false,"","","","Invalid phone",{}};
        }
        if (password.size() < 8) {
            return {false,"","","","Password too short",{}};
        }
        const auto at = email.find('@');
        if (at == std::string::npos || email.find('.', at) == std::string::npos) {
            return {false,"","","","Invalid email",{}};
        }
        std::string normalizedEmail = email;
        normalizedEmail.erase(0, normalizedEmail.find_first_not_of(" \t\n\r"));
        normalizedEmail.erase(normalizedEmail.find_last_not_of(" \t\n\r") + 1);
        for (auto &c : normalizedEmail) c = std::tolower((unsigned char)c);
        const std::string normalizedPhone = normalizePhoneAuth(phone);
        // Duplicate check BEFORE the (expensive) Argon2id hash: a repeat
        // signup must not burn a full KDF derivation just to be rejected.
        // The INSERT ... ON CONFLICT DO NOTHING below stays the race guard.
        try {
            auto dup = db_->execSqlSync("SELECT 1 FROM merchants WHERE lower(email)=$1", normalizedEmail);
            if (!dup.empty()) return {false,"","","","email_already_exists",{}};
        } catch (...) {}
        try {
            if (!normalizedPhone.empty()) {
                auto dupPhone = db_->execSqlSync("SELECT 1 FROM merchants WHERE phone=$1 LIMIT 1", normalizedPhone);
                if (!dupPhone.empty()) return {false,"","","","phone_in_use",{}};
            }
        } catch (...) {}
        std::string storedHash;
        if (!services::PasswordService::hash(password, storedHash)) {
            return {false,"","","","Password hashing failure",{}};
        }
        const std::string id = drogon::utils::getUuid();
        try {
            const std::string phoneToStore = normalizedPhone.empty() ? phone : normalizedPhone;
            auto res = db_->execSqlSync(
                "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash) "
                "VALUES ($1,$2,$3,$4,'','',$5) ON CONFLICT DO NOTHING RETURNING id",
                id, name, phoneToStore, normalizedEmail, storedHash);
            if (res.empty()) {
                // Race guard fired: distinguish email vs phone conflict by
                // re-selecting (pre-checks passed moments ago, so this is a
                // concurrent signup winning one of the unique keys).
                bool emailTaken = false, phoneTaken = false;
                try {
                    emailTaken = !db_->execSqlSync("SELECT 1 FROM merchants WHERE lower(email)=$1 LIMIT 1", normalizedEmail).empty();
                    if (!emailTaken && !normalizedPhone.empty())
                        phoneTaken = !db_->execSqlSync("SELECT 1 FROM merchants WHERE phone=$1 LIMIT 1", normalizedPhone).empty();
                } catch (...) {}
                if (phoneTaken && !emailTaken) return {false,"","","","phone_in_use",{}};
                if (!emailTaken && !phoneTaken)
                    LOG_WARN << "signupNormal: insert conflicted but neither email nor phone re-select matched (concurrent delete?)";
                return {false,"","","","email_already_exists",{}};
            }
            std::string newId = res[0]["id"].as<std::string>();
            return buildSuccess(newId,
                UserFields{normalizedEmail, name, phoneToStore, "", false}, "local");
        } catch (const std::exception& e) {
            std::string msg = e.what();
            if (msg.find("duplicate") != std::string::npos || msg.find("unique") != std::string::npos) {
                bool emailTaken = false, phoneTaken = false;
                try {
                    emailTaken = !db_->execSqlSync("SELECT 1 FROM merchants WHERE lower(email)=$1 LIMIT 1", normalizedEmail).empty();
                    if (!emailTaken && !normalizedPhone.empty())
                        phoneTaken = !db_->execSqlSync("SELECT 1 FROM merchants WHERE phone=$1 LIMIT 1", normalizedPhone).empty();
                } catch (...) {}
                if (phoneTaken && !emailTaken) return {false,"","","","phone_in_use",{}};
                if (!emailTaken && !phoneTaken)
                    LOG_WARN << "signupNormal: unique-violation conflict but neither email nor phone re-select matched";
                return {false,"","","","email_already_exists",{}};
            }
            return {false,"","","","internal_error",{}};
        }
    } catch (const std::exception& e) {
        return {false,"","","","internal_error",{}};
    }
}
AuthResult AuthService::loginGoogle(const std::string& idToken, const std::string&, const std::string& name, const std::string& avatar) {
    std::string verifiedEmail;
    std::string verifiedSub;
    std::string verifiedName;
    std::string verifiedAvatar;
    if (!verifyGoogleIdToken(idToken, verifiedEmail, verifiedSub, &verifiedName, &verifiedAvatar)) {
        return {false,"","","","Invalid Google token: signature/aud/iss/exp failed",{}};
    }
    verifiedEmail.erase(0, verifiedEmail.find_first_not_of(" \t\n\r"));
    verifiedEmail.erase(verifiedEmail.find_last_not_of(" \t\n\r") + 1);
    for (auto &c : verifiedEmail) c = std::tolower((unsigned char)c);
    if (verifiedEmail.empty() || verifiedEmail.size() > 200) {
        return {false,"","","","Invalid Google token: email claim",{}};
    }
    // Prefer the VERIFIED token claims over client-supplied profile fields;
    // the body values are only a fallback when Google sent no claim. The
    // avatar must additionally pass the public-media allowlist (it is shown
    // to other users), otherwise it is dropped rather than stored.
    const std::string effName = verifiedName.empty() ? name : verifiedName;
    std::string effAvatar = verifiedAvatar.empty() ? avatar : verifiedAvatar;
    if (effName.size() > 200) {
        return {false,"","","","Invalid profile name",{}};
    }
    if (effAvatar.size() > 2048) {
        return {false,"","","","Invalid profile avatar",{}};
    }
    if (!effAvatar.empty() && !::utils::MediaCleanup::isAllowedPublicMediaReference(effAvatar, false))
        effAvatar.clear();
    try {
        std::string id;
        auto identity = db_->execSqlSync(
            "SELECT user_id FROM auth_identities WHERE provider='google' AND provider_subject=$1 LIMIT 1", verifiedSub);
        if (!identity.empty()) {
            id = identity[0]["user_id"].as<std::string>();
        } else {
            auto res = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", verifiedEmail);
            if (res.empty()) {
            id = drogon::utils::getUuid();
            try {
                auto ins = db_->execSqlSync(
                    "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,is_google_account) "
                    "VALUES ($1,$2,'',$3,$4,'',true) "
                    "ON CONFLICT DO NOTHING "
                    "RETURNING id",
                    id, effName, verifiedEmail, effAvatar);
                if (!ins.empty()) {
                    id = ins[0]["id"].as<std::string>();
                } else {
                    auto reread = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", verifiedEmail);
                    if (reread.empty()) return {false,"","","","Database error",{}};
                    id = reread[0]["id"].as<std::string>();
                    std::string raceHash;
                    try { raceHash = reread[0]["password_hash"].as<std::string>(); } catch (...) {}
                    if (!raceHash.empty()) {
                        try {
                            auto linked = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                            if (linked.empty()) return {false,"","","","account_exists",{}};
                        } catch (...) { return {false,"","","","internal_error",{}}; }
                    }
                }
            } catch (const std::exception& e) {
                return {false,"","","","internal_error",{}};
            }
            } else {
                id = res[0]["id"].as<std::string>();
                std::string existingHash;
                try { existingHash = res[0]["password_hash"].as<std::string>(); } catch (...) {}
                if (!existingHash.empty()) {
                    try {
                        auto linked = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                        if (linked.empty()) return {false,"","","","account_exists",{}};
                    } catch (...) { return {false,"","","","internal_error",{}}; }
                }
                {
                    const BanState pre = accountBanState(db_, id);
                    if (pre != BanState::Ok)
                        return {false,"","","", pre == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
                }
                try {
                    db_->execSqlSync("UPDATE merchants SET name=$1, avatar_uri=$2 WHERE id=$3 AND COALESCE(account_type,'personal')='personal'", effName, effAvatar, id);
                } catch (...) {}
            }
        }
        {
            const BanState st = accountBanState(db_, id);
            if (st != BanState::Ok)
                return {false,"","","", st == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
        }
        if (!verifiedSub.empty()) {
            try {
                db_->execSqlSync(
                    "INSERT INTO auth_identities (user_id, provider, provider_subject, email) VALUES ($1, 'google', $2, $3) "
                    "ON CONFLICT (provider, provider_subject) DO NOTHING",
                    id, verifiedSub, verifiedEmail);
            } catch (const std::exception& ie) {
                LOG_WARN << "google: identity insert failed user=" << id << ": " << ie.what();
            } catch (...) {
                LOG_WARN << "google: identity insert failed user=" << id;
            }
        }
        return buildSuccess(id, UserFields{verifiedEmail, effName, "", effAvatar, true}, "google");
    } catch (const std::exception& e) {
        return {false,"","","","internal_error",{}};
    }
}
AuthResult AuthService::loginFacebook(const std::string& accessToken) {
    if (accessToken.empty() || accessToken.size() > 2048) {
        return {false,"","","","Invalid Facebook token",{}};
    }
    static ::utils::CircuitBreaker fbBreaker(5, std::chrono::seconds(30));
    if (!fbBreaker.allow()) return {false,"","","","Facebook service unavailable",{}};
    // Single terminal breaker note per login: the flow makes up to three
    // Graph calls, and noting each outcome let a later 200 erase an earlier
    // failure (and vice versa) while leaking the HalfOpen probe slot. The
    // ProbeGuard is dismissed by the first terminal note; if no call reaches
    // a terminal state the guard destructor simply frees the probe slot.
    ::utils::CircuitBreaker::ProbeGuard probeGuard(fbBreaker);
    bool fbNoted = false;
    auto noteFbResult = [&](long code) {
        if (fbNoted) return;
        if (code == 200) { fbBreaker.onSuccess(); fbNoted = true; probeGuard.dismiss(); }
        else if (code == 0 || code >= 500 || code == 401 || code == 403) { fbBreaker.onFailure(); fbNoted = true; probeGuard.dismiss(); }
    };
    try {
        ::utils::HttpClient hc;
        auto urlEncode = [](const std::string& s) {
            std::string o; o.reserve(s.size());
            for (unsigned char c : s) {
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                    (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') o.push_back((char)c);
                else { char b[4]; std::snprintf(b, sizeof(b), "%%%02X", c); o += b; }
            }
            return o;
        };
        const char* appId = std::getenv("FACEBOOK_APP_ID");
        const char* appSecret = std::getenv("FACEBOOK_APP_SECRET");
        const bool hasFbCreds = appId && std::strlen(appId) >= 5 && appSecret && std::strlen(appSecret) > 5;
        const std::string fbAppId = hasFbCreds ? std::string(appId) : "";
        const std::vector<std::string> fbAuth = {"Authorization: Bearer " + accessToken};
        const std::string encToken = urlEncode(accessToken);
        std::string url = "https://graph.facebook.com/v21.0/me?fields=id,name,email,picture.width(200).height(200)";
        auto resp = hc.getWithHeaders(url, fbAuth);
        noteFbResult(resp.code);
        // SEC-01 FIX: verify app_id in BOTH the happy path (200) and the error/fallback path.
        // Previously app_id was only checked in the fallback path, allowing tokens from other
        // Facebook apps to be accepted when the /me endpoint returned 200.
        auto verifyAppId = [&](const std::string& inputToken) -> bool {
            if (!hasFbCreds) return false; // without credentials, token ownership by this app cannot be verified
            std::string appToken = urlEncode(fbAppId) + "|" + urlEncode(std::string(appSecret));
            std::string debugUrl = "https://graph.facebook.com/debug_token?input_token=" + urlEncode(inputToken);
            auto dbg = hc.getWithHeaders(debugUrl, {"Authorization: Bearer " + appToken});
            noteFbResult(dbg.code);
            if (dbg.code != 200 || dbg.body.empty()) return false;
            const auto dj = ::utils::JsonIn::parse(dbg.body);
            if (!dj || !dj->isMember("data") || !(*dj)["data"].isObject()) return false;
            const auto data = (*dj)["data"];
            if (!data.isMember("is_valid") || !data["is_valid"].isBool() || !data["is_valid"].asBool()) return false;
            if (!data.isMember("app_id") || !data["app_id"].isString()) return false;
            return data["app_id"].asString() == fbAppId;
        };
        if (resp.code != 200 || resp.body.empty()) {
            if (!hasFbCreds) return {false,"","","","Invalid Facebook token",{}};
            std::string appToken = urlEncode(fbAppId) + "|" + urlEncode(std::string(appSecret));
            std::string debugUrl = "https://graph.facebook.com/debug_token?input_token=" + encToken;
            auto dbg = hc.getWithHeaders(debugUrl, {"Authorization: Bearer " + appToken});
            noteFbResult(dbg.code);
            if (dbg.code != 200) return {false,"","","","Invalid Facebook token",{}};
            const auto dj = ::utils::JsonIn::parse(dbg.body);
            if (!dj || !dj->isMember("data") || !(*dj)["data"].isObject()) return {false,"","","","Invalid Facebook token",{}};
            const auto data = (*dj)["data"];
            const bool isValid = data.isMember("is_valid") && data["is_valid"].isBool() && data["is_valid"].asBool();
            const std::string dbgAppId = (data.isMember("app_id") && data["app_id"].isString()) ? data["app_id"].asString() : std::string{};
            if (!isValid || dbgAppId != fbAppId) return {false,"","","","Invalid Facebook token",{}};
            std::string userId = (data.isMember("user_id") && data["user_id"].isString()) ? data["user_id"].asString() : std::string{};
            if (userId.empty()) return {false,"","","","Invalid Facebook token",{}};
            url = "https://graph.facebook.com/v21.0/" + userId + "?fields=id,name,email,picture.width(200).height(200)";
            resp = hc.getWithHeaders(url, fbAuth);
            noteFbResult(resp.code);
            if (resp.code != 200) return {false,"","","","Invalid Facebook token",{}};
        } else {
            // Happy path: /me returned 200 — still must verify this token was issued for OUR app.
            if (!verifyAppId(accessToken)) {
                return {false,"","","","Invalid Facebook token: wrong app",{}};
            }
        }
        const auto jDoc = ::utils::JsonIn::parse(resp.body);
        if (!jDoc) return {false,"","","","Invalid Facebook token",{}};
        const ::utils::JsonIn j = *jDoc;
        std::string fbId = j.get("id","").asString();
        std::string fbName = j.get("name","").asString();
        std::string fbEmail = j.get("email","").asString();
        std::string fbAvatar = "";
        if (j.isMember("picture") && j["picture"].isMember("data") && j["picture"]["data"].isMember("url")) {
            fbAvatar = j["picture"]["data"]["url"].asString();
        }
        if (fbId.empty()) return {false,"","","","Invalid Facebook token",{}};
        std::string email = fbEmail;
        if (email.empty()) email = "fb_" + fbId + "@facebook.local";
        email.erase(0, email.find_first_not_of(" \t\n\r"));
        email.erase(email.find_last_not_of(" \t\n\r") + 1);
        for (auto &c : email) c = std::tolower((unsigned char)c);
        if (email.empty() || email.size() > 200) return {false,"","","","Invalid Facebook token",{}};
        if (fbName.size() > 200) return {false,"","","","Invalid Facebook profile",{}};
        if (fbAvatar.size() > 2048) return {false,"","","","Invalid Facebook profile",{}};
        if (!fbAvatar.empty() && !isAllowedOAuthAvatar(fbAvatar)) fbAvatar.clear();
        std::string name = fbName.empty() ? email.substr(0, email.find('@')) : fbName;
        std::string id;
        try {
            auto identity = db_->execSqlSync(
                "SELECT user_id FROM auth_identities WHERE provider='facebook' AND provider_subject=$1 LIMIT 1", fbId);
            drogon::orm::Result res{nullptr};
            if (identity.empty()) {
                res = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", email);
            }
            if (!identity.empty()) {
                id = identity[0]["user_id"].as<std::string>();
            } else if (res.empty()) {
                id = drogon::utils::getUuid();
                try {
                    auto ins = db_->execSqlSync(
                        "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri,password_hash,is_google_account) "
                        "VALUES ($1,$2,'',$3,$4,'','',false) "
                        "ON CONFLICT DO NOTHING "
                        "RETURNING id",
                        id, name, email, fbAvatar);
                    if (!ins.empty()) {
                        id = ins[0]["id"].as<std::string>();
                    } else {
                        auto reread = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", email);
                        if (reread.empty()) return {false,"","","","Database error",{}};
                        id = reread[0]["id"].as<std::string>();
                        std::string raceHash;
                        try { raceHash = reread[0]["password_hash"].as<std::string>(); } catch (...) {}
                        if (!raceHash.empty()) {
                            try {
                                auto linked = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                                if (linked.empty()) return {false,"","","","account_exists",{}};
                            } catch (...) { return {false,"","","","internal_error",{}}; }
                        }
                    }
                } catch (const std::exception&) {
                    try {
                        auto ins2 = db_->execSqlSync(
                            "INSERT INTO merchants (id,name,phone,email,avatar_uri) VALUES ($1,$2,'',$3,$4) "
                            "ON CONFLICT DO NOTHING "
                            "RETURNING id",
                            id, name, email, fbAvatar);
                        if (!ins2.empty()) id = ins2[0]["id"].as<std::string>();
                        else {
                            auto reread2 = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", email);
                            if (reread2.empty()) return {false,"","","","Database error",{}};
                            id = reread2[0]["id"].as<std::string>();
                            std::string raceHash2;
                            try { raceHash2 = reread2[0]["password_hash"].as<std::string>(); } catch (...) {}
                            if (!raceHash2.empty()) {
                                try {
                                    auto linked2 = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                                    if (linked2.empty()) return {false,"","","","account_exists",{}};
                                } catch (...) { return {false,"","","","internal_error",{}}; }
                            }
                        }
                    } catch (const std::exception& e2) {
                        return {false,"","","","internal_error",{}};
                    }
                }
            } else {
                id = res[0]["id"].as<std::string>();
                std::string existingHash;
                try { existingHash = res[0]["password_hash"].as<std::string>(); } catch (...) {}
                if (!existingHash.empty()) {
                    try {
                        auto linked = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                        if (linked.empty()) return {false,"","","","account_exists",{}};
                    } catch (...) { return {false,"","","","internal_error",{}}; }
                }
                {
                    const BanState pre = accountBanState(db_, id);
                    if (pre != BanState::Ok)
                        return {false,"","","", pre == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
                }
                try {
                    db_->execSqlSync("UPDATE merchants SET name=$1, avatar_uri=$2 WHERE id=$3 AND COALESCE(account_type,'personal')='personal'", name, fbAvatar, id);
                } catch (...) {}
            }
            {
                const BanState st = accountBanState(db_, id);
                if (st != BanState::Ok)
                    return {false,"","","", st == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
            }
            if (!fbId.empty()) {
                try {
                    db_->execSqlSync(
                        "INSERT INTO auth_identities (user_id, provider, provider_subject, email) VALUES ($1, 'facebook', $2, $3) "
                        "ON CONFLICT (provider, provider_subject) DO NOTHING",
                        id, fbId, email);
                } catch (const std::exception& ie) {
                    LOG_WARN << "facebook: identity insert failed user=" << id << ": " << ie.what();
                } catch (...) {
                    LOG_WARN << "facebook: identity insert failed user=" << id;
                }
            }
        } catch (const std::exception& e) {
            return {false,"","","","internal_error",{}};
        }
        return buildSuccess(id, UserFields{email, name, "", fbAvatar, false}, "facebook");
    } catch (const std::exception& e) {
        return {false,"","","","internal_error",{}};
    } catch (...) {
        return {false,"","","","Facebook verification failed",{}};
    }
}
static const char* kFirebaseCertsUrl =
    "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com";
static long epochSeconds() {
    return std::chrono::duration_cast<std::chrono::seconds>(
               std::chrono::system_clock::now().time_since_epoch())
        .count();
}
static const char* kGoogleCertsV1 = "https://www.googleapis.com/oauth2/v1/certs";
static const char* kGoogleCertsV3 = "https://www.googleapis.com/oauth2/v3/certs";
static std::string googleCertPemFromJson(const std::string& raw, const std::string& kid) {
    const auto certs = ::utils::JsonIn::parse(raw);
    if (!certs) return {};
    if (certs->isMember(kid.c_str())) return (*certs)[kid.c_str()].asString();
    if (certs->isMember("keys") && (*certs)["keys"].isArray()) {
        for (const auto& k : (*certs)["keys"]) {
            if (k.get("kid", "").asString() != kid) continue;
            if (k.isMember("x5c") && k["x5c"].isArray() && !k["x5c"].empty())
                return k["x5c"][0].asString();
            if (k.isMember("x5c") && k["x5c"].isString()) return k["x5c"].asString();
            break;
        }
        return {};
    }
    if (kid.empty()) {
        const auto m = certs->members();
        if (!m.empty()) return m[0].second.asString();
    }
    return {};
}
namespace {
struct CertCache {
    std::mutex mtx;
    std::condition_variable cv;
    std::string body;
    long cachedAt = 0;
    bool inFlight = false;
    bool lastOk = false;
    bool readIfFresh(long now) {
        return !body.empty() && (now - cachedAt) < 3600;
    }
    // Hard TTL: a cached cert body older than this must never be served,
    // even when refreshes keep failing (stale-forever masked key rotation).
    bool readUsable(long now) const {
        return !body.empty() && cachedAt != 0 && (now - cachedAt) < 86400;
    }
};
}
static std::string fetchGoogleCerts(bool forceRefresh) {
    static CertCache cache;
    static ::utils::CircuitBreaker breaker(5, std::chrono::seconds(60));
    const long now = epochSeconds();
    // A random "kid" forces a refresh; without a floor every request would
    // trigger an outbound fetch (worker-thread DoS). At most one per 30 s.
    static std::atomic<long> lastForcedFetch{0};
    if (forceRefresh) {
        // CAS claim: load+store let every concurrent caller pass the 30s
        // floor simultaneously and stampede the cert endpoint.
        long prev = lastForcedFetch.load(std::memory_order_relaxed);
        for (;;) {
            if (prev != 0 && now - prev < 30) {
                std::lock_guard<std::mutex> lk(cache.mtx);
                return cache.readUsable(now) ? cache.body : std::string{};
            }
            if (lastForcedFetch.compare_exchange_weak(prev, now, std::memory_order_relaxed)) break;
        }
    }
    {
        std::lock_guard<std::mutex> lk(cache.mtx);
        if (!forceRefresh && cache.readIfFresh(now)) return cache.body;
    }
    if (!breaker.allow()) {
        std::lock_guard<std::mutex> lk(cache.mtx);
        return cache.readUsable(now) ? cache.body : std::string{};
    }
    ::utils::CircuitBreaker::ProbeGuard probeGuard(breaker);
    std::string fetched;
    bool ok = false;
    {
        std::unique_lock<std::mutex> lk(cache.mtx);
        if (!forceRefresh && cache.readIfFresh(now)) return cache.body;
        if (cache.inFlight) {
            cache.cv.wait_for(lk, std::chrono::seconds(20), [&] { return !cache.inFlight; });
            return cache.readUsable(now) ? cache.body : std::string{};
        }
        cache.inFlight = true;
    }
    try {
        ::utils::HttpClient hc;
        auto v1 = hc.get(kGoogleCertsV1, "", 8L);
        if (v1.code == 200 && !v1.body.empty()) {
            fetched = v1.body;
            ok = true;
        } else {
            LOG_WARN << "google-verify: certs v1 fetch code=" << v1.code << " err=" << v1.error;
            auto v3 = hc.get(kGoogleCertsV3, "", 8L);
            if (v3.code == 200 && !v3.body.empty()) {
                fetched = v3.body;
                ok = true;
            } else if (v1.code == 0 || v1.code >= 500 || v1.code == 401 || v1.code == 403 ||
                       v3.code == 0 || v3.code >= 500 || v3.code == 401 || v3.code == 403) {
                breaker.onFailure();
            }
        }
    } catch (...) {
        breaker.onFailure();
    }
    {
        std::lock_guard<std::mutex> lk(cache.mtx);
        if (ok) {
            cache.body = std::move(fetched);
            cache.cachedAt = now;
        }
        cache.lastOk = ok;
        cache.inFlight = false;
        cache.cv.notify_all();
    }
    if (ok) breaker.onSuccess();
    std::lock_guard<std::mutex> lk(cache.mtx);
    return forceRefresh ? (ok ? cache.body : std::string())
                        : (cache.readUsable(now) ? cache.body : std::string{});
}
static std::string fetchFirebaseCerts(bool forceRefresh) {
    static CertCache cache;
    static ::utils::CircuitBreaker breaker(5, std::chrono::seconds(60));
    const long now = epochSeconds();
    static std::atomic<long> lastForcedFetch{0};
    if (forceRefresh) {
        // CAS claim: load+store let every concurrent caller pass the 30s
        // floor simultaneously and stampede the cert endpoint.
        long prev = lastForcedFetch.load(std::memory_order_relaxed);
        for (;;) {
            if (prev != 0 && now - prev < 30) {
                std::lock_guard<std::mutex> lk(cache.mtx);
                return cache.readUsable(now) ? cache.body : std::string{};
            }
            if (lastForcedFetch.compare_exchange_weak(prev, now, std::memory_order_relaxed)) break;
        }
    }
    {
        std::lock_guard<std::mutex> lk(cache.mtx);
        if (!forceRefresh && cache.readIfFresh(now)) return cache.body;
    }
    if (!breaker.allow()) {
        LOG_WARN << "firebase-verify: cert breaker open";
        std::lock_guard<std::mutex> lk(cache.mtx);
        return cache.readUsable(now) ? cache.body : std::string{};
    }
    ::utils::CircuitBreaker::ProbeGuard probeGuard(breaker);
    std::string fetched;
    bool ok = false;
    {
        std::unique_lock<std::mutex> lk(cache.mtx);
        if (!forceRefresh && cache.readIfFresh(now)) return cache.body;
        if (cache.inFlight) {
            cache.cv.wait_for(lk, std::chrono::seconds(20), [&] { return !cache.inFlight; });
            return cache.readUsable(now) ? cache.body : std::string{};
        }
        cache.inFlight = true;
    }
    try {
        ::utils::HttpClient hc;
        auto r = hc.get(kFirebaseCertsUrl, "", 8L);
        if (r.code == 200 && !r.body.empty()) {
            fetched = r.body;
            ok = true;
        } else {
            LOG_WARN << "firebase-verify: cert fetch code=" << r.code;
            if (r.code == 0 || r.code >= 500 || r.code == 401 || r.code == 403) breaker.onFailure();
        }
    } catch (...) {
        breaker.onFailure();
    }
    {
        std::lock_guard<std::mutex> lk(cache.mtx);
        if (ok) {
            cache.body = std::move(fetched);
            cache.cachedAt = now;
        }
        cache.lastOk = ok;
        cache.inFlight = false;
        cache.cv.notify_all();
    }
    if (ok) breaker.onSuccess();
    std::lock_guard<std::mutex> lk(cache.mtx);
    return forceRefresh ? (ok ? cache.body : std::string())
                        : (cache.readUsable(now) ? cache.body : std::string{});
}
bool AuthService::verifyFirebaseIdToken(const std::string& idToken, std::string& outEmail, std::string& outName, std::string& outAvatar, bool* outEmailVerified, std::string* outSubject, std::string* outPhone) {
    if (idToken.empty() || idToken.size() > 8192) return false;
    try {
        size_t p1 = idToken.find('.'); size_t p2 = idToken.find('.', p1+1);
        if (p1==std::string::npos||p2==std::string::npos) { LOG_WARN << "firebase-verify: bad shape"; return false; }
        std::string encH = idToken.substr(0,p1);
        std::string encP = idToken.substr(p1+1, p2-p1-1);
        std::string encSig = idToken.substr(p2+1);
        std::string headerJson = ::utils::JwtUtil::base64UrlDecode(encH);
        std::string payload = ::utils::JwtUtil::base64UrlDecode(encP);
        if (headerJson.empty() || payload.empty() || encSig.empty()) { LOG_WARN << "firebase-verify: bad b64"; return false; }
        const auto jhDoc = ::utils::JsonIn::parse(headerJson);
        const auto jDoc = ::utils::JsonIn::parse(payload);
        if (!jhDoc || !jDoc) { LOG_WARN << "firebase-verify: bad header/payload json"; return false; }
        const ::utils::JsonIn jh = *jhDoc;
        const ::utils::JsonIn j = *jDoc;
        if (jh.get("alg","").asString() != "RS256") { LOG_WARN << "firebase-verify: alg=" << jh.get("alg","").asString(); return false; }
        const char* pidEnv = std::getenv("FCM_PROJECT_ID");
        const std::string projectId = (pidEnv && *pidEnv) ? pidEnv : "";
        if (projectId.empty()) {
            LOG_ERROR << "firebase-verify: FCM_PROJECT_ID is not set — cannot verify Firebase ID tokens";
            return false;
        }
        if (j.get("aud","").asString() != projectId) { LOG_WARN << "firebase-verify: aud mismatch"; return false; }
        if (j.get("iss","").asString() != ("https://securetoken.google.com/" + projectId)) { LOG_WARN << "firebase-verify: iss=" << j.get("iss","").asString(); return false; }
        std::string sub = j.get("sub","").asString();
        if (sub.empty()) { LOG_WARN << "firebase-verify: missing sub"; return false; }
        long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
        if (j.get("exp",0).asInt64() < now) { LOG_WARN << "firebase-verify: expired"; return false; }
        if (j.isMember("iat") && j["iat"].isNumeric() && j.get("iat",0).asInt64() > now + 60) { LOG_WARN << "firebase-verify: iat in future"; return false; }
        if (j.isMember("nbf") && j["nbf"].isNumeric() && j.get("nbf",0).asInt64() > now + 60) { LOG_WARN << "firebase-verify: nbf in future"; return false; }
        // Firebase phone-only accounts have no email/email_verified claim.
        // Rejecting them made "sign in with Google/phone" fail randomly
        // depending on which provider the Firebase account used.
        const bool verifiedEmail = j.get("email_verified", false).asBool() &&
                                   !j.get("email", "").asString().empty();
        const std::string phoneClaim = j.get("phone_number", "").asString();
        if (!verifiedEmail && phoneClaim.empty()) {
            LOG_WARN << "firebase-verify: neither a verified email nor a phone claim";
            return false;
        }
        if (outEmailVerified) *outEmailVerified = verifiedEmail;
        if (outSubject) *outSubject = sub;
        if (outPhone) *outPhone = phoneClaim;
        // Never surface an unverified address: callers may otherwise match it
        // to an existing account (e.g. a Google sign-up with the same email).
        outEmail = verifiedEmail ? j.get("email","").asString() : std::string();
        outName = j.get("name","").asString();
        outAvatar = j.get("picture","").asString();
        for (auto &c : outEmail) c = std::tolower((unsigned char)c);
        std::string kid = jh.get("kid","").asString();
        std::string certsJson = fetchFirebaseCerts(false);
        std::string certPem;
        if (!certsJson.empty()) {
            if (const auto certs = ::utils::JsonIn::parse(certsJson); certs && certs->isMember(kid.c_str()))
                certPem = (*certs)[kid.c_str()].asString();
        }
        if (certPem.empty()) {
            certsJson = fetchFirebaseCerts(true);
            if (!certsJson.empty()) {
                if (const auto fc = ::utils::JsonIn::parse(certsJson); fc && fc->isMember(kid.c_str()))
                    certPem = (*fc)[kid.c_str()].asString();
            }
        }
        if (certPem.empty()) { LOG_WARN << "firebase-verify: unknown kid"; return false; }
        std::unique_ptr<BIO, decltype(&BIO_free)> bio(BIO_new_mem_buf(certPem.data(), (int)certPem.size()), BIO_free);
        if (!bio) return false;
        X509* xraw = PEM_read_bio_X509(bio.get(), nullptr, nullptr, nullptr);
        std::unique_ptr<X509, decltype(&X509_free)> x509(xraw, X509_free);
        if (!x509) { LOG_WARN << "firebase-verify: bad cert pem"; return false; }
        std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)> pkey(X509_get_pubkey(x509.get()), EVP_PKEY_free);
        if (!pkey) return false;
        std::string signing = encH + "." + encP;
        std::string sig = ::utils::JwtUtil::base64UrlDecode(encSig);
        if (sig.empty()) return false;
        std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> ctx(EVP_MD_CTX_new(), EVP_MD_CTX_free);
        if (!ctx) return false;
        bool ok = EVP_DigestVerifyInit(ctx.get(), nullptr, EVP_sha256(), nullptr, pkey.get())==1
               && EVP_DigestVerifyUpdate(ctx.get(), signing.data(), signing.size())==1
               && EVP_DigestVerifyFinal(ctx.get(), reinterpret_cast<const unsigned char*>(sig.data()), sig.size())==1;
        if (!ok) LOG_WARN << "firebase-verify: signature mismatch";
        return ok;
    } catch (...) { return false; }
}
AuthResult AuthService::loginFirebase(const std::string& idToken) {
    if (idToken.empty() || idToken.size() > 8192) return {false,"","","","Invalid Firebase token",{}};
    std::string email, name, avatar;
    std::string sub;
    std::string phoneClaim;
    if (!verifyFirebaseIdToken(idToken, email, name, avatar, nullptr, &sub, &phoneClaim)) return {false,"","","","Invalid Firebase token",{}};
    if (name.size() > 200 || avatar.size() > 2048 || email.size() > 200) return {false,"","","","Invalid Firebase token",{}};
    if (!avatar.empty() && !isAllowedOAuthAvatar(avatar)) avatar.clear();
    try {
        if (sub.empty()) return {false,"","","","Invalid Firebase token",{}};
        std::string id;
        auto identity = db_->execSqlSync(
            "SELECT user_id FROM auth_identities WHERE provider='firebase' AND provider_subject=$1 LIMIT 1", sub);
        if (!identity.empty()) {
            id = identity[0]["user_id"].as<std::string>();
        } else if (!email.empty()) {
            auto res = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", email);
            if (res.empty()) {
                id = drogon::utils::getUuid();
                try {
                    auto ins = db_->execSqlSync(
                        "INSERT INTO merchants (id,name,phone,email,avatar_uri,cover_uri) VALUES ($1,$2,'',$3,$4,'') "
                        "ON CONFLICT DO NOTHING RETURNING id",
                        id, name, email, avatar);
                    if (!ins.empty()) id = ins[0]["id"].as<std::string>();
                    else {
                        auto rr = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", email);
                        if (rr.empty()) return {false,"","","","Database error",{}};
                        id = rr[0]["id"].as<std::string>();
                        std::string rh; try { rh = rr[0]["password_hash"].as<std::string>(); } catch (...) {}
                        if (!rh.empty()) {
                            auto lk = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                            if (lk.empty()) return {false,"","","","account_exists",{}};
                        }
                    }
                } catch (...) { return {false,"","","","internal_error",{}}; }
            } else {
                id = res[0]["id"].as<std::string>();
                std::string eh; try { eh = res[0]["password_hash"].as<std::string>(); } catch (...) {}
                if (!eh.empty()) {
                    auto lk = db_->execSqlSync("SELECT 1 FROM auth_identities WHERE user_id=$1 LIMIT 1", id);
                    if (lk.empty()) return {false,"","","","account_exists",{}};
                }
                {
                    const BanState pre = accountBanState(db_, id);
                    if (pre != BanState::Ok)
                        return {false,"","","", pre == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
                }
                try { db_->execSqlSync("UPDATE merchants SET name=$1, avatar_uri=$2 WHERE id=$3 AND COALESCE(account_type,'personal')='personal'", name, avatar, id); } catch (...) {}
            }
        } else {
            id = drogon::utils::getUuid();
            const std::string pseudo = "phone+" + sub.substr(0, 24) + "@firebase.local";
            try {
                auto ins = db_->execSqlSync(
                    "INSERT INTO merchants (id,name,phone,email,avatar_uri) VALUES ($1,$2,$3,$4,'') "
                    "ON CONFLICT DO NOTHING RETURNING id",
                    id, name.empty() ? "Phone user" : name, phoneClaim, pseudo);
                if (!ins.empty()) id = ins[0]["id"].as<std::string>();
                else {
                    // Pseudo-email collision without a linked firebase identity
                    // (the identity lookup above missed) must never be claimed:
                    // it is either a pre-created password account squatting the
                    // address or a data corruption. Fail closed.
                    auto rr = db_->execSqlSync("SELECT id, COALESCE(password_hash,'') AS password_hash FROM merchants WHERE lower(email)=$1", pseudo);
                    if (rr.empty()) return {false,"","","","Database error",{}};
                    std::string ph;
                    try { ph = rr[0]["password_hash"].as<std::string>(); } catch (...) {}
                    if (!ph.empty()) return {false,"","","","account_exists",{}};
                    id = rr[0]["id"].as<std::string>();
                }
            } catch (...) { return {false,"","","","internal_error",{}}; }
            email = pseudo;
        }
        {
            const BanState st = accountBanState(db_, id);
            if (st != BanState::Ok)
                return {false,"","","", st == BanState::Banned ? "Account suspended" : "service_unavailable",{}};
        }
        try {
            db_->execSqlSync(
                "INSERT INTO auth_identities (user_id, provider, provider_subject, email) VALUES ($1,'firebase',$2,$3) "
                "ON CONFLICT (provider, provider_subject) DO NOTHING",
                id, sub, email);
        } catch (const std::exception& ie) {
            LOG_WARN << "firebase: identity insert failed user=" << id << ": " << ie.what();
        } catch (...) {
            LOG_WARN << "firebase: identity insert failed user=" << id;
        }
        return buildSuccess(id, UserFields{email, name, "", avatar, false}, "firebase");
    } catch (...) { return {false,"","","","internal_error",{}}; }
}
// Same JWT_REFRESH_TTL_DAYS clamp as JwtUtil::refreshTtl(): the database row
// and the signed token must expire together.
static long long refreshTokenTtlDays() {
    static const long long days = [] {
        long long d = 7;
        if (const char* e = std::getenv("JWT_REFRESH_TTL_DAYS")) {
            try { d = std::stoll(e); } catch (...) {}
        }
        return d < 1 ? 1 : (d > 365 ? 365 : d);
    }();
    return days;
}
static std::string sha256Hex(const std::string& s){
    unsigned char h[SHA256_DIGEST_LENGTH];
    SHA256(reinterpret_cast<const unsigned char*>(s.data()), s.size(), h);
    char out[65]; for(int i=0;i<32;i++) snprintf(out+i*2,3,"%02x",h[i]); out[64]=0;
    OPENSSL_cleanse(h, sizeof(h));
    return std::string(out);
}
bool AuthService::hasRefreshFamilyColumn() {
    static std::atomic<int> cached{-1};
    // Negative verdicts are cached for 60s too: re-querying information_schema
    // (and re-logging the warning) on every refresh-store/rotate call turned
    // a missing migration into a per-login query + log flood. Positive
    // verdicts stay cached forever (schema only grows via migration 19).
    static std::atomic<long> nextNegativeCheck{0};
    const int cachedValue = cached.load(std::memory_order_relaxed);
    if (cachedValue == 1) return true;
    if (cachedValue == 0 && epochSeconds() < nextNegativeCheck.load(std::memory_order_relaxed)) return false;
    int verdict = 0;
    try {
        auto db = ::utils::resolveDb();
        if (db) {
            auto r = db->execSqlSync(
                "SELECT count(*) AS n FROM information_schema.columns "
                "WHERE column_name='family_id' AND table_name IN ('refresh_tokens','refresh_token_reuse')");
            const int n = r.empty() ? 0 : r[0]["n"].as<int>();
            verdict = (n == 2) ? 1 : 0;
        }
    } catch (...) { verdict = 0; }
    if (verdict == 1) cached.store(1, std::memory_order_relaxed);
    else {
        cached.store(0, std::memory_order_relaxed);
        nextNegativeCheck.store(epochSeconds() + 60, std::memory_order_relaxed);
    }
    if (verdict == 0) {
        LOG_WARN << "refresh_tokens.family_id or refresh_token_reuse.family_id is missing; "
                 << "refresh-token family revocation is disabled. "
                 << "Run backend/database/migrate-prod.sh to apply migration 19.";
    }
    return verdict == 1;
}
bool AuthService::storeRefreshToken(const std::string& userId, const std::string& token) {
    try {
        std::string id = drogon::utils::getUuid();
        std::string hash = sha256Hex(token);
        if (hasRefreshFamilyColumn()) {
            const std::string family = jtiOf(token);
            db_->execSqlSync("INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at,family_id) VALUES ($1,$2,$3,NOW() + INTERVAL '" + std::to_string(refreshTokenTtlDays()) + " days',$4)",
                             id, userId, hash, family);
        } else {
            db_->execSqlSync("INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at) VALUES ($1,$2,$3,NOW() + INTERVAL '" + std::to_string(refreshTokenTtlDays()) + " days')",
                             id, userId, hash);
        }
        return true;
    } catch (...) {
        return false;
    }
}
std::string AuthService::jtiOf(const std::string& token) {
    try {
        const size_t firstDot = token.find('.');
        if (firstDot == std::string::npos) return "";
        const size_t secondDot = token.find('.', firstDot + 1);
        if (secondDot == std::string::npos) return "";
        const std::string decoded = ::utils::JwtUtil::base64UrlDecode(token.substr(firstDot + 1, secondDot - firstDot - 1));
        const auto j = ::utils::JsonIn::parse(decoded);
        if (!j) return "";
        std::string jti = j->get("jti", "").asString();
        if (jti.size() > 128) return "";
        return jti;
    } catch (...) {
        return "";
    }
}
bool AuthService::revokeRefreshToken(const std::string& token) {
    try {
        std::string hash = sha256Hex(token);
        db_->execSqlSync("DELETE FROM refresh_tokens WHERE token_hash=$1", hash);
        return true;
    } catch (const std::exception& e) {
        LOG_WARN << "revokeRefreshToken failed: " << e.what();
        return false;
    } catch (...) { return false; }
}
AuthService::RefreshResult AuthService::refreshAccessRotating(const std::string& refreshToken) {
    RefreshResult out;
    try {
        if (!jwt_) return out;
        const std::string userId = jwt_->verifyRefreshToken(refreshToken);
        if (userId.empty()) return out;
        std::string hash = sha256Hex(refreshToken);
        auto res = db_->execSqlSync("SELECT email, is_banned FROM merchants WHERE id=$1", userId);
        if (res.empty()) return out;
        {
            bool known = false;
            const bool banned = ::utils::parsePgBool(res[0]["is_banned"], known);
            // NULL/malformed ban state is indeterminate: deny below.
            if (!known) {
                LOG_WARN << "Refresh denied: ban state indeterminate for user " << userId;
                return out;
            }
            if (banned) {
                try { db_->execSqlSync("DELETE FROM refresh_tokens WHERE user_id=$1", userId); } catch (...) {}
                LOG_WARN << "Refresh blocked for banned user " << userId;
                return out;
            }
        }
        std::string email = res[0]["email"].as<std::string>();
        std::string jti = jtiOf(refreshToken);
        std::shared_ptr<drogon::orm::Transaction> trx;
        try {
            trx = db_->newTransaction();
            if (!trx) return out;
            try { trx->execSqlSync("SET LOCAL statement_timeout='10s'"); } catch (...) {}
            // Advisory lock under a savepoint: a swallowed failure here would
            // otherwise leave the transaction aborted for every later stmt.
            try {
                trx->execSqlSync("SAVEPOINT lock_sp");
                try {
                    trx->execSqlSync("SELECT pg_advisory_xact_lock(hashtext($1))", hash);
                    trx->execSqlSync("RELEASE SAVEPOINT lock_sp");
                } catch (...) {
                    try { trx->execSqlSync("ROLLBACK TO SAVEPOINT lock_sp"); } catch (...) {}
                    try { trx->execSqlSync("RELEASE SAVEPOINT lock_sp"); } catch (...) {}
                }
            } catch (...) {}
            drogon::orm::Result locked{nullptr};
            std::string lockedFamily;
            const bool familyCol = hasRefreshFamilyColumn();
            if (familyCol) {
                locked = trx->execSqlSync(
                    "SELECT user_id, expires_at, family_id FROM refresh_tokens WHERE token_hash=$1 AND expires_at > NOW() FOR UPDATE",
                    hash);
                if (!locked.empty()) {
                    try { lockedFamily = locked[0]["family_id"].as<std::string>(); } catch (...) {}
                }
            } else {
                locked = trx->execSqlSync(
                    "SELECT user_id, expires_at FROM refresh_tokens WHERE token_hash=$1 AND expires_at > NOW() FOR UPDATE",
                    hash);
            }
            if (locked.empty()) {
                bool wasConsumed = false;
                try {
                    trx->execSqlSync("SAVEPOINT tomb_sp");
                    try {
                        auto tomb = trx->execSqlSync(
                            "SELECT 1 FROM refresh_token_reuse WHERE token_hash=$1 LIMIT 1", hash);
                        wasConsumed = !tomb.empty();
                        trx->execSqlSync("RELEASE SAVEPOINT tomb_sp");
                    } catch (...) {
                        try { trx->execSqlSync("ROLLBACK TO SAVEPOINT tomb_sp"); } catch (...) {}
                        try { trx->execSqlSync("RELEASE SAVEPOINT tomb_sp"); } catch (...) {}
                        wasConsumed = false;
                    }
                } catch (...) {
                    wasConsumed = false;
                }
                try { trx->rollback(); } catch (...) {}
                if (wasConsumed) {
                    LOG_WARN << "Refresh replay detected (tombstone hit) for user " << userId;
                    try {
                        std::string famId;
                        long long consumedAgeSec = -1;
                        if (hasRefreshFamilyColumn()) {
                            try {
                                auto tomb = db_->execSqlSync(
                                    "SELECT family_id, EXTRACT(EPOCH FROM (NOW()-consumed_at))::bigint AS age "
                                    "FROM refresh_token_reuse WHERE token_hash=$1 LIMIT 1",
                                    hash);
                                if (!tomb.empty()) {
                                    if (!tomb[0]["family_id"].isNull()) famId = tomb[0]["family_id"].as<std::string>();
                                    if (!tomb[0]["age"].isNull()) consumedAgeSec = tomb[0]["age"].as<long long>();
                                }
                            } catch (...) {}
                            // No unordered fallback family pick: LIMIT 1 with
                            // no ORDER BY could revoke an unrelated family
                            // (or none). Empty famId falls through to the
                            // revoke-all branch below.
                        }
                        // A retry or a second in-flight refresh reuses the same
                        // token within seconds. Revoking the family there logs
                        // the user out everywhere; keep the family for a short
                        // grace window and revoke only a later replay.
                        constexpr long long kReuseGraceSec = 15;
                        if (consumedAgeSec >= 0 && consumedAgeSec <= kReuseGraceSec) {
                            LOG_WARN << "Refresh reuse within grace window (" << consumedAgeSec
                                     << "s) for user " << userId << " - rotating within family";
                            // Grace rotation: the presented token was already
                            // consumed; its successor may have been lost when
                            // the client crashed before persisting it. A
                            // plain failure here made the client retry the
                            // dead token until the window lapsed and the
                            // whole family was revoked (observed live).
                            // Instead tombstone the family's current token
                            // and issue a fresh pair in the same family; the
                            // successor's holder receives the same grace
                            // treatment on its next refresh.
                            if (!famId.empty() && famId.size() <= 128 && hasRefreshFamilyColumn()) {
                                std::shared_ptr<drogon::orm::Transaction> gtrx;
                                try {
                                    gtrx = db_->newTransaction();
                                    if (gtrx) {
                                        gtrx->execSqlSync("SET LOCAL statement_timeout='10s'");
                                        gtrx->execSqlSync(
                                            "INSERT INTO refresh_token_reuse(token_hash, user_id, family_id, consumed_at) "
                                            "SELECT token_hash, user_id, family_id, NOW() FROM refresh_tokens "
                                            "WHERE user_id=$1 AND family_id=$2 ON CONFLICT DO NOTHING",
                                            userId, famId);
                                        gtrx->execSqlSync(
                                            "DELETE FROM refresh_tokens WHERE user_id=$1 AND family_id=$2",
                                            userId, famId);
                                        std::string graceRefresh = jwt_->generateRefreshToken(userId);
                                        std::string graceAccess = graceRefresh.empty()
                                            ? std::string{} : jwt_->generateAccessToken(userId, email);
                                        if (!graceRefresh.empty() && !graceAccess.empty()) {
                                            gtrx->execSqlSync(
                                                "INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at,family_id) VALUES ($1,$2,$3,NOW() + INTERVAL '" + std::to_string(refreshTokenTtlDays()) + " days',$4)",
                                                drogon::utils::getUuid(), userId, sha256Hex(graceRefresh), famId);
                                            if (commitAndWait(gtrx)) {
                                                out.accessToken = graceAccess;
                                                out.refreshToken = graceRefresh;
                                                out.userId = userId;
                                                out.ok = true;
                                                return out;
                                            }
                                        } else {
                                            try { gtrx->rollback(); } catch (...) {}
                                        }
                                    }
                                } catch (...) {
                                    if (gtrx) { try { gtrx->rollback(); } catch (...) {} }
                                }
                            }
                            return out;  // grace failure must not revoke the family
                        } else if (!famId.empty() && famId.size() <= 128) {
                            db_->execSqlSync(
                                "DELETE FROM refresh_tokens WHERE user_id=$1 AND family_id=$2",
                                userId, famId);
                            LOG_WARN << "Invalidated refresh family " << famId
                                     << " for user " << userId;
                        } else {
                            // Unknown family (e.g. pre-migration tombstone
                            // whose family_id was never backfilled): fail
                            // safe and revoke every refresh token the user
                            // has instead of revoking nothing.
                            db_->execSqlSync(
                                "DELETE FROM refresh_tokens WHERE user_id=$1", userId);
                            LOG_WARN << "Refresh replay with unknown family; revoked all refresh tokens for user " << userId;
                        }
                    } catch (...) {
                        LOG_WARN << "Family invalidation failed (schema missing?) for user " << userId;
                    }
                } else {
                    LOG_WARN << "Refresh token not found (race or expired) for user " << userId;
                }
                return out;
            }
            // The stored row (found by token hash, FOR UPDATE) must belong to
            // the JWT subject; a mismatch is tampering or data corruption.
            try {
                if (locked[0]["user_id"].isNull() || locked[0]["user_id"].as<std::string>() != userId) {
                    LOG_WARN << "Refresh denied: token row user mismatch for user " << userId;
                    try { trx->rollback(); } catch (...) {}
                    return out;
                }
            } catch (...) {
                try { trx->rollback(); } catch (...) {}
                return out;
            }
            std::string newRefresh = jwt_->generateRefreshToken(userId);
            if (newRefresh.empty()) {
                try { trx->rollback(); } catch (...) {}
                return out;
            }
            const std::string newHash = sha256Hex(newRefresh);
            trx->execSqlSync("DELETE FROM refresh_tokens WHERE token_hash=$1", hash);
            const std::string familyId = !lockedFamily.empty()
                                             ? lockedFamily
                                             : (jti.empty() ? newHash.substr(0, 32) : jti);
            // Tombstone insert under a savepoint: a swallowed schema error
            // here would abort the transaction and silently fail the whole
            // rotation at the refresh_tokens INSERT below.
            try {
                trx->execSqlSync("SAVEPOINT reuse_sp");
                try {
                    if (familyCol) {
                        trx->execSqlSync(
                            "INSERT INTO refresh_token_reuse(token_hash, user_id, family_id, consumed_at) VALUES ($1,$2,$3,NOW()) ON CONFLICT DO NOTHING",
                            hash, userId, familyId);
                    } else {
                        trx->execSqlSync(
                            "INSERT INTO refresh_token_reuse(token_hash, user_id, consumed_at) VALUES ($1,$2,NOW()) ON CONFLICT DO NOTHING",
                            hash, userId);
                    }
                    trx->execSqlSync("RELEASE SAVEPOINT reuse_sp");
                } catch (...) {
                    try { trx->execSqlSync("ROLLBACK TO SAVEPOINT reuse_sp"); } catch (...) {}
                    try { trx->execSqlSync("RELEASE SAVEPOINT reuse_sp"); } catch (...) {}
                }
            } catch (...) {}
            bool inserted = false;
            try {
                if (familyCol) {
                    trx->execSqlSync(
                        "INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at,family_id) VALUES ($1,$2,$3,NOW() + INTERVAL '" + std::to_string(refreshTokenTtlDays()) + " days',$4)",
                        drogon::utils::getUuid(), userId, newHash, familyId);
                } else {
                    trx->execSqlSync(
                        "INSERT INTO refresh_tokens (id,user_id,token_hash,expires_at) VALUES ($1,$2,$3,NOW() + INTERVAL '" + std::to_string(refreshTokenTtlDays()) + " days')",
                        drogon::utils::getUuid(), userId, newHash);
                }
                inserted = true;
            } catch (...) { inserted = false; }
            if (!inserted) {
                try { trx->rollback(); } catch (...) {}
                return out;
            }
            std::string newAccess = jwt_->generateAccessToken(userId, email);
            if (newAccess.empty()) {
                try { trx->rollback(); } catch (...) {}
                return out;
            }
            if (!commitAndWait(trx)) {
                LOG_WARN << "refresh rotation commit FAILED for user " << userId
                         << "; not issuing tokens the DB did not confirm";
                return out;
            }
            out.accessToken = newAccess;
            out.refreshToken = newRefresh;
            out.userId = userId;
            out.ok = true;
            return out;
        } catch (...) {
            // Explicit rollback: mid-rotation the old token row may already
            // be deleted inside this transaction; rolling back restores it
            // so the client can retry the same refresh token. (Relying on
            // the destructor alone leaves an aborted transaction to async
            // cleanup while the caller immediately retries.)
            if (trx) { try { trx->rollback(); } catch (...) {} }
            return out;
        }
    } catch (...) { return out; }
}
bool AuthService::verifyGoogleIdToken(const std::string& idToken, std::string& outEmail, std::string& outSubject,
                                      std::string* outName, std::string* outAvatar) {
    if (idToken.empty() || idToken.size() > 8192) return false;
    try {
        size_t p1 = idToken.find('.'); size_t p2 = idToken.find('.', p1+1);
        if (p1==std::string::npos||p2==std::string::npos) return false;
        std::string encH = idToken.substr(0,p1);
        std::string encP = idToken.substr(p1+1, p2-p1-1);
        std::string encSig = idToken.substr(p2+1);
        std::string headerJson = ::utils::JwtUtil::base64UrlDecode(encH);
        std::string payload = ::utils::JwtUtil::base64UrlDecode(encP);
        if (headerJson.empty() || payload.empty() || encSig.empty()) { LOG_WARN << "google-verify: bad token shape"; return false; }
        const auto jhDoc = ::utils::JsonIn::parse(headerJson);
        const auto jDoc = ::utils::JsonIn::parse(payload);
        if (!jhDoc || !jDoc) { LOG_WARN << "google-verify: bad header/payload json"; return false; }
        const ::utils::JsonIn jh = *jhDoc;
        const ::utils::JsonIn j = *jDoc;
        if (jh.get("alg","").asString() != "RS256") { LOG_WARN << "google-verify: alg=" << jh.get("alg","").asString(); return false; }
        outEmail = j.get("email","").asString();
        outSubject = j.get("sub","").asString();
        // Verified profile claims (only trustworthy once the signature check
        // at the end passes; callers must only use them on success).
        if (outName) *outName = j.isMember("name") && j["name"].isString() ? j["name"].asString() : std::string{};
        if (outAvatar) *outAvatar = j.isMember("picture") && j["picture"].isString() ? j["picture"].asString() : std::string{};
        if (outEmail.empty() || outSubject.empty()) { LOG_WARN << "google-verify: missing email/sub"; return false; }
        long now = std::chrono::duration_cast<std::chrono::seconds>(std::chrono::system_clock::now().time_since_epoch()).count();
        if (!j.isMember("exp") || !j["exp"].isNumeric()) { LOG_WARN << "google-verify: missing exp"; return false; }
        long exp = j.get("exp", 0).asInt64();
        if (exp <= 0 || exp < now) { LOG_WARN << "google-verify: expired/missing exp"; return false; }
        long iat = j.get("iat", 0).asInt64();
        if (iat > 0 && iat > now + 60) { LOG_WARN << "google-verify: iat in future"; return false; }
        if (j.isMember("nbf") && j["nbf"].isNumeric() && j.get("nbf",0).asInt64() > now + 60) { LOG_WARN << "google-verify: nbf in future"; return false; }
        std::string aud = j.get("aud","").asString();
        if (aud.empty()) return false;
        const char* expectedAud = std::getenv("GOOGLE_CLIENT_ID");
        if (!expectedAud || std::string(expectedAud).size() < 5) {
            LOG_ERROR << "GOOGLE_CLIENT_ID must be configured — fail-closed";
            return false;
        }
        bool audMatched = false;
        std::string_view expView(expectedAud);
        size_t start = 0;
        while (start < expView.size()) {
            size_t comma = expView.find_first_of(", ", start);
            size_t len = (comma == std::string_view::npos) ? expView.size() - start : comma - start;
            if (len > 0) {
                std::string_view candidate = expView.substr(start, len);
                if (candidate == aud) {
                    audMatched = true;
                    break;
                }
            }
            if (comma == std::string_view::npos) break;
            start = comma + 1;
        }
        if (!audMatched) {
            LOG_WARN << "Google aud mismatch: got " << aud << " expected " << expectedAud;
            return false;
        }
        std::string issStr = j.get("iss","").asString();
        if (issStr != "https://accounts.google.com" && issStr != "accounts.google.com") { LOG_WARN << "google-verify: iss=" << issStr; return false; }
        bool emailVerified = false;
        if (j.isMember("email_verified")) {
            if (j["email_verified"].isBool()) emailVerified = j["email_verified"].asBool();
            else if (j["email_verified"].isString()) emailVerified = (j["email_verified"].asString() == "true");
        }
        if (!emailVerified) { LOG_WARN << "google-verify: email_verified missing/false"; return false; }
        std::string kid = jh.get("kid","").asString();
        std::string certPem;
        {
            const std::string certsJson = fetchGoogleCerts(false);
            if (!certsJson.empty()) certPem = googleCertPemFromJson(certsJson, kid);
        }
        if (certPem.empty() && !kid.empty()) {
            const std::string fresh = fetchGoogleCerts(true);
            if (!fresh.empty()) certPem = googleCertPemFromJson(fresh, kid);
        }
        if (certPem.empty()) { LOG_WARN << "google-verify: unknown kid=" << kid; return false; }
        if (certPem.find("-----BEGIN") == std::string::npos) {
            std::string b64 = certPem;
            if (b64.find("[")!=std::string::npos) return false;
            std::string pem = "-----BEGIN CERTIFICATE-----\n";
            for (size_t i=0;i<b64.size();i+=64) pem += b64.substr(i,64) + "\n";
            pem += "-----END CERTIFICATE-----\n";
            certPem = pem;
        }
        std::unique_ptr<BIO, decltype(&BIO_free)> bio(BIO_new_mem_buf(certPem.data(), (int)certPem.size()), BIO_free);
        if (!bio) return false;
        X509* x509raw = PEM_read_bio_X509(bio.get(), nullptr, nullptr, nullptr);
        std::unique_ptr<X509, decltype(&X509_free)> x509(x509raw, X509_free);
        std::unique_ptr<EVP_PKEY, decltype(&EVP_PKEY_free)> pkey(nullptr, EVP_PKEY_free);
        if (x509) {
            pkey.reset(X509_get_pubkey(x509.get()));
        } else {
            std::unique_ptr<BIO, decltype(&BIO_free)> b2(BIO_new_mem_buf(certPem.data(), (int)certPem.size()), BIO_free);
            if (!b2) return false;
            pkey.reset(PEM_read_bio_PUBKEY(b2.get(), nullptr, nullptr, nullptr));
        }
        if (!pkey) return false;
        std::string signing = encH + "." + encP;
        std::string sig = ::utils::JwtUtil::base64UrlDecode(encSig);
        if (sig.empty()) return false;
        std::unique_ptr<EVP_MD_CTX, decltype(&EVP_MD_CTX_free)> ctx(EVP_MD_CTX_new(), EVP_MD_CTX_free);
        if (!ctx) return false;
        bool ok=false;
        if (EVP_DigestVerifyInit(ctx.get(), nullptr, EVP_sha256(), nullptr, pkey.get())==1) {
            if (EVP_DigestVerifyUpdate(ctx.get(), signing.data(), signing.size())==1) {
                if (EVP_DigestVerifyFinal(ctx.get(), reinterpret_cast<const unsigned char*>(sig.data()), sig.size())==1) ok=true;
            }
        }
        if (!ok) LOG_WARN << "google-verify: RS256 signature mismatch kid=" << kid;
        return ok;
    } catch (...) { return false; }
}
}
