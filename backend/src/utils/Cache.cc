#include "Cache.h"
#include <chrono>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_set>
#include <trantor/utils/Logger.h>
#ifdef HAVE_HIREDIS
#include <hiredis/hiredis.h>
#endif

namespace utils {

namespace {

std::mutex g_ephemeralMtx;
std::unordered_set<void*> g_ephemeralSet;
std::atomic<int> g_ephemeralLive{0};
void markEphemeral(void* c) {

    std::lock_guard<std::mutex> lk(g_ephemeralMtx);
    g_ephemeralSet.insert(c);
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

#ifdef HAVE_HIREDIS
constexpr long kSubscriberIdleTimeoutSec = 300;

static bool redisAuthIfNeeded(redisContext* c) {
    if (!c || c->err) return false;
    const char* pw = std::getenv("REDIS_PASSWORD");
    std::string password = pw ? pw : "";
    if (password.empty() || password == "dev_only_change_me") {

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

    if (password.empty()) return true;
    void* r = redisCommand(c, "AUTH %s", password.c_str());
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

bool LruCache::Shard::isExpired(const Entry& e) const {
    return std::chrono::steady_clock::now() > e.expiry;
}
void LruCache::Shard::evictIfNeeded() {
    const size_t perShardMax = 1000 / kShards + 10;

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
    return std::string(*shared);
}
void LruCache::put(const std::string& key, const std::string& value, int ttlSec) {
    std::string v = value;
    put(key, std::move(v), ttlSec);
}
void LruCache::put(const std::string& key, std::string&& value, int ttlSec) {

    constexpr size_t MAX_ENTRY_BYTES = 256*1024;

    if (value.size() > MAX_ENTRY_BYTES) {
        static std::atomic<long long> lastWarnSec{0};
        const long long now = std::chrono::duration_cast<std::chrono::seconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
        if (now - lastWarnSec.load(std::memory_order_acquire) >= 60 &&
            lastWarnSec.exchange(now, std::memory_order_acq_rel) <= now - 60) {
            LOG_WARN << "LruCache oversize reject (" << value.size() << "B > 256KB) key=" << key.substr(0, 64);
        }
        return;
    }
    size_t idx = shardFor(key);
    auto &s = shards_[idx];
    std::lock_guard<std::mutex> lk(s.mtx);

    auto it = s.map.find(key);
    if (it!=s.map.end()) { s.bytes -= it->second.value->size() + it->first.size(); s.lru.erase(it->second.lruIt); s.map.erase(it); }
    s.lru.push_front(key);
    size_t entryBytes = value.size() + key.size();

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
    if (const char* e = std::getenv("REDIS_POOL_SIZE")) {
        try {
            int v = std::stoi(e);
            if (v >= 4 && v <= 32) maxPool_ = static_cast<size_t>(v);
        } catch (...) {}
    }
    std::lock_guard<std::mutex> lk(poolMtx_);
    for(size_t i=0;i<maxPool_;++i){

        struct timeval ctv{1,0};
        redisContext* c = redisConnectWithTimeout(host_.c_str(), port_, ctv);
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

    if (now - last < 30) return false;
    if (!lastProbeSec_.compare_exchange_strong(last, now)) return available_.load();
    struct timeval ctv{1,0};
    redisContext* c = redisConnectWithTimeout(host_.c_str(), port_, ctv);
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

    if (!available_.load()) return nullptr;

    int live = g_ephemeralLive.load();
    while (live < 4) {
        if (g_ephemeralLive.compare_exchange_weak(live, live + 1)) break;
    }
    if (live >= 4) return nullptr;
    struct timeval ctv{0,500000};
    redisContext* c = redisConnectWithTimeout(host_.c_str(), port_, ctv);
    if (!c || c->err) { if(c) redisFree(c); recordFailure(); g_ephemeralLive.fetch_sub(1); return nullptr; }
    struct timeval tv{1,0}; redisSetTimeout(c, tv);
    if (!redisAuthIfNeeded(c)) { redisFree(c); g_ephemeralLive.fetch_sub(1); return nullptr; }
    markEphemeral(c);
    return c;
#else
    return nullptr;
#endif
}
void RedisCache::returnToPool(void* ctx){
#ifdef HAVE_HIREDIS
    if(!ctx) return;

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

        recordSuccess();
    } else {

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

bool RedisCache::incrWithTtl(const std::string& key, int ttlSec, long long& out){
#ifdef HAVE_HIREDIS
    if (key.empty() || key.size() > 512 || ttlSec <= 0) return false;
    if (!available_.load() && !probe()) return false;
    void* ctx = borrowFromPool();
    if(!ctx) { recordFailure(); return false; }

    // MULTI / INCR / EXPIRE / EXEC so the counter and its window are set in one
    // atomic round trip. Doing INCR then EXPIRE as two commands would leave a
    // window where a crash (or a pool-exhausted return false) leaves a key
    // with no TTL, so the counter would never reset.
    bool ok = false;
    if (redisCommand((redisContext*)ctx, "MULTI") != nullptr) {
        redisCommand((redisContext*)ctx, "INCR %b", key.data(), key.size());
        redisCommand((redisContext*)ctx, "EXPIRE %b %d", key.data(), key.size(), ttlSec);
        redisReply* raw = (redisReply*)redisCommand((redisContext*)ctx, "EXEC");
        if (raw) {
            std::unique_ptr<redisReply, decltype(&freeReplyObject)> r(raw, &freeReplyObject);
            ok = (r->type == REDIS_REPLY_ARRAY && r->elements == 2);
            if (ok) {
                // EXEC returns [INCR-reply, EXPIRE-reply]; elements are ordered.
                if (r->element[0] && r->element[0]->type == REDIS_REPLY_INTEGER) {
                    out = r->element[0]->integer;
                } else {
                    ok = false;
                }
            }
        }
    }
    if (ok) recordSuccess(); else recordFailure();
    returnToPool(ctx);
    return ok;
#else
    (void)out;
    return false;
#endif
}

bool RedisCache::publish(const std::string& channel, const std::string& msg) {
#ifdef HAVE_HIREDIS
    if (channel.empty() || channel.size() > 256 || msg.empty() || msg.size() > 128u * 1024u) return false;
    if (!available_.load() && !probe()) return false;
    void* ctx = borrowFromPool();
    if (ctx == nullptr) { recordFailure(); return false; }
    redisReply* raw = static_cast<redisReply*>(redisCommand(
        static_cast<redisContext*>(ctx), "PUBLISH %b %b",
        channel.data(), channel.size(), msg.data(), msg.size()));
    bool ok = false;
    if (raw != nullptr) {
        std::unique_ptr<redisReply, decltype(&freeReplyObject)> r(raw, &freeReplyObject);
        ok = (r->type != REDIS_REPLY_ERROR);
        if (ok) recordSuccess(); else recordFailure();
    } else {
        freeRedisContext(ctx);
        recordFailure();
        return false;
    }
    returnToPool(ctx);
    return ok;
#else
    (void)channel; (void)msg;
    return false;
#endif
}

void RedisCache::subscribeLoop(const std::string& channel, SubCallback cb) {
#ifdef HAVE_HIREDIS
    if (channel.empty() || !cb) return;
    for (;;) {
        redisContext* c = nullptr;
        {
            struct timeval ctv{2, 0};
            c = redisConnectWithTimeout(host_.c_str(), port_, ctv);
            if (c == nullptr) {
                std::this_thread::sleep_for(std::chrono::seconds(2));
                continue;
            }
            if (c->err != 0) {
                redisFree(c);
                std::this_thread::sleep_for(std::chrono::seconds(2));
                continue;
            }
            struct timeval tv{kSubscriberIdleTimeoutSec, 0};
            if (redisSetTimeout(c, tv) != REDIS_OK) {
                redisFree(c);
                std::this_thread::sleep_for(std::chrono::seconds(2));
                continue;
            }
            if (!redisAuthIfNeeded(c)) {
                redisFree(c);
                std::this_thread::sleep_for(std::chrono::seconds(2));
                continue;
            }
            void* r = redisCommand(c, "SUBSCRIBE %b", channel.data(), channel.size());
            if (r == nullptr) {
                redisFree(c);
                std::this_thread::sleep_for(std::chrono::seconds(2));
                continue;
            }
            freeReplyObject(r);
        }
        for (;;) {
            redisReply* reply = nullptr;
            const int rc = redisGetReply(c, reinterpret_cast<void**>(&reply));
            if (rc != REDIS_OK || reply == nullptr) break;
            std::unique_ptr<redisReply, decltype(&freeReplyObject)> guard(reply, &freeReplyObject);
            if (guard->type == REDIS_REPLY_ARRAY && guard->elements == 3 && guard->element[0]->type == REDIS_REPLY_STRING) {
                std::string kind(guard->element[0]->str != nullptr ? guard->element[0]->str : "", guard->element[0]->len);
                if (kind == "message" && guard->element[1]->type == REDIS_REPLY_STRING && guard->element[2]->type == REDIS_REPLY_STRING) {
                    std::string ch(guard->element[1]->str != nullptr ? guard->element[1]->str : "", guard->element[1]->len);
                    std::string payload(guard->element[2]->str != nullptr ? guard->element[2]->str : "", guard->element[2]->len);
                    try { cb(ch, payload); } catch (...) {}
                }
            }
        }
        redisFree(c);
        std::this_thread::sleep_for(std::chrono::seconds(2));
    }
#else
    (void)channel; (void)cb;
#endif
}

}
