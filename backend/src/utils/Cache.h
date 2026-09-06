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

/**
 * LRU + TTL cache — sharded + versioned, خفيف جدا على RAM
 * B.4: 16 shards, each mutex, versioned namespace -> no clear() stampede
 * B.3: Redis bounded pool (8 ctx) + single-flight protection via L1
 */
namespace utils {

class LruCache {
public:
    static LruCache& instance();
    std::optional<std::string> get(const std::string& key);
    // P1: zero-copy hit — shares ownership of the cached bytes, no 256KB copy.
    std::shared_ptr<const std::string> getShared(const std::string& key);
    void put(const std::string& key, const std::string& value, int ttlSec = 10);
    void put(const std::string& key, std::string&& value, int ttlSec = 10);
    void del(const std::string& key);
    void clear();
    // versioned namespace — increment instead of clear
    static int getProductVersion();
    static void incrementProductVersion();
    static int getReelVersion();
    static void incrementReelVersion();
    static std::string versionedKey(const std::string& ns, const std::string& key);
private:
    LruCache();
    struct Entry {
        // P1: shared ownership — get() copies once into the return value,
        // getShared() copies nothing; no duplicate 256KB buffers per hit.
        std::shared_ptr<const std::string> value;
        std::chrono::steady_clock::time_point expiry;
        std::list<std::string>::iterator lruIt;
    };
    struct Shard {
        std::unordered_map<std::string, Entry> map;
        std::list<std::string> lru;
        std::mutex mtx;
        // P1-9 FIX: عدّاد بايتات دقيق بدل تقدير size*1024 الخاطئ
        size_t bytes = 0;
        void evictIfNeeded();
        bool isExpired(const Entry& e) const;
    };
    static constexpr size_t kShards = 16;
    std::vector<Shard> shards_;
    size_t shardFor(const std::string& key) const {
        return std::hash<std::string>{}(key) % kShards;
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
    bool isAvailable() const { return available_.load(); }
    // Probe opportunity: try one reconnect when marked unavailable (throttled).
    bool probe();
    // pool stats
    size_t poolSize() const { return pool_.size(); }
private:
    RedisCache();
    ~RedisCache();
    bool connectOne(void* &outCtx);
    void returnToPool(void* ctx);
    void* borrowFromPool();
    std::vector<void*> pool_;
    mutable std::mutex poolMtx_;
    std::condition_variable poolCv_;
    size_t maxPool_ = 8;
    std::atomic<bool> available_{false};
    // P0 FIX: consecutive-failure tracking — available_ goes false only after
    // >3 consecutive command failures (not on a single transient blip).
    std::atomic<int> consecFails_{0};
    std::atomic<long long> lastProbeSec_{0};
    void recordSuccess();
    void recordFailure();
    std::string host_ = "127.0.0.1";
    int port_ = 6379;
    bool initPool();
    void clearPool();
};

} // namespace utils
