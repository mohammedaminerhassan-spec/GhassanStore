#pragma once
#include <string>
#include <memory>
#include <unordered_map>
#include <list>
#include <mutex>
#include <optional>
#include <chrono>
#include <vector>
#include <atomic>
#include <condition_variable>
#include <functional>
#ifdef __has_include
#  if __has_include(<xxhash.h>)
#    include <xxhash.h>
#    define GS_HAVE_XXHASH 1
#  endif
#endif

namespace utils {

class LruCache {
public:
    static LruCache& instance();
    static LruCache& viewInstance();
    std::optional<std::string> get(const std::string& key);

    std::shared_ptr<const std::string> getShared(const std::string& key);
    void put(const std::string& key, const std::string& value, int ttlSec = 10);
    void put(const std::string& key, std::string&& value, int ttlSec = 10);
    void del(const std::string& key);
    void clear();

    static int getProductVersion();
    static void incrementProductVersion();
    static int getReelVersion();
    static void incrementReelVersion();
    static std::string versionedKey(const std::string& ns, const std::string& key);
private:
    LruCache();
    struct Entry {

        std::shared_ptr<const std::string> value;
        std::chrono::steady_clock::time_point expiry;
        std::list<std::string>::iterator lruIt;
    };
    struct Shard {
        std::unordered_map<std::string, Entry> map;
        std::list<std::string> lru;
        std::mutex mtx;

        size_t bytes = 0;
        void evictIfNeeded();
        bool isExpired(const Entry& e) const;
    };
    static constexpr size_t kShards = 16;
    std::vector<Shard> shards_;
    size_t shardFor(const std::string& key) const {
#ifdef GS_HAVE_XXHASH
        return static_cast<size_t>(XXH3_64bits(key.data(), key.size())) % kShards;
#else
        return std::hash<std::string>{}(key) % kShards;
#endif
    }
    static std::atomic<int> productVersion_;
    static std::atomic<int> reelVersion_;
};

class RedisCache {
public:
    static RedisCache& instance();
    bool get(const std::string& key, std::string& out);
    bool set(const std::string& key, const std::string& val, int ttlSec);
    bool del(const std::string& key);
    // Atomic INCR + EXPIRE in one round trip. Returns false when Redis is
    // unavailable or hiredis was not compiled in, so callers must have a
    // local fallback. `out` receives the post-increment value.
    bool incrWithTtl(const std::string& key, int ttlSec, long long& out);
    bool isAvailable() const { return available_.load(); }

    bool probe();

    bool publish(const std::string& channel, const std::string& msg);
    using SubCallback = std::function<void(const std::string& channel, const std::string& msg)>;
    void subscribeLoop(const std::string& channel, SubCallback cb);

    size_t poolSize() const { std::lock_guard<std::mutex> lk(poolMtx_); return pool_.size(); }
private:
    RedisCache();
    ~RedisCache();
    bool connectOne(void* &outCtx);
    void returnToPool(void* ctx);
    void* borrowFromPool();
    std::vector<void*> pool_;
    mutable std::mutex poolMtx_;
    std::condition_variable poolCv_;
    size_t maxPool_ = 16;
    std::atomic<bool> available_{false};

    std::atomic<int> consecFails_{0};
    std::atomic<long long> lastProbeSec_{0};
    void recordSuccess();
    void recordFailure();
    std::string host_ = "127.0.0.1";
    int port_ = 6379;
    bool initPool();
    void clearPool();
};

}
