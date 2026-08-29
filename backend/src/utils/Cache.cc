#include "Cache.h"
#include <cstdlib>

#ifdef HAVE_HIREDIS
#include <hiredis/hiredis.h>
#endif

namespace utils {

// ── LRU ──
LruCache& LruCache::instance() { static LruCache c; return c; }

bool LruCache::isExpired(const Entry& e) const {
    return std::chrono::steady_clock::now() > e.expiry;
}
void LruCache::evictIfNeeded() {
    while (map_.size() > maxSize_ && !lru_.empty()) {
        auto key = lru_.back();
        lru_.pop_back();
        map_.erase(key);
    }
}
std::optional<std::string> LruCache::get(const std::string& key) {
    std::lock_guard<std::mutex> lk(mtx_);
    auto it = map_.find(key);
    if (it==map_.end()) return std::nullopt;
    if (isExpired(it->second)) {
        lru_.erase(it->second.lruIt);
        map_.erase(it);
        return std::nullopt;
    }
    // move to front
    lru_.erase(it->second.lruIt);
    lru_.push_front(key);
    it->second.lruIt = lru_.begin();
    return it->second.value;
}
void LruCache::put(const std::string& key, const std::string& value, int ttlSec) {
    std::lock_guard<std::mutex> lk(mtx_);
    auto it = map_.find(key);
    if (it!=map_.end()) lru_.erase(it->second.lruIt);
    lru_.push_front(key);
    Entry e; e.value=value; e.expiry=std::chrono::steady_clock::now()+std::chrono::seconds(ttlSec); e.lruIt=lru_.begin();
    map_[key]=std::move(e);
    evictIfNeeded();
}
void LruCache::del(const std::string& key) {
    std::lock_guard<std::mutex> lk(mtx_);
    auto it=map_.find(key); if(it!=map_.end()){ lru_.erase(it->second.lruIt); map_.erase(it); }
}
void LruCache::clear(){ std::lock_guard<std::mutex> lk(mtx_); map_.clear(); lru_.clear(); }

// ── Redis L2 (hiredis) ──
RedisCache& RedisCache::instance(){ static RedisCache c; return c; }

RedisCache::RedisCache(){
    const char* url = std::getenv("REDIS_URL");
    std::string u = url?url:"redis://redis:6379";
    // parse redis://host:port
    auto p = u.find("://");
    std::string hp = (p==std::string::npos)?u:u.substr(p+3);
    auto colon = hp.find(':'); auto slash = hp.find('/');
    std::string h = hp.substr(0, colon==std::string::npos? slash : colon);
    if (!h.empty()) host_=h;
    if (colon!=std::string::npos) {
        std::string ps = hp.substr(colon+1, (slash==std::string::npos? std::string::npos : slash-colon-1));
        try{ port_=std::stoi(ps);}catch(...){}
    }
    // try connect lazy
    connect();
}
RedisCache::~RedisCache(){ disconnect(); }

// Internal connect without locking — caller must hold mtx_
bool RedisCache::connectLocked(){
#ifdef HAVE_HIREDIS
    if (ctx_) return true;
    redisContext* c = redisConnect(host_.c_str(), port_);
    if (!c || c->err) { if(c) redisFree(c); available_=false; return false; }
    struct timeval tv{1,0};
    redisSetTimeout(c, tv);
    ctx_=c; available_=true; return true;
#else
    available_=false; return false;
#endif
}
bool RedisCache::connect(){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(mtx_);
    return connectLocked();
#else
    available_=false; return false;
#endif
}
void RedisCache::disconnect(){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(mtx_);
    if (ctx_) { redisFree((redisContext*)ctx_); ctx_=nullptr; }
#endif
    available_=false;
}
bool RedisCache::get(const std::string& key, std::string& out){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(mtx_);
    if (!ctx_ && !connectLocked()) return false;
    redisReply* r = (redisReply*)redisCommand((redisContext*)ctx_, "GET %s", key.c_str());
    if (!r) { available_=false; ctx_=nullptr; return false; }
    bool ok=false;
    if (r->type==REDIS_REPLY_STRING) { out.assign(r->str, r->len); ok=true; }
    freeReplyObject(r);
    return ok;
#else
    return false;
#endif
}
bool RedisCache::set(const std::string& key, const std::string& val, int ttlSec){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(mtx_);
    if (!ctx_ && !connectLocked()) return false;
    redisReply* r=nullptr;
    if (ttlSec>0) r=(redisReply*)redisCommand((redisContext*)ctx_, "SET %s %b EX %d", key.c_str(), val.data(), val.size(), ttlSec);
    else r=(redisReply*)redisCommand((redisContext*)ctx_, "SET %s %b", key.c_str(), val.data(), val.size());
    if (!r) { available_=false; ctx_=nullptr; return false; }
    bool ok = (r->type!=REDIS_REPLY_ERROR);
    freeReplyObject(r);
    return ok;
#else
    return false;
#endif
}
bool RedisCache::del(const std::string& key){
#ifdef HAVE_HIREDIS
    std::lock_guard<std::mutex> lk(mtx_);
    if (!ctx_ && !connectLocked()) return false;
    redisReply* r=(redisReply*)redisCommand((redisContext*)ctx_, "DEL %s", key.c_str());
    if(!r) return false;
    freeReplyObject(r); return true;
#else
    return false;
#endif
}

} // namespace utils
