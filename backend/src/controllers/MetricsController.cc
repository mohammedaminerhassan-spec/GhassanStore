#include "MetricsController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/WorkerPools.h"
#include <chrono>
#include <cstdio>
#include <memory>
#include <sstream>
using namespace drogon;

namespace {
// Process start timestamp — set once, lock-free reads afterwards.
const auto kStartTime = std::chrono::steady_clock::now();

long rssKb() {
#ifdef __linux__
    // VmRSS from /proc/self/status — best-effort, -1 when unreadable.
    // P1 FIX: unique_ptr<FILE, fclose> — exception-safe, no raw fclose path.
    try {
        std::unique_ptr<FILE, decltype(&fclose)> f(fopen("/proc/self/status", "r"), &fclose);
        if (!f) return -1;
        char line[256];
        long rss = -1;
        while (fgets(line, sizeof(line), f.get())) {
            if (sscanf(line, "VmRSS: %ld", &rss) == 1) break;
        }
        return rss;
    } catch (...) { return -1; }
#else
    return -1;
#endif
}
} // namespace

void MetricsController::metrics(const drogon::HttpRequestPtr& req, std::function<void(const drogon::HttpResponsePtr&)>&& cb) {
    // P0 FIX: localhost-only — metrics expose internals, never public.
    // P1 FIX: عائلة loopback كاملة (127/8 + ::1 + mapped). شبكة docker تبقى
    // مرفوضة عمداً: الكشط يمر عبر nginx المقيد بـ127.0.0.1.
    const std::string peerIp = req->peerAddr().toIp();
    const bool loopback = peerIp == "127.0.0.1" || peerIp == "::1" || peerIp == "::ffff:127.0.0.1" ||
        peerIp.rfind("127.", 0) == 0;
    if (!loopback) {
        auto r = HttpResponse::newHttpResponse();
        r->setStatusCode(k403Forbidden);
        cb(r);
        return;
    }
    // No offload needed: everything below is an atomic/lock-free snapshot.
    const auto uptime = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::steady_clock::now() - kStartTime).count();
    std::ostringstream out;
    out << "# HELP ghassanstore_uptime_seconds Seconds since process start.\n"
        << "# TYPE ghassanstore_uptime_seconds counter\n"
        << "ghassanstore_uptime_seconds " << uptime << "\n"
        << "# HELP ghassanstore_worker_queue_depth Queued tasks per worker pool.\n"
        << "# TYPE ghassanstore_worker_queue_depth gauge\n"
        << "ghassanstore_worker_queue_depth{pool=\"cpu\"} " << ::utils::WorkerPools::cpuPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"critical\"} " << ::utils::WorkerPools::criticalPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"notification\"} " << ::utils::WorkerPools::notificationPool().queueSize() << "\n"
        // P1 FIX: media/webhook pools exist (WorkerPools.h) but had no gauges —
        // upload saturation / PayPal webhook backlog were invisible to alerts.
        << "ghassanstore_worker_queue_depth{pool=\"media\"} " << ::utils::WorkerPools::mediaPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"webhook\"} " << ::utils::WorkerPools::webhookPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"ai\"} " << ::utils::WorkerPools::aiPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"analytics\"} " << ::utils::WorkerPools::analyticsPool().queueSize() << "\n"
        << "# HELP ghassanstore_redis_available 1 when the Redis L2 pool has live connections.\n"
        << "# TYPE ghassanstore_redis_available gauge\n"
        << "ghassanstore_redis_available " << (::utils::RedisCache::instance().isAvailable() ? 1 : 0) << "\n"
        << "# HELP ghassanstore_db_configured 1 when a DB client exists (liveness, not a ping).\n"
        << "# TYPE ghassanstore_db_configured gauge\n"
        << "ghassanstore_db_configured " << (g_db ? 1 : 0) << "\n";
    const long rss = rssKb();
    if (rss >= 0) {
        out << "# HELP ghassanstore_rss_kb Resident set size in KiB (Linux only).\n"
            << "# TYPE ghassanstore_rss_kb gauge\n"
            << "ghassanstore_rss_kb " << rss << "\n";
    }
    auto resp = HttpResponse::newHttpResponse();
    resp->setBody(out.str());
    resp->addHeader("Content-Type", "text/plain; version=0.0.4");
    resp->addHeader("Cache-Control", "no-store");
    cb(resp);
}
