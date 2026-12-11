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
# if __has_include(<xxhash.h>)
# include <xxhash.h>
# define GS_HAVE_XXHASH 1
# endif
#endif
#ifdef HAVE_HIREDIS
#include <hiredis/hiredis.h>
#endif
namespace utils {
class LruCache {
public:
    static LruCache& instance();
    static LruCache& viewInstance();
    std::optional<std::string> get(const std::string& key);
    std::shared_ptr<const std::string> getShared(const std::string& key);
    // Stale-while-revalidate read: returns the value even when expired by
    // less than graceSec (without refreshing its TTL or LRU position), so
    // feed fast paths can serve stale instantly and refresh in background.
    std::shared_ptr<const std::string> getSharedAllowExpired(const std::string& key, int graceSec);
    void put(const std::string& key, const std::string& value, int ttlSec = 10);
    void put(const std::string& key, std::string&& value, int ttlSec = 10);
    void del(const std::string& key);
    static int getProductVersion();
    static void incrementProductVersion();
    static int getReelVersion();
    static void incrementReelVersion();
    static std::string versionedKey(const std::string& ns, const std::string& key);
    // Hit ratio and occupancy of the in-process cache. Exposed through
    // /metrics: a low ratio means the working set does not fit in the cache
    // and every request is paying for a Redis round trip and a database
    // query.
    struct Stats {
        unsigned long long hits{0};
        unsigned long long misses{0};
        unsigned long long bytes{0};
        unsigned long long entries{0};
        // M-6: oversize puts rejected (>256KB) — exposed for /metrics so a
        // working-set mismatch is visible instead of silent sampled logs.
        unsigned long long oversizedRejects{0};
    };
    Stats stats();
private:
    LruCache();
    
    // Forward declaration
    struct Shard;
    
    // Define LruNode first so it can be used by both Entry and Shard
    struct LruNode {
        std::string key;
        std::shared_ptr<const std::string> value;
        std::chrono::steady_clock::time_point expiry;
    };
    using LruNodeList = std::list<LruNode>;
    
    struct Entry {
        std::shared_ptr<const std::string> value;
        // Iterator to the intrusive LRU list node (expiry lives on the node)
        using LruIterator = LruNodeList::iterator;
        LruIterator lruIt;
    };
    
    struct Shard {
        std::unordered_map<std::string, Entry> map;
        // Intrusive LRU: the list stores the key + value pointer together.
        // The map stores an iterator to the list node, avoiding duplicate key storage.
        LruNodeList lru;
        std::mutex mtx;
        size_t bytes = 0;
        void evictIfNeeded();
        bool isExpired(const LruNode& e) const;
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
    static std::atomic<unsigned long long> hits_;
    static std::atomic<unsigned long long> misses_;
    static std::atomic<unsigned long long> oversizedRejects_;
};
struct DurablePendingReelView {
    std::string reelId;
    long long delta{0};
    long long batchSequence{0};
};
enum class ReelViewRecordResult {
    Recorded,
    Duplicate,
    CapacityReached, // Redis reserved the debounce key; caller must persist directly to SQL.
    Unavailable,     // Redis unavailable before the atomic script was sent.
    Indeterminate    // The command outcome is unknown; the caller must not fall back to SQL.
};
class RedisCache {
public:
    static RedisCache& instance();
    bool get(const std::string& key, std::string& out);
    ReelViewRecordResult recordReelViewIfNew(const std::string& debounceKey,
                                             const std::string& reelId,
                                             int ttlSec = 86400);
    // Claims at most maxItems. Each claim is persisted in Redis before it is
    // returned and remains recoverable until acknowledgePendingReelViews().
    // Returns false when Redis is unavailable or the sequence watermark needs
    // initialization from PostgreSQL first.
    bool claimPendingReelViews(std::size_t maxItems,
                               std::vector<DurablePendingReelView>& out,
                               bool& sequenceNeedsInitialization);
    bool ensureReelViewSequenceAtLeast(long long minimumSequence);
    bool acknowledgePendingReelViews(const std::vector<DurablePendingReelView>& batch);
    // Number of distinct Reel IDs in pending/in-flight view batches; -1 if Redis is unavailable.
    long long pendingReelViewCount();
    bool set(const std::string& key, const std::string& val, int ttlSec);
    bool del(const std::string& key);
    bool incrWithTtl(const std::string& key, int ttlSec, long long& out);
    // M-13 atomic check-and-charge: single Lua INCRBY; charges `delta` only
    // when the resulting total stays <= cap (else rolls back and out=-1).
    // Returns false on any Redis failure — `out` untouched; callers must
    // fail closed and must NOT retry against a local counter (double-charge).
    bool incrByCapped(const std::string& key, long long delta, long long cap, int ttlSec, long long& out);
    // M-5 pool gauges for /metrics.
    std::size_t poolSize() const { return poolSize_.load(std::memory_order_relaxed); }
    unsigned long long poolTimeouts() const { return poolTimeouts_.load(std::memory_order_relaxed); }
    // In-process fixed-window counter used ONLY as the fallback when Redis is
    // unavailable, so a Redis outage cannot silently disable rate limits
    // (product/reel/order creation budgets feed paid moderation calls).
    // Returns false when the bounded local map is full (fail closed: callers
    // must treat false as "limited", same as a blown budget).
    bool incrLocalWithTtl(const std::string& key, int ttlSec, long long& out);
    bool isAvailable() const { return available_.load(); }
    // Changes on observed Redis failures and successful recovery. Consumers that
    // maintain durable sequence watermarks can reconcile only after health changes.
    unsigned long long healthEpoch() const { return healthEpoch_.load(std::memory_order_acquire); }
    bool probe();
    bool publish(const std::string& channel, const std::string& msg);
    // Hit ratio of the shared Redis tier.
    static void stats(unsigned long long& hits, unsigned long long& misses);
    using SubCallback = std::function<void(const std::string& channel, const std::string& msg)>;
    void subscribeLoop(const std::string& channel, SubCallback cb);
private:
    RedisCache();
    ~RedisCache();
    bool initPool();
    std::atomic<unsigned long long> poolTimeouts_{0};
    std::atomic<size_t> poolSize_{0};
    std::atomic<bool> available_{false};
    std::atomic<unsigned long long> healthEpoch_{0};
    std::atomic<int> consecFails_{0};
    std::atomic<long long> lastProbeSec_{0};
    static std::atomic<unsigned long long> hits_;
    static std::atomic<unsigned long long> misses_;
    void recordSuccess();
    void recordFailure();
    std::string host_ = "127.0.0.1";
    int port_ = 6379;
    std::string username_;
    std::string password_;
#ifdef HAVE_HIREDIS
    struct Pool;
    // H-3: atomic shared_ptr snapshot — readers never take initMtx_ per op;
    // writers CAS-install/clear. (C++20 atomic<shared_ptr>.)
    std::atomic<std::shared_ptr<Pool>> pool_;
    std::shared_ptr<Pool> snapshotPool();
#endif
};
}
