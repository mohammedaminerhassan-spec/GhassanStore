#include "MetricsController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/WorkerPools.h"
#include "../utils/JsonWrite.h"
#include "../utils/RequestOffload.h"
#include "../utils/Governor.h"
#include "../utils/Coalescer.h"
#include "../utils/Presign.h"
#include "../utils/MimallocStats.h"
#include <chrono>
#include <atomic>
#include <cstdio>
#include <memory>
#include <mutex>
#include <sstream>
#include <thread>
#if defined(__linux__)
#include <sys/resource.h>
#endif
using namespace drogon;
namespace {
const auto kStartTime = std::chrono::steady_clock::now();
std::atomic<long> g_maxRssKb{-1};
bool metricsPeerAllowed(const std::string& ip) {
    if (ip.empty() || ip.size() > 45) return false;
    if (ip == "::1" || ip == "::ffff:127.0.0.1" || ip.rfind("127.", 0) == 0) return true;
    if (ip.rfind("::ffff:", 0) == 0) return metricsPeerAllowed(ip.substr(7));
    unsigned a = 0, b = 0, c = 0, d = 0;
    char extra = 0;
    if (std::sscanf(ip.c_str(), "%u.%u.%u.%u%c", &a, &b, &c, &d, &extra) != 4) return false;
    if (a > 255 || b > 255 || c > 255 || d > 255) return false;
    if (a == 10) return true;
    if (a == 172 && b >= 16 && b <= 31) return true;
    if (a == 192 && b == 168) return true;
    if (a == 169 && b == 254) return true;
    return false;
}
bool forwardedAllPrivate(const drogon::HttpRequestPtr& req) {
    const std::string xff = req->getHeader("x-forwarded-for");
    if (xff.empty()) {
        // No forwarded chain: trust only a directly-local scraper. A
        // private-RFC1918 peer *without* XFF means the front proxy stripped
        // it — any internet client reaching that proxy would then pass the
        // peer check, so refuse. (nginx sets XFF on /metrics, line 170.)
        const std::string peer = req->peerAddr().toIp();
        return peer == "::1" || peer == "127.0.0.1" || peer.rfind("127.", 0) == 0;
    }
    if (xff.size() > 512) return false;
    size_t pos = 0;
    while (pos <= xff.size()) {
        const size_t comma = xff.find(',', pos);
        std::string part = xff.substr(pos, comma == std::string::npos ? std::string::npos : comma - pos);
        size_t b = part.find_first_not_of(" \t");
        if (b == std::string::npos) b = part.size();
        size_t e = part.find_last_not_of(" \t");
        if (e == std::string::npos) e = part.size() ? part.size() - 1 : part.size();
        part = part.substr(b, e >= b ? e - b + 1 : 0);
        // Empty entries reject (not skip): a chain of only separators/spaces
        // previously passed vacuously — every entry was skipped and the
        // function returned true. nginx-generated chains never contain
        // empty entries.
        if (part.empty()) return false;
        if (!metricsPeerAllowed(part)) return false;
        if (comma == std::string::npos) break;
        pos = comma + 1;
    }
    return true;
}
void startRssSampler() {
    static std::once_flag once;
    std::call_once(once, [] {
#if defined(__linux__)
        std::thread([] {
            for (;;) {
                struct rusage ru {};
                if (getrusage(RUSAGE_SELF, &ru) == 0) {
                    g_maxRssKb.store(static_cast<long>(ru.ru_maxrss), std::memory_order_relaxed);
                }
                std::this_thread::sleep_for(std::chrono::seconds(15));
            }
        }).detach();
#else
        g_maxRssKb.store(-1, std::memory_order_relaxed);
#endif
    });
}
}
void MetricsController::metrics(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    startRssSampler();
    const std::string peerIp = req->peerAddr().toIp();
    if (!metricsPeerAllowed(peerIp) || !forwardedAllPrivate(req)) {
        auto r = HttpResponse::newHttpResponse();
        r->setStatusCode(k403Forbidden);
        cb(r);
        return;
    }
    ::utils::offloadCallback(::utils::WorkerPools::metricsPool(),
        [](auto&& workerCb) {
            const auto uptime = std::chrono::duration_cast<std::chrono::seconds>(
                std::chrono::steady_clock::now() - kStartTime).count();
    // A plain string builder instead of std::ostringstream: the metrics
    // endpoint is scraped every few seconds and ostringstream allocates a
    // locale-facet-heavy stream object on every call. The emitted text is
    // byte-for-byte the same as before, so existing dashboards and alert
    // rules keep working.
    std::string out;
    out.reserve(3072);
    auto line = [&out](const std::string& text) {
        out += text;
        out += '\n';
    };
    line("# HELP ghassanstore_uptime_seconds Seconds since process start.");
    line("# TYPE ghassanstore_uptime_seconds counter");
    line("ghassanstore_uptime_seconds " + std::to_string(uptime));
    line("# HELP ghassanstore_worker_queue_depth Queued tasks per worker pool.");
    line("# TYPE ghassanstore_worker_queue_depth gauge");
    auto queue = [&out](const char* pool, std::size_t depth) {
        out += "ghassanstore_worker_queue_depth{pool=\"";
        out += pool;
        out += "\"} ";
        out += std::to_string(static_cast<long long>(depth));
        out += '\n';
    };
    queue("cpu", ::utils::WorkerPools::cpuPool().queueSize());
    queue("critical", ::utils::WorkerPools::criticalPool().queueSize());
    queue("notification", ::utils::WorkerPools::notificationPool().queueSize());
    queue("read", ::utils::WorkerPools::readPool().queueSize());
    queue("chat", ::utils::WorkerPools::chatPool().queueSize());
    queue("media", ::utils::WorkerPools::mediaPool().queueSize());
    queue("verify", ::utils::WorkerPools::verifyPool().queueSize());
    queue("webhook", ::utils::WorkerPools::webhookPool().queueSize());
    queue("ai", ::utils::WorkerPools::aiPool().queueSize());
    queue("auth", ::utils::WorkerPools::authPool().queueSize());
    queue("analytics", ::utils::WorkerPools::analyticsPool().queueSize());
    line("# HELP ghassanstore_redis_available 1 when the Redis L2 pool has live connections.");
    line("# TYPE ghassanstore_redis_available gauge");
    line(std::string("ghassanstore_redis_available ") +
         (::utils::RedisCache::instance().isAvailable() ? "1" : "0"));
    line("# HELP ghassanstore_db_configured 1 when a DB client exists (liveness, not a ping).");
    line("# TYPE ghassanstore_db_configured gauge");
    line(std::string("ghassanstore_db_configured ") + (g_db ? "1" : "0"));
    // Cache occupancy and hit ratio. A low L1 hit ratio means the working
    // set does not fit in the in-process cache and every request pays for a
    // Redis round trip plus a database query.
    {
        const auto l1 = ::utils::LruCache::instance().stats();
        line("# HELP ghassanstore_l1_hits_total In-process cache hits.");
        line("# TYPE ghassanstore_l1_hits_total counter");
        line("ghassanstore_l1_hits_total " + std::to_string(l1.hits));
        line("# HELP ghassanstore_l1_misses_total In-process cache misses.");
        line("# TYPE ghassanstore_l1_misses_total counter");
        line("ghassanstore_l1_misses_total " + std::to_string(l1.misses));
        line("# HELP ghassanstore_l1_entries Entries currently held in the in-process cache.");
        line("# TYPE ghassanstore_l1_entries gauge");
        line("ghassanstore_l1_entries " + std::to_string(l1.entries));
        line("# HELP ghassanstore_l1_bytes Bytes currently held in the in-process cache.");
        line("# TYPE ghassanstore_l1_bytes gauge");
        line("ghassanstore_l1_bytes " + std::to_string(l1.bytes));
        unsigned long long rHits = 0, rMisses = 0;
        ::utils::RedisCache::stats(rHits, rMisses);
        line("# HELP ghassanstore_redis_hits_total Shared cache hits.");
        line("# TYPE ghassanstore_redis_hits_total counter");
        line("ghassanstore_redis_hits_total " + std::to_string(rHits));
        line("# HELP ghassanstore_redis_misses_total Shared cache misses.");
        line("# TYPE ghassanstore_redis_misses_total counter");
        line("ghassanstore_redis_misses_total " + std::to_string(rMisses));
    }
    // Request counters. "fast" is a request that never occupied a worker
    // thread; "offloaded" is a request that did; "rejected" is a request that
    // hit a full worker queue and was answered with 503.
    {
        const auto& st = ::utils::RequestStats::instance();
        const auto total = st.total.load(std::memory_order_relaxed);
        const auto fast = st.fastPath.load(std::memory_order_relaxed);
        const auto offloaded = st.offloaded.load(std::memory_order_relaxed);
        const auto rejected = st.rejected.load(std::memory_order_relaxed);
        const auto micros = st.totalMicros.load(std::memory_order_relaxed);
        const auto maxMicros = st.maxMicros.load(std::memory_order_relaxed);
        line("# HELP ghassanstore_requests_total Requests handled.");
        line("# TYPE ghassanstore_requests_total counter");
        line("ghassanstore_requests_total " + std::to_string(total));
        line("# HELP ghassanstore_requests_fast_total Requests answered without a worker thread.");
        line("# TYPE ghassanstore_requests_fast_total counter");
        line("ghassanstore_requests_fast_total " + std::to_string(fast));
        line("# HELP ghassanstore_requests_offloaded_total Requests that used a worker thread.");
        line("# TYPE ghassanstore_requests_offloaded_total counter");
        line("ghassanstore_requests_offloaded_total " + std::to_string(offloaded));
        line("# HELP ghassanstore_requests_rejected_total Requests refused because a worker queue was full.");
        line("# TYPE ghassanstore_requests_rejected_total counter");
        line("ghassanstore_requests_rejected_total " + std::to_string(rejected));
        line("# HELP ghassanstore_request_duration_micros_total Sum of the request durations.");
        line("# TYPE ghassanstore_request_duration_micros_total counter");
        line("ghassanstore_request_duration_micros_total " + std::to_string(micros));
        line("# HELP ghassanstore_request_duration_micros_max Longest request observed since start.");
        line("# TYPE ghassanstore_request_duration_micros_max gauge");
        line("ghassanstore_request_duration_micros_max " + std::to_string(maxMicros));
    }
    // Admission control. The rejected counter is the number of requests
    // that were refused instead of being queued, which is what keeps the
    // resident set flat when the load is above what the machine can serve.
    {
        const auto g = ::utils::Governor::instance().stats();
        line("# HELP ghassanstore_governor_admitted_total Requests that were admitted.");
        line("# TYPE ghassanstore_governor_admitted_total counter");
        line("ghassanstore_governor_admitted_total " + std::to_string(g.admitted));
        line("# HELP ghassanstore_governor_rejected_total Requests refused because their budget was full.");
        line("# TYPE ghassanstore_governor_rejected_total counter");
        line("ghassanstore_governor_rejected_total " + std::to_string(g.rejected));
        static const char* kClassNames[] = {"light", "normal", "heavy", "bulk"};
        line("# HELP ghassanstore_governor_in_flight Requests currently running, per class.");
        line("# TYPE ghassanstore_governor_in_flight gauge");
        for (int i = 0; i < 4; ++i) {
            line("ghassanstore_governor_in_flight{class=\"" + std::string(kClassNames[i]) + "\"} " +
                 std::to_string(g.inFlight[i]));
        }
    }
    // Request coalescing: how many identical concurrent requests were
    // collapsed into a single execution.
    {
        line("# HELP ghassanstore_coalescer_in_flight Identical requests currently being collapsed.");
        line("# TYPE ghassanstore_coalescer_in_flight gauge");
        line("ghassanstore_coalescer_in_flight " + std::to_string(::utils::Coalescer::inFlight()));
        line("# HELP ghassanstore_coalescer_waiters Requests parked on a running flight.");
        line("# TYPE ghassanstore_coalescer_waiters gauge");
        line("ghassanstore_coalescer_waiters " + std::to_string(::utils::Coalescer::waiters()));
    }
    line("# HELP ghassanstore_reel_view_pending Distinct Reel IDs in durable pending/in-flight batches; -1 means Redis unavailable.");
    line("# TYPE ghassanstore_reel_view_pending gauge");
    line("ghassanstore_reel_view_pending " +
         std::to_string(::utils::RedisCache::instance().pendingReelViewCount()));
    // Direct object storage uploads;
    {
        line("# HELP ghassanstore_direct_upload_enabled 1 when the backend signs uploads to an object store.");
        line("# TYPE ghassanstore_direct_upload_enabled gauge");
        line("ghassanstore_direct_upload_enabled " +
             std::to_string(::utils::Presigner::instance().enabled() ? 1 : 0));
    }
    const long rss = g_maxRssKb.load(std::memory_order_relaxed);
    if (rss >= 0) {
        line("# HELP ghassanstore_max_rss_kb Peak resident set size in KiB (Linux only).");
        line("# TYPE ghassanstore_max_rss_kb gauge");
        line("ghassanstore_max_rss_kb " + std::to_string(rss));
    }
    // mimalloc stats
    if (::utils::MimallocStats::isEnabled()) {
        ::utils::MimallocStats::appendToMetrics(out);
    }
    auto resp = HttpResponse::newHttpResponse();
    resp->setBody(std::move(out));
    ::utils::setContentType(resp, "text/plain; version=0.0.4");
    resp->addHeader("Cache-Control", "no-store");
    workerCb(resp);
        },
        std::move(cb), ::utils::Governor::Class::Light);
}
