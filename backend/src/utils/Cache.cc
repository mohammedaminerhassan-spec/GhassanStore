#include "Cache.h"
#include "Config.h"  // strictEnvInt for LRU_CACHE_MB / REDIS_POOL_SIZE clamps
#include <openssl/sha.h>  // SHA1 for Lua script cache (M-12)
#include <exception>
#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#include <trantor/utils/Logger.h>
#ifdef HAVE_HIREDIS
#include <sw/redis++/redis++.h>
#include <hiredis/hiredis.h>
#include <hiredis/read.h>
#include <cerrno>
#endif
namespace utils {
namespace {
#ifdef HAVE_HIREDIS
static std::string decodeRedisUrlCredential(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    auto hex = [](char c) -> int {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    };
    for (std::size_t i = 0; i < raw.size(); ++i) {
        if (raw[i] == '%' && i + 2 < raw.size()) {
            const int hi = hex(raw[i + 1]);
            const int lo = hex(raw[i + 2]);
            if (hi >= 0 && lo >= 0) {
                out.push_back(static_cast<char>((hi << 4) | lo));
                i += 2;
                continue;
            }
        }
        out.push_back(raw[i]);
    }
    return out;
}
static bool redisUrlHasCredentials() {
    const char* url = std::getenv("REDIS_URL");
    if (!url) return false;
    const std::string u = url;
    const auto proto = u.find("://");
    if (proto == std::string::npos) return false;
    const auto start = proto + 3;
    const auto at = u.find('@', start);
    const auto slash = u.find('/', start);
    return at != std::string::npos && at > start &&
           (slash == std::string::npos || at < slash);
}
constexpr long kSubscriberIdleTimeoutSec = 60;
static bool subscriberIdleTimeout(redisContext* c){
    if (!c || c->err != REDIS_ERR_IO) return false;
    const int e = errno;
    if (e != EAGAIN && e != EWOULDBLOCK) return false;
    return c->reader && c->reader->pos == c->reader->len;
}
static void subscriberClearIoError(redisContext* c){
    c->err = REDIS_OK;
    c->errstr[0] = '\0';
}
static bool redisAuthIfNeeded(redisContext* c) {
    if (!c || c->err) return false;
    const char* pw = std::getenv("REDIS_PASSWORD");
    std::string password = pw ? pw : "";
    std::string username;
    const char* url = std::getenv("REDIS_URL");
    std::string u = url ? url : "";
    const auto proto = u.find("://");
    const auto at = u.find('@');
    if (proto != std::string::npos && at != std::string::npos && at > proto + 3) {
        const std::string userinfo = u.substr(proto + 3, at - (proto + 3));
        const auto colon = userinfo.find(':');
        if (colon != std::string::npos) {
            username = decodeRedisUrlCredential(userinfo.substr(0, colon));
            if (password.empty() || password == "dev_only_change_me" || (password == "replace_me" && redisUrlHasCredentials()))
                password = decodeRedisUrlCredential(userinfo.substr(colon + 1));
        } else if (!userinfo.empty() && (password.empty() || password == "dev_only_change_me" || (password == "replace_me" && redisUrlHasCredentials()))) {
            // redis-plus-plus also accepts redis://password@host for the
            // default user, even though ACL URLs usually spell default:pass.
            password = decodeRedisUrlCredential(userinfo);
        }
    }
    if (password.empty()) return true;
    void* r = (!username.empty() && username != "default")
        ? redisCommand(c, "AUTH %s %s", username.c_str(), password.c_str())
        : redisCommand(c, "AUTH %s", password.c_str());
    if (!r) return false;
    redisReply* reply = static_cast<redisReply*>(r);
    bool ok = (reply->type != REDIS_REPLY_ERROR);
    if (!ok) {
        std::string errMsg(reply->str ? reply->str : "", reply->len ? reply->len : 0);
        ok = (errMsg.find("no password is set") != std::string::npos);
    }
    freeReplyObject(r);
    return ok;
}
#endif
}
std::atomic<int> LruCache::productVersion_{1};
std::atomic<int> LruCache::reelVersion_{1};
std::atomic<unsigned long long> LruCache::hits_{0};
std::atomic<unsigned long long> LruCache::misses_{0};
std::atomic<unsigned long long> LruCache::oversizedRejects_{0};
std::atomic<unsigned long long> RedisCache::hits_{0};
std::atomic<unsigned long long> RedisCache::misses_{0};
LruCache& LruCache::instance() { static LruCache c; return c; }
LruCache& LruCache::viewInstance() { static LruCache v; return v; }
LruCache::LruCache() : shards_(kShards) {}
int LruCache::getProductVersion() { return productVersion_.load(); }
void LruCache::incrementProductVersion() { productVersion_.fetch_add(1); }
int LruCache::getReelVersion() { return reelVersion_.load(); }
void LruCache::incrementReelVersion() { reelVersion_.fetch_add(1); }
std::string LruCache::versionedKey(const std::string& ns, const std::string& key) {
    int v = 0;
    if (ns=="products") v = getProductVersion();
    else if (ns=="reels") v = getReelVersion();
    return ns + ":v" + std::to_string(v) + ":" + key;
}
bool LruCache::Shard::isExpired(const LruNode& e) const {
    return std::chrono::steady_clock::now() > e.expiry;
}
void LruCache::Shard::evictIfNeeded() {
    const size_t perShardMax = 10000 / kShards + 50;
    static const size_t PER_SHARD_BYTES = []() {
        // 40 MB total was the original budget. A silent drop to 20 MB halved
        // the hot working set (the byte limit binds before the entry-count
        // limit for the ~20-50 KB product-feed JSON entries) and started
        // evicting entries that were still going to be hits.
        // Clamp+log via the strict parser (junk/negative -> 40MB fallback).
        const size_t totalMb = static_cast<size_t>(strictEnvInt("LRU_CACHE_MB", 40, 5, 512));
        return (totalMb * 1024 * 1024) / kShards;
    }();
    while ((map.size() > perShardMax || bytes > PER_SHARD_BYTES) && !lru.empty()) {
        const LruNode& node = lru.back();
        auto it = map.find(node.key);
        if (it != map.end()) { bytes -= it->second.value->size() + node.key.size(); map.erase(it); }
        lru.pop_back();
    }
}
std::shared_ptr<const std::string> LruCache::getShared(const std::string& key) {
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.map.find(key);
    if (it==s.map.end()) { misses_.fetch_add(1, std::memory_order_relaxed); return nullptr; }
    auto lruIt = it->second.lruIt;
    if (s.isExpired(*lruIt)) { s.bytes -= it->second.value->size() + lruIt->key.size(); s.lru.erase(lruIt); s.map.erase(it); misses_.fetch_add(1, std::memory_order_relaxed); return nullptr; }
    s.lru.splice(s.lru.begin(), s.lru, lruIt);
    hits_.fetch_add(1, std::memory_order_relaxed);
    return it->second.value;
}
std::shared_ptr<const std::string> LruCache::getSharedAllowExpired(const std::string& key, int graceSec) {
    if (graceSec <= 0) return getShared(key);
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.map.find(key);
    if (it == s.map.end()) return nullptr;
    auto lruIt = it->second.lruIt;
    if (s.isExpired(*lruIt)) {
        const auto graceEnd = lruIt->expiry + std::chrono::seconds(graceSec);
        if (std::chrono::steady_clock::now() > graceEnd) {
            s.bytes -= it->second.value->size() + lruIt->key.size();
            s.lru.erase(lruIt);
            s.map.erase(it);
            return nullptr;
        }
        // Within grace: serve stale without splicing or extending TTL.
        return it->second.value;
    }
    s.lru.splice(s.lru.begin(), s.lru, lruIt);
    hits_.fetch_add(1, std::memory_order_relaxed);
    return it->second.value;
}
LruCache::Stats LruCache::stats() {
    Stats st;
    st.hits = hits_.load(std::memory_order_relaxed);
    st.misses = misses_.load(std::memory_order_relaxed);
    st.oversizedRejects = oversizedRejects_.load(std::memory_order_relaxed);
    for (auto &s : shards_) {
        std::lock_guard<std::mutex> lk(s.mtx);
        st.bytes += s.bytes;
        st.entries += s.map.size();
    }
    return st;
}
std::optional<std::string> LruCache::get(const std::string& key) {
    auto shared = getShared(key);
    if (!shared) return std::nullopt;
    return std::string(*shared);
}
void LruCache::put(const std::string& key, const std::string& value, int ttlSec) {
    std::string v = value;
    put(key, std::move(v), ttlSec);
}
void LruCache::put(const std::string& key, std::string&& value, int ttlSec) {
    constexpr size_t MAX_ENTRY_BYTES = 256*1024;
    if (value.size() > MAX_ENTRY_BYTES) {
        oversizedRejects_.fetch_add(1, std::memory_order_relaxed);  // M-6 metric
        static std::atomic<long long> lastWarnSec{0};
        const long long now = std::chrono::duration_cast<std::chrono::seconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        if (now - lastWarnSec.load(std::memory_order_acquire) >= 60 &&
            lastWarnSec.exchange(now, std::memory_order_acq_rel) <= now - 60) {
            LOG_WARN << "LruCache oversize reject (" << value.size() << "B > 256KB) key=" << key.substr(0, 64);
        }
        return;
    }
    // Allocate the shared buffer BEFORE taking the shard lock. Feed payloads
    // are tens of kilobytes, and copying them while the shard mutex is held
    // serialised every reader of that shard (including the event-loop fast
    // path) behind the copy.
    const size_t entryBytes = value.size() + key.size();
    auto shared = std::make_shared<const std::string>(std::move(value));
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.map.find(key);
    if (it != s.map.end()) {
        s.bytes -= it->second.value->size();
        it->second.value = std::move(shared);
        it->second.lruIt->value = it->second.value;
        it->second.lruIt->expiry = std::chrono::steady_clock::now() + std::chrono::seconds(ttlSec);
        s.bytes += it->second.value->size();
        s.lru.splice(s.lru.begin(), s.lru, it->second.lruIt);
        s.evictIfNeeded();
        return;
    }
    s.lru.emplace_front(LruNode{key, std::move(shared), std::chrono::steady_clock::now()+std::chrono::seconds(ttlSec)});
    auto lruIt = s.lru.begin();
    s.map.emplace(lruIt->key, Entry{std::move(lruIt->value), lruIt});
    s.bytes += entryBytes;
    s.evictIfNeeded();
}
void LruCache::del(const std::string& key) {
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it=s.map.find(key); if(it!=s.map.end()){ s.bytes -= it->second.value->size() + it->second.lruIt->key.size(); s.lru.erase(it->second.lruIt); s.map.erase(it); }
}
namespace {
#ifdef HAVE_HIREDIS
constexpr size_t kRedisPoolSize = 16;
constexpr long kRedisProbeIntervalSec = 3;  // H-3: was 30s — recovery lag hid Redis return for half a minute
std::string resolveRedisUsername() {
    if (const char* url = std::getenv("REDIS_URL")) {
        const std::string u = url;
        const auto scheme = u.find("://");
        const std::string rest = scheme == std::string::npos ? u : u.substr(scheme + 3);
        const auto at = rest.find('@');
        const auto slash = rest.find('/');
        if (at != std::string::npos && (slash == std::string::npos || at < slash)) {
            const std::string creds = rest.substr(0, at);
            const auto colon = creds.find(':');
            if (colon != std::string::npos && colon > 0)
                return decodeRedisUrlCredential(creds.substr(0, colon));
        }
    }
    return {};
}
std::string resolveRedisPassword() {
    if (const char* p = std::getenv("REDIS_PASSWORD")) {
        std::string v = p;
        if (!v.empty() && v != "dev_only_change_me" && !(v == "replace_me" && redisUrlHasCredentials())) return v;
    }
    if (const char* url = std::getenv("REDIS_URL")) {
        const std::string u = url;
        const auto scheme = u.find("://");
        const std::string rest = scheme == std::string::npos ? u : u.substr(scheme + 3);
        const auto at = rest.find('@');
        const auto slash = rest.find('/');
        if (at != std::string::npos && (slash == std::string::npos || at < slash)) {
            const std::string creds = rest.substr(0, at);
            const auto colon = creds.find(':');  // first colon: password may contain ':'
            const std::string pass = colon == std::string::npos ? creds : creds.substr(colon + 1);
            if (!pass.empty()) return decodeRedisUrlCredential(pass);
        }
    }
    return {};
}
#endif
}
#ifdef HAVE_HIREDIS
struct RedisCache::Pool {
    std::shared_ptr<sw::redis::ConnectionPool> conns;
    std::string host_;
    int port_;
    std::atomic<unsigned long long>* timeoutCtr{nullptr};

    Pool(const std::string& host, int port, const std::string& user,
         const std::string& pass, size_t size,
         std::atomic<unsigned long long>* timeoutCtrIn = nullptr)
        : host_(host), port_(port), timeoutCtr(timeoutCtrIn) {
        sw::redis::ConnectionPoolOptions poolOpts;
        poolOpts.size = size;
        poolOpts.wait_timeout = std::chrono::milliseconds(500);
        sw::redis::ConnectionOptions connOpts;
        connOpts.host = host;
        connOpts.port = port;
        if (!user.empty()) connOpts.user = user;
        connOpts.password = pass;
        connOpts.keep_alive = true;
        connOpts.connect_timeout = std::chrono::milliseconds(600);
        connOpts.socket_timeout = std::chrono::milliseconds(600);
        conns = std::make_shared<sw::redis::ConnectionPool>(poolOpts, connOpts);
    }
    // A borrowed connection that goes back to the pool when it goes out of
    // scope.
    //
    // fetch() takes a connection OUT of the pool. Without a matching
    // returnConnection() every single Redis operation permanently removed
    // one connection: after REDIS_POOL_SIZE operations the pool was
    // empty, every later call waited for the 500 ms wait_timeout and then
    // threw, and the Redis L2 tier stayed dead for the rest of the
    // process lifetime. The health probe then reported "degraded" while
    // Redis was perfectly fine, and every request that touched the cache
    // paid the timeout.
    class Lease {
    public:
        explicit Lease(std::shared_ptr<sw::redis::ConnectionPool> pool,
                       std::atomic<unsigned long long>* timeoutCtr = nullptr)
            : pool_(std::move(pool)), conn_(fetchCounted(pool_, timeoutCtr)) {}
        ~Lease() {
            // M-5: no redis++ discard API is evidenced anywhere in this
            // codebase (grep: zero discard hits), so on exception the
            // connection is destroyed (socket close) instead of released —
            // a desynchronized connection must never re-enter the pool.
            if (std::uncaught_exceptions() > 0) return;
            try { pool_->release(std::move(conn_)); } catch (...) {}
        }
        static sw::redis::Connection fetchCounted(const std::shared_ptr<sw::redis::ConnectionPool>& pool,
                                                  std::atomic<unsigned long long>* ctr) {
            try {
                return pool->fetch();
            } catch (...) {
                // H-3: pool-wait timeouts are contention, not Redis failure.
                // Count separately; callers must not recordFailure() for a
                // borrow that never happened (borrowed stays false there).
                if (ctr) ctr->fetch_add(1, std::memory_order_relaxed);
                throw;
            }
        }
        Lease(const Lease&) = delete;
        Lease& operator=(const Lease&) = delete;
        sw::redis::Connection& conn() { return conn_; }
    private:
        std::shared_ptr<sw::redis::ConnectionPool> pool_;
        sw::redis::Connection conn_;
    };
    bool alive() {
        if (!conns) return false;
        // Per-thread health connection. The old shared context did the PING
        // while holding a mutex, so one stalled Redis serialized every worker
        // behind a network read. No lock is held across I/O now.
        struct HealthCtx {
            redisContext* ctx{nullptr};
            ~HealthCtx() { if (ctx) redisFree(ctx); }
        };
        static thread_local HealthCtx tls;
        if (!tls.ctx || tls.ctx->err) {
            if (tls.ctx) { redisFree(tls.ctx); tls.ctx = nullptr; }
            struct timeval ctv{2, 0};
            redisContext* ctx = redisConnectWithTimeout(host_.c_str(), port_, ctv);
            if (!ctx || ctx->err) {
                if (ctx) redisFree(ctx);
            } else {
                struct timeval rtv{1, 0};
                redisSetTimeout(ctx, rtv);
                if (!redisAuthIfNeeded(ctx)) {
                    redisFree(ctx);
                } else {
                    tls.ctx = ctx;
                }
            }
        }
        if (tls.ctx) {
            redisReply* reply = static_cast<redisReply*>(redisCommand(tls.ctx, "PING"));
            if (reply) {
                const bool ok = reply->type == REDIS_REPLY_STATUS;
                freeReplyObject(reply);
                return ok;
            }
            if (tls.ctx->err) { redisFree(tls.ctx); tls.ctx = nullptr; }
        }
        // Fallback to pool-based check. A borrow timeout here means the pool
        // is busy, not that Redis is dead: report alive so probe() does not
        // reset a healthy pool under load (H-3).
        const unsigned long long before = timeoutCtr ? timeoutCtr->load(std::memory_order_relaxed) : 0;
        try {
            Lease lease(conns, timeoutCtr);
            sw::redis::cmd::ping(lease.conn());
            auto reply = lease.conn().recv();
            return reply && reply->type == REDIS_REPLY_STATUS;
        } catch (...) {
            if (timeoutCtr && timeoutCtr->load(std::memory_order_relaxed) != before) return true;
            return false;
        }
    }
};

// M-12: EVALSHA with NOSCRIPT reload. Script SHA-1s are cached by body text;
// on NOSCRIPT (cold server / SCRIPT FLUSH) the script is SCRIPT LOADed once
// and the EVALSHA retried. Falls back to the caller's EVAL path on any other
// error reply (reply is returned to the caller untouched in that case).
static auto evalScript(sw::redis::Connection& conn, const std::string& script,
                       const std::vector<std::string>& keys, const std::vector<std::string>& args) {
    static std::mutex shaMtx;
    static std::unordered_map<std::string, std::string> shaCache;
    std::string sha;
    {
        std::lock_guard<std::mutex> lk(shaMtx);
        auto it = shaCache.find(script);
        if (it != shaCache.end()) {
            sha = it->second;
        } else {
            unsigned char md[SHA_DIGEST_LENGTH];
            SHA1(reinterpret_cast<const unsigned char*>(script.data()), script.size(), md);
            static const char* hexd = "0123456789abcdef";
            sha.reserve(SHA_DIGEST_LENGTH * 2);
            for (unsigned char b : md) { sha.push_back(hexd[b >> 4]); sha.push_back(hexd[b & 0xF]); }
            shaCache.emplace(script, sha);
        }
    }
    sw::redis::cmd::evalsha(conn, sha, keys.begin(), keys.end(), args.begin(), args.end());
    auto reply = conn.recv();
    const bool noScript = reply && reply->type == REDIS_REPLY_ERROR && reply->str &&
        std::string(reply->str, reply->len).find("NOSCRIPT") != std::string::npos;
    if (noScript) {
        conn.send("SCRIPT LOAD %b", script.data(), script.size());
        auto loadReply = conn.recv();
        (void)loadReply;
        sw::redis::cmd::evalsha(conn, sha, keys.begin(), keys.end(), args.begin(), args.end());
        reply = conn.recv();
    }
    return reply;
}
#endif
RedisCache& RedisCache::instance(){ static RedisCache c; return c; }
#ifdef HAVE_HIREDIS
std::shared_ptr<RedisCache::Pool> RedisCache::snapshotPool(){
    return pool_.load(std::memory_order_acquire);
}
#endif
RedisCache::RedisCache(){
    const char* url = std::getenv("REDIS_URL");
    std::string u = url?url:"redis://redis:6379";
    auto p = u.find("://");
    std::string hp = (p==std::string::npos)?u:u.substr(p+3);
    // Strip optional URI credentials before parsing host:port. Without this,
    // redis://user:password@host:6379 was incorrectly parsed with host="user".
    const auto at = hp.rfind('@');
    if (at != std::string::npos) hp = hp.substr(at + 1);
    const auto slash = hp.find('/');
    std::string h;
    if (!hp.empty() && hp[0] == '[') {
        // IPv6 literal authority: [addr]:port
        const auto rb = hp.find(']');
        if (rb != std::string::npos) {
            h = hp.substr(1, rb - 1);
            if (rb + 1 < hp.size() && hp[rb + 1] == ':') {
                std::string ps = hp.substr(rb + 2, (slash == std::string::npos ? std::string::npos : slash - rb - 2));
                try { port_ = std::stoi(ps); } catch (...) {}
            }
        }
    } else {
        const auto colon = hp.find(':');
        const auto hostEnd = colon == std::string::npos ? slash : (slash == std::string::npos ? colon : std::min(colon, slash));
        h = hp.substr(0, hostEnd);
        if (colon != std::string::npos) {
            std::string ps = hp.substr(colon + 1, (slash == std::string::npos ? std::string::npos : slash - colon - 1));
            try { port_ = std::stoi(ps); } catch (...) {}
        }
    }
    if (!h.empty()) host_ = h;
#ifdef HAVE_HIREDIS
    username_ = resolveRedisUsername();
    password_ = resolveRedisPassword();
    // Clamp+log via strict parser (junk/negative -> default 16).
    poolSize_ = static_cast<size_t>(strictEnvInt("REDIS_POOL_SIZE", kRedisPoolSize, 4, 32));
    LOG_INFO << "[RedisCache] effective pool size=" << poolSize_.load();
#endif
    initPool();
}
RedisCache::~RedisCache(){
#ifdef HAVE_HIREDIS
    pool_.store(nullptr, std::memory_order_release);
#endif
    available_.store(false);
}
bool RedisCache::initPool(){
#ifdef HAVE_HIREDIS
    if (pool_.load(std::memory_order_acquire)) return true;
    auto candidate = std::shared_ptr<Pool>();
    try {
        candidate = std::make_shared<Pool>(host_, port_, username_, password_, poolSize_.load(), &poolTimeouts_);
    } catch (...) {
        available_.store(false);
        return false;
    }
    if (!candidate->alive()) {
        available_.store(false, std::memory_order_release);
        return false;
    }
    // CAS-install: first healthy candidate wins; losers discard theirs.
    std::shared_ptr<Pool> expected = nullptr;
    if (!pool_.compare_exchange_strong(expected, candidate, std::memory_order_acq_rel)) {
        // Another thread installed a pool meanwhile; healthy either way.
        if (!expected) return false;
    }
    consecFails_.store(0);
    if (!available_.exchange(true, std::memory_order_acq_rel))
        healthEpoch_.fetch_add(1, std::memory_order_acq_rel);
    return true;
#else
    available_.store(false);
    return false;
#endif
}
void RedisCache::recordSuccess(){
    consecFails_.store(0, std::memory_order_relaxed);
    if (!available_.exchange(true, std::memory_order_acq_rel))
        healthEpoch_.fetch_add(1, std::memory_order_acq_rel);
}
void RedisCache::recordFailure(){
    // Durable sequence repair must observe every Redis command failure: even
    // one lost reply can coincide with a Redis restart/AOF rollback. The
    // reconciler tolerates concurrent epoch changes by scheduling another pass
    // instead of rejecting a successful compare-and-raise operation.
    healthEpoch_.fetch_add(1, std::memory_order_acq_rel);
    const int failures = consecFails_.fetch_add(1, std::memory_order_relaxed) + 1;
    if (failures >= 2) available_.store(false, std::memory_order_release);
}
bool RedisCache::probe(){
#ifdef HAVE_HIREDIS
    const long long now = static_cast<long long>(std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count());
    long long last = lastProbeSec_.load();
    if (now - last < kRedisProbeIntervalSec) return available_.load();
    if (!lastProbeSec_.compare_exchange_strong(last, now)) return available_.load();

    const auto livePool = snapshotPool();
    if (!livePool) return initPool();
    if (livePool->alive()) {
        recordSuccess();
        return true;
    }

    if (available_.exchange(false, std::memory_order_acq_rel))
        healthEpoch_.fetch_add(1, std::memory_order_acq_rel);
    {
        // Clear only if still the same (now-dead) pool we probed.
        std::shared_ptr<Pool> expected = livePool;
        pool_.compare_exchange_strong(expected, nullptr, std::memory_order_acq_rel);
    }
    return false;
#else
    available_.store(false);
    return false;
#endif
}
bool RedisCache::get(const std::string& key, std::string& out){
    if (key.empty() || key.size() > 512) return false;
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        sw::redis::cmd::get(conn, key);
        auto reply = conn.recv();
        if (reply && reply->type == REDIS_REPLY_STRING) {
            out.assign(reply->str, reply->len);
            recordSuccess();
            hits_.fetch_add(1, std::memory_order_relaxed);
            return true;
        }
        if (reply && reply->type == REDIS_REPLY_NIL) {
            recordSuccess();
            misses_.fetch_add(1, std::memory_order_relaxed);
            return false;
        }
        // ERROR (LOADING/OOM/...) or unexpected reply is not a cache miss:
        // counting it as success hid Redis outages from health/probe logic.
        if (borrowed) recordFailure();
        misses_.fetch_add(1, std::memory_order_relaxed);
        return false;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    return false;
#endif
}
void RedisCache::stats(unsigned long long& hits, unsigned long long& misses) {
    hits = hits_.load(std::memory_order_relaxed);
    misses = misses_.load(std::memory_order_relaxed);
}
bool RedisCache::set(const std::string& key, const std::string& val, int ttlSec){
    if (key.empty() || key.size() > 512 || val.size() > (1u << 20)) return false;
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        if (ttlSec > 0) {
            sw::redis::cmd::setex(conn, key, ttlSec, val);
        } else {
            conn.send("SET %b %b", key.data(), key.size(), val.data(), val.size());
        }
        auto reply = conn.recv();
        const bool ok = reply && reply->type == REDIS_REPLY_STATUS;
        if (ok) recordSuccess(); else recordFailure();
        return ok;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    return false;
#endif
}
bool RedisCache::del(const std::string& key){
    if (key.empty() || key.size() > 512) return false;
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        sw::redis::cmd::del(conn, key);
        auto reply = conn.recv();
        const bool ok = reply && reply->type == REDIS_REPLY_INTEGER;
        if (ok) recordSuccess(); else recordFailure();
        return ok;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    return false;
#endif
}
bool RedisCache::incrWithTtl(const std::string& key, int ttlSec, long long& out){
#ifdef HAVE_HIREDIS
    if (key.empty() || key.size() > 512 || ttlSec <= 0) return false;
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        static const std::string kIncrExpireLua =
            "local n = redis.call('INCR', KEYS[1]) "
            "if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end "
            "return n";
        std::vector<std::string> keys;
        keys.push_back(key);
        std::vector<std::string> args;
        args.push_back(std::to_string(ttlSec));
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        auto reply = evalScript(conn, kIncrExpireLua, keys, args);
        if (!reply || reply->type != REDIS_REPLY_INTEGER) {
            recordFailure();
            return false;
        }
        out = reply->integer;
        recordSuccess();
        return true;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    return false;
#endif
}

bool RedisCache::incrByCapped(const std::string& key, long long delta, long long cap, int ttlSec, long long& out) {
#ifdef HAVE_HIREDIS
    if (key.empty() || key.size() > 512 || ttlSec <= 0 || delta < 1 || cap < 0) return false;
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        // M-13: one atomic check-and-charge. Over-cap charges roll back
        // inside the same script, so no partial/double charge is possible
        // and a lost reply never falls through to a local counter.
        static const std::string kChargeLua =
            "local n = redis.call('INCRBY', KEYS[1], ARGV[1]) "
            "if n > tonumber(ARGV[2]) then redis.call('DECRBY', KEYS[1], ARGV[1]); return -1 end "
            "if n == tonumber(ARGV[1]) then redis.call('EXPIRE', KEYS[1], ARGV[3]) end "
            "return n";
        std::vector<std::string> keys{key};
        std::vector<std::string> args{std::to_string(delta), std::to_string(cap), std::to_string(ttlSec)};
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        auto reply = evalScript(conn, kChargeLua, keys, args);
        if (!reply || reply->type != REDIS_REPLY_INTEGER) {
            recordFailure();
            return false;
        }
        out = reply->integer;  // -1 = would exceed cap (not charged)
        recordSuccess();
        return true;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    (void)key; (void)delta; (void)cap; (void)ttlSec; (void)out;
    return false;
#endif
}

bool RedisCache::incrLocalWithTtl(const std::string& key, int ttlSec, long long& out) {
    if (key.empty() || key.size() > 512 || ttlSec <= 0) return false;
    // H-4: 16 shards (one mutex+map each) instead of a single global lock;
    // sweeps are time/entry budgeted and expire entries at their OWN ttl
    // (previously ttl*3 kept dead windows resident 3x too long).
    struct LocalWindow {
        std::chrono::steady_clock::time_point start;
        long long count = 0;
        int ttlSec = 0;
    };
    struct LocalShard {
        std::mutex mtx;
        std::unordered_map<std::string, LocalWindow> buckets;
        unsigned long long sweepTicks{0};
    };
    static LocalShard shards[16];
    constexpr std::size_t kPerShardCap = 20000 / 16;
    LocalShard& sh = shards[std::hash<std::string>{}(key) % 16];
    const auto now = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lk(sh.mtx);
    const auto sweepExpired = [&]() {
        // Budgeted sweep: at most ~512 entries per call so a huge stale
        // shard cannot stall a request holding the shard lock.
        std::size_t budget = 512;
        for (auto it = sh.buckets.begin(); it != sh.buckets.end() && budget-- > 0;) {
            if (now - it->second.start > std::chrono::seconds(it->second.ttlSec)) it = sh.buckets.erase(it);
            else ++it;
        }
    };
    if (sh.buckets.size() >= kPerShardCap && (++sh.sweepTicks % 16U == 0U)) sweepExpired();
    auto it = sh.buckets.find(key);
    if (it == sh.buckets.end()) {
        if (sh.buckets.size() >= kPerShardCap) {
            // Refusal is the moment a sweep matters most: reclaim expired
            // windows before failing closed on this new key.
            sweepExpired();
            if (sh.buckets.size() >= kPerShardCap) return false;
        }
        sh.buckets.emplace(key, LocalWindow{now, 1LL, ttlSec});
        out = 1;
        return true;
    }
    if (now - it->second.start > std::chrono::seconds(it->second.ttlSec)) {
        it->second = LocalWindow{now, 1LL, ttlSec};
        out = 1;
        return true;
    }
    out = ++it->second.count;
    return true;
}

ReelViewRecordResult RedisCache::recordReelViewIfNew(
    const std::string& debounceKey, const std::string& reelId, int ttlSec) {
    if (debounceKey.empty() || debounceKey.size() > 512 ||
        reelId.empty() || reelId.size() > 128 || ttlSec <= 0) {
        return ReelViewRecordResult::Unavailable;
    }
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return ReelViewRecordResult::Unavailable;
    auto livePool = snapshotPool();
    if (!livePool) return ReelViewRecordResult::Unavailable;
    bool commandAttempted = false;
    try {
        static const std::string script =
            "if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end; "
            "local queued = redis.call('SISMEMBER', KEYS[3], ARGV[2]) == 1 "
            "or redis.call('SISMEMBER', KEYS[4], ARGV[2]) == 1; "
            "if not queued then "
            "  local total = redis.call('SCARD', KEYS[3]) + redis.call('SCARD', KEYS[4]); "
            "  if total >= tonumber(ARGV[3]) then "
            "    local held = redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1]); "
            "    if not held then return 0 end; "
            "    return -1; "
            "  end; "
            "end; "
            "local claimed = redis.call('SET', KEYS[1], '1', 'NX', 'EX', ARGV[1]); "
            "if not claimed then return 0 end; "
            "redis.call('INCR', KEYS[2]); "
            "redis.call('SADD', KEYS[3], ARGV[2]); "
            "return 1";
        const std::string pendingKey = "reel:views:pending:" + reelId;
        const std::string pendingIndex = "reel:views:pending:index";
        const std::string inflightIndex = "reel:views:inflight:index";
        std::vector<std::string> keys{debounceKey, pendingKey, pendingIndex, inflightIndex};
        constexpr long long kMaxQueuedReelIds = 20000;
        std::vector<std::string> args{
            std::to_string(ttlSec), reelId, std::to_string(kMaxQueuedReelIds)
        };
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        commandAttempted = true;
        auto reply = evalScript(conn, script, keys, args);
        if (reply && reply->type == REDIS_REPLY_INTEGER) {
            recordSuccess();
            if (reply->integer == 1) return ReelViewRecordResult::Recorded;
            if (reply->integer == 0) return ReelViewRecordResult::Duplicate;
            if (reply->integer == -1) return ReelViewRecordResult::CapacityReached;
        }
        recordFailure();
        return ReelViewRecordResult::Indeterminate;
    } catch (...) {
        if (commandAttempted) {
            // The server may have committed the script before the reply was lost.
            // Never apply a second SQL increment when that outcome is uncertain.
            recordFailure();
            return ReelViewRecordResult::Indeterminate;
        }
        return ReelViewRecordResult::Unavailable;
    }
#else
    return ReelViewRecordResult::Unavailable;
#endif
}

bool RedisCache::claimPendingReelViews(
    std::size_t maxItems, std::vector<DurablePendingReelView>& out,
    bool& sequenceNeedsInitialization) {
    out.clear();
    sequenceNeedsInitialization = false;
    if (maxItems == 0) return true;
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    try {
        static const std::string script =
            "if redis.call('EXISTS', KEYS[3]) == 0 then "
            "return {'__REEL_SEQUENCE_INIT_REQUIRED__'} end; "
            "local limit = tonumber(ARGV[1]); local out = {}; "
            "local existing = redis.call('SRANDMEMBER', KEYS[2], limit); "
            "for _, id in ipairs(existing) do "
            "  local raw = redis.call('GET', ARGV[3] .. id); "
            "  if raw then "
            "    local sep = string.find(raw, '|', 1, true); "
            "    if sep then "
            "      local seq = string.sub(raw, 1, sep - 1); "
            "      local delta = string.sub(raw, sep + 1); "
            "      if tonumber(seq) and tonumber(delta) and tonumber(seq) > 0 and tonumber(delta) > 0 then "
            "        table.insert(out, {id, seq, delta}); "
            "      end; "
            "    end; "
            "  else redis.call('SREM', KEYS[2], id); end; "
            "end; "
            "local remaining = limit - #out; "
            "if remaining > 0 then "
            "  local candidates = redis.call('SRANDMEMBER', KEYS[1], remaining); "
            "  for _, id in ipairs(candidates) do "
            "    if #out >= limit then break end; "
            "    local pendingKey = ARGV[2] .. id; "
            "    local inflightKey = ARGV[3] .. id; "
            "    if redis.call('EXISTS', inflightKey) == 0 then "
            "      local delta = redis.call('GET', pendingKey); "
            "      if delta and tonumber(delta) and tonumber(delta) > 0 then "
            "        local seq = redis.call('INCR', KEYS[3]); "
            "        redis.call('SET', inflightKey, tostring(seq) .. '|' .. delta); "
            "        redis.call('SADD', KEYS[2], id); "
            "        redis.call('DEL', pendingKey); "
            "        redis.call('SREM', KEYS[1], id); "
            "        table.insert(out, {id, tostring(seq), delta}); "
            "      elseif not delta then redis.call('SREM', KEYS[1], id); end; "
            "    end; "
            "  end; "
            "end; return out";
        const std::string pendingIndex = "reel:views:pending:index";
        const std::string inflightIndex = "reel:views:inflight:index";
        const std::string pendingPrefix = "reel:views:pending:";
        const std::string inflightPrefix = "reel:views:inflight:";
        const std::string sequenceKey = "reel:views:batch:sequence";
        std::vector<std::string> keys{pendingIndex, inflightIndex, sequenceKey};
        std::vector<std::string> args{
            std::to_string(maxItems), pendingPrefix, inflightPrefix
        };
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        auto reply = evalScript(conn, script, keys, args);
        if (!reply || reply->type != REDIS_REPLY_ARRAY) {
            recordFailure();
            return false;
        }
        if (reply->elements == 1 && reply->element[0] &&
            reply->element[0]->type == REDIS_REPLY_STRING &&
            std::string(reply->element[0]->str, reply->element[0]->len) ==
                "__REEL_SEQUENCE_INIT_REQUIRED__") {
            sequenceNeedsInitialization = true;
            recordSuccess();
            return false;
        }
        out.reserve(std::min(maxItems, static_cast<std::size_t>(reply->elements)));
        for (std::size_t i = 0; i < reply->elements; ++i) {
            const redisReply* row = reply->element[i];
            if (!row || row->type != REDIS_REPLY_ARRAY || row->elements != 3) continue;
            const redisReply* id = row->element[0];
            const redisReply* seq = row->element[1];
            const redisReply* delta = row->element[2];
            if (!id || !seq || !delta || id->type != REDIS_REPLY_STRING) continue;
            if ((seq->type != REDIS_REPLY_STRING && seq->type != REDIS_REPLY_INTEGER) ||
                (delta->type != REDIS_REPLY_STRING && delta->type != REDIS_REPLY_INTEGER)) continue;
            const std::string idValue(id->str, id->len);
            const std::string seqValue = seq->type == REDIS_REPLY_STRING
                ? std::string(seq->str, seq->len) : std::to_string(seq->integer);
            const std::string deltaValue = delta->type == REDIS_REPLY_STRING
                ? std::string(delta->str, delta->len) : std::to_string(delta->integer);
            char* seqEnd = nullptr;
            char* deltaEnd = nullptr;
            const long long batchSequence = std::strtoll(seqValue.c_str(), &seqEnd, 10);
            const long long batchDelta = std::strtoll(deltaValue.c_str(), &deltaEnd, 10);
            if (idValue.empty() || idValue.size() > 128 ||
                seqEnd == seqValue.c_str() || *seqEnd != '\0' || batchSequence <= 0 ||
                deltaEnd == deltaValue.c_str() || *deltaEnd != '\0' || batchDelta <= 0) continue;
            out.push_back(DurablePendingReelView{idValue, batchDelta, batchSequence});
        }
        recordSuccess();
        return true;
    } catch (...) {
        recordFailure();
        return false;
    }
#else
    return false;
#endif
}

bool RedisCache::ensureReelViewSequenceAtLeast(long long minimumSequence) {
    if (minimumSequence < 0) minimumSequence = 0;
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    try {
        static const std::string script =
            "local raw = redis.call('GET', KEYS[1]); "
            "local current = tonumber(raw or '0'); "
            "local minimum = tonumber(ARGV[1]); "
            "if (not raw) or current < minimum then "
            "  redis.call('SET', KEYS[1], tostring(minimum)); return minimum; "
            "end; return current";
        std::vector<std::string> keys{"reel:views:batch:sequence"};
        std::vector<std::string> args{std::to_string(minimumSequence)};
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        auto reply = evalScript(conn, script, keys, args);
        const bool ok = reply && reply->type == REDIS_REPLY_INTEGER &&
                        reply->integer >= minimumSequence;
        if (ok) recordSuccess(); else recordFailure();
        return ok;
    } catch (...) {
        recordFailure();
        return false;
    }
#else
    (void)minimumSequence;
    return false;
#endif
}

bool RedisCache::acknowledgePendingReelViews(
    const std::vector<DurablePendingReelView>& batch) {
    if (batch.empty()) return true;
    if (batch.size() > 200) return false;
    for (const auto& item : batch) {
        if (item.reelId.empty() || item.reelId.size() > 128 ||
            item.batchSequence <= 0 || item.delta <= 0) return false;
    }
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    try {
        static const std::string script =
            "local count = tonumber(ARGV[1]); local settled = 0; "
            "for i = 1, count do "
            "  local base = 2 + (i - 1) * 3; "
            "  local id = ARGV[base]; local seq = ARGV[base + 1]; local delta = ARGV[base + 2]; "
            "  local raw = redis.call('GET', KEYS[i + 1]); "
            "  if not raw then "
            "    redis.call('SREM', KEYS[1], id); settled = settled + 1; "
            "  elseif raw == seq .. '|' .. delta then "
            "    redis.call('DEL', KEYS[i + 1]); redis.call('SREM', KEYS[1], id); "
            "    settled = settled + 1; "
            "  else "
            "    local sep = string.find(raw, '|', 1, true); "
            "    local currentSeq = sep and tonumber(string.sub(raw, 1, sep - 1)) or nil; "
            "    if currentSeq and currentSeq > tonumber(seq) then settled = settled + 1 end; "
            "  end; "
            "end; return settled";
        std::vector<std::string> keys;
        std::vector<std::string> args;
        keys.reserve(batch.size() + 1);
        args.reserve(1 + batch.size() * 3);
        keys.emplace_back("reel:views:inflight:index");
        args.push_back(std::to_string(batch.size()));
        for (const auto& item : batch) {
            keys.push_back("reel:views:inflight:" + item.reelId);
            args.push_back(item.reelId);
            args.push_back(std::to_string(item.batchSequence));
            args.push_back(std::to_string(item.delta));
        }
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        auto reply = evalScript(conn, script, keys, args);
        const bool ok = reply && reply->type == REDIS_REPLY_INTEGER &&
                        reply->integer == static_cast<long long>(batch.size());
        if (ok) recordSuccess(); else recordFailure();
        return ok;
    } catch (...) {
        recordFailure();
        return false;
    }
#else
    return false;
#endif
}

long long RedisCache::pendingReelViewCount() {
#ifdef HAVE_HIREDIS
    // Keep metrics scrape latency bounded; don't trigger reconnect backoff here.
    if (!available_.load()) return -1;
    auto livePool = snapshotPool();
    if (!livePool) return -1;
    try {
        static const std::string script =
            "return redis.call('SCARD', KEYS[1]) + redis.call('SCARD', KEYS[2])";
        std::vector<std::string> keys{
            "reel:views:pending:index", "reel:views:inflight:index"
        };
        std::vector<std::string> args;
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        auto reply = evalScript(conn, script, keys, args);
        const bool ok = reply && reply->type == REDIS_REPLY_INTEGER && reply->integer >= 0;
        if (ok) {
            recordSuccess();
            return reply->integer;
        }
        recordFailure();
        return -1;
    } catch (...) {
        recordFailure();
        return -1;
    }
#else
    return -1;
#endif
}

bool RedisCache::publish(const std::string& channel, const std::string& msg){
#ifdef HAVE_HIREDIS
    if (channel.empty() || channel.size() > 256 || msg.size() > 131072) return false;
    if (!available_.load() && !probe()) return false;
    auto livePool = snapshotPool();
    if (!livePool) return false;
    bool borrowed = false;
    try {
        Pool::Lease lease(livePool->conns, &poolTimeouts_);
        auto& conn = lease.conn();
        borrowed = true;
        sw::redis::cmd::publish(conn, channel, msg);
        auto reply = conn.recv();
        const bool ok = reply && reply->type == REDIS_REPLY_INTEGER;
        if (ok) recordSuccess(); else recordFailure();
        return ok;
    } catch (...) {
        if (borrowed) recordFailure();
        return false;
    }
#else
    return false;
#endif
}
void RedisCache::subscribeLoop(const std::string& channel, SubCallback cb){
#ifdef HAVE_HIREDIS
    if (channel.empty() || channel.size() > 256 || !cb) return;
    int backoffSec = 1;
    for(;;){
        redisContext* c = nullptr;
        try {
            struct timeval ctv{2,0};
            c = redisConnectWithTimeout(host_.c_str(), port_, ctv);
            if (!c || c->err) { if (c) redisFree(c); c = nullptr; throw std::runtime_error("connect"); }
            struct timeval tv{kSubscriberIdleTimeoutSec,0};
            redisSetTimeout(c, tv);
            if (!redisAuthIfNeeded(c)) { redisFree(c); c = nullptr; throw std::runtime_error("auth"); }
            redisReply* sr = (redisReply*)redisCommand(c, "SUBSCRIBE %b", channel.data(), channel.size());
            if (sr) freeReplyObject(sr);
            long keepalivePings = 0;
            int awaitingPong = 0;
            for(;;){
                void* raw = nullptr;
                if (redisGetReply(c, &raw) != REDIS_OK){
                    if (subscriberIdleTimeout(c)){
                        if (++awaitingPong > 1) throw std::runtime_error("keepalive stalled");
                        subscriberClearIoError(c);
                        if (redisAppendCommand(c, "PING") != REDIS_OK) throw std::runtime_error("keepalive ping");
                        if (++keepalivePings % 60 == 0)
                            LOG_INFO << "redis subscriber keepalive pings: " << keepalivePings;
                        continue;
                    }
                    throw std::runtime_error("getreply");
                }
                if (!raw) continue;
                std::unique_ptr<redisReply, decltype(&freeReplyObject)> rep((redisReply*)raw, &freeReplyObject);
                if (rep->type != REDIS_REPLY_ARRAY || rep->elements != 3){ awaitingPong = 0; continue; }
                redisReply* kind = rep->element[0];
                if (!kind || kind->type != REDIS_REPLY_STRING) continue;
                // Any well-formed pub/sub reply (pong/subscribe/message)
                // proves liveness: reset the keepalive-stall counter here,
                // not only on message delivery, or an idle-but-healthy
                // subscriber "stalls" and reconnects every ~2 cycles.
                awaitingPong = 0;
                if (std::string((const char*)kind->str, kind->len) != "message") continue;
                redisReply* ch = rep->element[1];
                redisReply* pl = rep->element[2];
                if (!ch || !pl || ch->type != REDIS_REPLY_STRING || pl->type != REDIS_REPLY_STRING) continue;
                awaitingPong = 0;
                try { cb(std::string((const char*)ch->str, ch->len), std::string((const char*)pl->str, pl->len)); }
                catch (...) {}
            }
            backoffSec = 1;
        } catch (const std::exception& ex) {
            if (c) redisFree(c);
            LOG_WARN << "redis subscriber reconnecting in " << backoffSec
                     << "s: " << ex.what();
            std::this_thread::sleep_for(std::chrono::seconds(backoffSec));
            if (backoffSec < 60) backoffSec *= 2;
        } catch (...) {
            if (c) redisFree(c);
            LOG_WARN << "redis subscriber reconnecting in " << backoffSec
                     << "s: unknown exception";
            std::this_thread::sleep_for(std::chrono::seconds(backoffSec));
            if (backoffSec < 60) backoffSec *= 2;
        }
    }
#else
    (void)channel; (void)cb;
#endif
}
}
