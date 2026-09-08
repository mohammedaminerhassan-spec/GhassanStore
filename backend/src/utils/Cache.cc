#include "Cache.h"
#include <chrono>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <unordered_set>
#include <trantor/utils/Logger.h>
#ifdef HAVE_HIREDIS
#include <hiredis/hiredis.h>
#endif

namespace utils {

namespace {
// Tracks ephemeral (non-pooled) Redis connections so the live counter is
// always decremented when they are freed — previously fetch_add() had no
// matching fetch_sub(), permanently disabling Redis after 4 transient failures.
std::mutex g_ephemeralMtx;
std::unordered_set<void*> g_ephemeralSet;
std::atomic<int> g_ephemeralLive{0};
void markEphemeral(void* c) {
    std::lock_guard<std::mutex> lk(g_ephemeralMtx);
    g_ephemeralSet.insert(c);
    g_ephemeralLive.fetch_add(1);
}
void unmarkEphemeral(void* c) {
    std::lock_guard<std::mutex> lk(g_ephemeralMtx);
    if (g_ephemeralSet.erase(c) > 0) g_ephemeralLive.fetch_sub(1);
}
void freeRedisContext(void* ctx) {
#ifdef HAVE_HIREDIS
    if (!ctx) return;
    unmarkEphemeral(ctx);
    redisFree((redisContext*)ctx);
#endif
}

// P0 FIX: AUTH helper — runs immediately after redisConnect, before pooling.
// Reads REDIS_PASSWORD (or password embedded in REDIS_URL userinfo). Empty =
// no AUTH (backward compat with passwordless dev Redis). Returns true if the
// connection is usable (connected + authed).
#ifdef HAVE_HIREDIS
static bool redisAuthIfNeeded(redisContext* c) {
    if (!c || c->err) return false;
    const char* pw = std::getenv("REDIS_PASSWORD");
    std::string password = pw ? pw : "";
    if (password.empty() || password == "dev_only_change_me") {
        // Also accept redis://:pass@host form in REDIS_URL.
        const char* url = std::getenv("REDIS_URL");
        std::string u = url ? url : "";
        auto at = u.find('@');
        auto proto = u.find("://");
        if (at != std::string::npos && proto != std::string::npos && at > proto + 3) {
            std::string userinfo = u.substr(proto + 3, at - (proto + 3));
            auto colon = userinfo.find(':');
            if (colon != std::string::npos) password = userinfo.substr(colon + 1);
            else if (!userinfo.empty() && userinfo.find('/') == std::string::npos) password = userinfo;
        }
    }
    // Dev default password is accepted WITHOUT sending AUTH when server has none
    // (fresh local redis without requirepass) — probe-friendly. If server DOES
    // require auth, the first command will return NOAUTH and callers fall back to L1.
    if (password.empty()) return true;
    void* r = redisCommand(c, "AUTH %s", password.c_str());
    if (!r) return false;
    redisReply* reply = static_cast<redisReply*>(r);
    bool ok = (reply->type != REDIS_REPLY_ERROR);
    if (!ok) {
        // "ERR Client sent AUTH, but no password is set" = passwordless dev server, still usable
        std::string errMsg(reply->str ? reply->str : "", reply->len ? reply->len : 0);
        ok = (errMsg.find("no password is set") != std::string::npos);
    }
    freeReplyObject(r);
    return ok;
}
#endif
} // namespace

// LruCache sharded
std::atomic<int> LruCache::productVersion_{1};
std::atomic<int> LruCache::reelVersion_{1};

LruCache& LruCache::instance() { static LruCache c; return c; }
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

bool LruCache::Shard::isExpired(const Entry& e) const {
    return std::chrono::steady_clock::now() > e.expiry;
}
void LruCache::Shard::evictIfNeeded() {
    const size_t perShardMax = 1000 / kShards + 10;
    // P1-9 FIX: حد بايتات دقيق لكل shard (20MB / 16 ≈ 1.25MB) + حد عدد
    constexpr size_t PER_SHARD_BYTES = (20*1024*1024) / 16;
    while ((map.size() > perShardMax || bytes > PER_SHARD_BYTES) && !lru.empty()) {
        const std::string& key = lru.back();
        auto it = map.find(key);
        if (it != map.end()) { bytes -= it->second.value->size() + key.size(); map.erase(it); }
        lru.pop_back();
    }
}

std::shared_ptr<const std::string> LruCache::getShared(const std::string& key) {
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it = s.map.find(key);
    if (it==s.map.end()) return nullptr;
    if (s.isExpired(it->second)) { s.bytes -= it->second.value->size() + it->first.size(); s.lru.erase(it->second.lruIt); s.map.erase(it); return nullptr; }
    s.lru.erase(it->second.lruIt);
    s.lru.push_front(key);
    it->second.lruIt = s.lru.begin();
    return it->second.value;
}

std::optional<std::string> LruCache::get(const std::string& key) {
    auto shared = getShared(key);
    if (!shared) return std::nullopt;
    return std::string(*shared); // single copy into the return value (was: copy out of Entry)
}
void LruCache::put(const std::string& key, const std::string& value, int ttlSec) {
    std::string v = value;
    put(key, std::move(v), ttlSec);
}
void LruCache::put(const std::string& key, std::string&& value, int ttlSec) {
    // P1.21 FIX: byte-cap — reject oversize values (>256KB) to avoid RAM bomb via L1
    constexpr size_t MAX_ENTRY_BYTES = 256*1024;
    // P2 FIX: الرفض الصامت كان يخفي حمل DB دائم (قوائم 50 منتج لا تُخزن أبداً
    // بلا أي أثر). سجل مخنوق (مرة/60s) — الرؤية بلا log spam كل 10s TTL.
    if (value.size() > MAX_ENTRY_BYTES) {
        static std::atomic<long long> lastWarnSec{0};
        const long long now = std::chrono::duration_cast<std::chrono::seconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        if (now - lastWarnSec.load(std::memory_order_acquire) >= 60 &&
            lastWarnSec.exchange(now, std::memory_order_acq_rel) <= now - 60) {
            LOG_WARN << "LruCache oversize reject (" << value.size() << "B > 256KB) key=" << key.substr(0, 64);
        }
        return; // drop oversize
    }
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    // P1-9 FIX: لا تقدير size*1024 — نستخدم bytes الفعلي + evictIfNeeded الدقيق
    auto it = s.map.find(key);
    if (it!=s.map.end()) { s.bytes -= it->second.value->size() + it->first.size(); s.lru.erase(it->second.lruIt); s.map.erase(it); }
    s.lru.push_front(key);
    size_t entryBytes = value.size() + key.size();
    // P1: move the caller's buffer into shared ownership — zero copy on the rvalue path.
    auto shared = std::make_shared<const std::string>(std::move(value));
    Entry e; e.value = std::move(shared); e.expiry = std::chrono::steady_clock::now()+std::chrono::seconds(ttlSec); e.lruIt = s.lru.begin();
    s.bytes += entryBytes;
    s.map.emplace(key, std::move(e));
    s.evictIfNeeded();
}
void LruCache::del(const std::string& key) {
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);
    auto it=s.map.find(key); if(it!=s.map.end()){ s.bytes -= it->second.value->size() + it->first.size(); s.lru.erase(it->second.lruIt); s.map.erase(it); }
}
void LruCache::clear() {
    for (auto &s: shards_) { std::lock_guard<std::mutex> lk(s.mtx); s.map.clear(); s.lru.clear(); s.bytes = 0; }
}

// Redis pool
RedisCache& RedisCache::instance(){ static RedisCache c; return c; }
RedisCache::RedisCache(){
    const char* url = std::getenv("REDIS_URL");
    std::string u = url?url:"redis://redis:6379";
    auto p = u.find("://");
    std::string hp = (p==std::string::npos)?u:u.substr(p+3);
    auto colon = hp.find(':'); auto slash = hp.find('/');
    std::string h = hp.substr(0, colon==std::string::npos? slash : colon);
    if (!h.empty()) host_=h;
    if (colon!=std::string::npos) {
        std::string ps = hp.substr(colon+1, (slash==std::string::npos? std::string::npos : slash-colon-1));
        try{ port_=std::stoi(ps);}catch(...){}
    }
    initPool();
}
RedisCache::~RedisCache(){ clearPool(); }
bool RedisCache::initPool(){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(poolMtx_);
    for(size_t i=0;i<maxPool_;++i){
        redisContext* c = redisConnect(host_.c_str(), port_);
        if (!c || c->err) { if(c) redisFree(c); continue; }
        struct timeval tv{1,0}; redisSetTimeout(c, tv);
        if (!redisAuthIfNeeded(c)) { redisFree(c); continue; }
        pool_.push_back(c);
    }
    available_.store(!pool_.empty());
    if (!pool_.empty()) consecFails_.store(0);
    return available_.load();
#else
    available_.store(false); return false;
#endif
}
void RedisCache::clearPool(){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(poolMtx_);
    for(auto *p: pool_) redisFree((redisContext*)p);
    pool_.clear();
#endif
    available_.store(false);
}
void RedisCache::recordSuccess() {
    consecFails_.store(0);
    available_.store(true);
}
void RedisCache::recordFailure() {
    int f = consecFails_.fetch_add(1) + 1;
    if (f > 3) available_.store(false);
}
bool RedisCache::probe() {
    if (available_.load()) return true;
#ifdef HAVE_HIREDIS
    long long now = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
    long long last = lastProbeSec_.load();
    // Throttle probes: at most one reconnect attempt per 10s while down.
    if (now - last < 10) return false;
    if (!lastProbeSec_.compare_exchange_strong(last, now)) return available_.load();
    redisContext* c = redisConnect(host_.c_str(), port_);
    if (!c || c->err) { if (c) redisFree(c); return false; }
    struct timeval tv{1,0}; redisSetTimeout(c, tv);
    if (!redisAuthIfNeeded(c)) { redisFree(c); return false; }
    {
        std::lock_guard<std::mutex> lk(poolMtx_);
        if (pool_.size() < maxPool_) pool_.push_back(c);
        else { redisFree(c); return available_.load(); }
    }
    consecFails_.store(0);
    available_.store(true);
    return true;
#else
    return false;
#endif
}
void* RedisCache::borrowFromPool(){
#ifdef HAVE_HIREDIS
    std::unique_lock<std::mutex> lk(poolMtx_);
    if(!pool_.empty()){ void* c=pool_.back(); pool_.pop_back(); return c; }
    lk.unlock();
    // P1.22 FIX: bounded ephemeral — max 4 extra beyond pool, else fail fast to L1 fallback (prevents 50k explosion)
    if (g_ephemeralLive.load() >= 4) return nullptr;
    redisContext* c = redisConnect(host_.c_str(), port_);
    if (!c || c->err) { if(c) redisFree(c); return nullptr; }
    struct timeval tv{1,0}; redisSetTimeout(c, tv);
    if (!redisAuthIfNeeded(c)) { redisFree(c); return nullptr; }
    markEphemeral(c);
    return c;
#else
    return nullptr;
#endif
}
void RedisCache::returnToPool(void* ctx){
#ifdef HAVE_HIREDIS
    if(!ctx) return;
    // Ephemeral connections are single-use: always free, never park in the pool.
    // This keeps the pool bounded at maxPool_ and the ephemeral counter exact.
    {
        std::lock_guard<std::mutex> lk(g_ephemeralMtx);
        if (g_ephemeralSet.erase(ctx) > 0) {
            g_ephemeralLive.fetch_sub(1);
            redisFree((redisContext*)ctx);
            return;
        }
    }
    std::lock_guard<std::mutex> lk(poolMtx_);
    if(pool_.size() < maxPool_){
        // check health
        redisContext* c=(redisContext*)ctx;
        if(c->err){ redisFree(c); return; }
        pool_.push_back(ctx);
        poolCv_.notify_one();
    } else {
        redisFree((redisContext*)ctx);
    }
#endif
}
bool RedisCache::get(const std::string& key, std::string& out){
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    void* ctx = borrowFromPool();
    if(!ctx) { recordFailure(); return false; }
    redisReply* raw = (redisReply*)redisCommand((redisContext*)ctx, "GET %b", key.data(), key.size());
    bool ok=false;
    if(raw){
        std::unique_ptr<redisReply, decltype(&freeReplyObject)> r(raw, &freeReplyObject);
        if(r->type==REDIS_REPLY_STRING){ out.assign(r->str, r->len); ok=true; }
        // Hit or miss both prove the connection works — only transport failure counts.
        recordSuccess();
    } else {
        // broken connection — free via helper so an ephemeral slot is released
        freeRedisContext(ctx);
        recordFailure();
        return false;
    }
    returnToPool(ctx);
    return ok;
#else
    return false;
#endif
}
bool RedisCache::set(const std::string& key, const std::string& val, int ttlSec){
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    void* ctx = borrowFromPool();
    if(!ctx) { recordFailure(); return false; }
    redisReply* raw=nullptr;
    if(ttlSec>0) raw=(redisReply*)redisCommand((redisContext*)ctx, "SET %b %b EX %d", key.data(), key.size(), val.data(), val.size(), ttlSec);
    else raw=(redisReply*)redisCommand((redisContext*)ctx, "SET %b %b", key.data(), key.size(), val.data(), val.size());
    bool ok=false;
    if(raw){
        std::unique_ptr<redisReply, decltype(&freeReplyObject)> r(raw, &freeReplyObject);
        ok=(r->type!=REDIS_REPLY_ERROR);
        if (ok) recordSuccess(); else recordFailure();
    } else { freeRedisContext(ctx); recordFailure(); return false; }
    returnToPool(ctx);
    return ok;
#else
    return false;
#endif
}
bool RedisCache::del(const std::string& key){
#ifdef HAVE_HIREDIS
    if (!available_.load() && !probe()) return false;
    void* ctx = borrowFromPool();
    if(!ctx) { recordFailure(); return false; }
    redisReply* raw=(redisReply*)redisCommand((redisContext*)ctx, "DEL %b", key.data(), key.size());
    bool ok=false;
    if(raw){ std::unique_ptr<redisReply, decltype(&freeReplyObject)> r(raw, &freeReplyObject); ok=(r->type!=REDIS_REPLY_ERROR); if (ok) recordSuccess(); else recordFailure(); }
    else { freeRedisContext(ctx); recordFailure(); return false; }
    returnToPool(ctx);
    return ok;
#else
    return false;
#endif
}

} // namespace utils
