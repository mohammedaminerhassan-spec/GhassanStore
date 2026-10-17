#include "MetricsController.h"
#include <drogon/drogon.h>
#include "../utils/Globals.h"
#include "../utils/Cache.h"
#include "../utils/WorkerPools.h"
#include <chrono>
#include <atomic>
#include <cstdio>
#include <memory>
#include <mutex>
#include <sstream>
#include <thread>
#if defined(__linux__)
#include <sys/resource.h>
#include "../utils/JsonWrite.h"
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
    if (xff.empty() || xff.size() > 512) return true;
    size_t pos = 0;
    while (pos <= xff.size()) {
        const size_t comma = xff.find(',', pos);
        std::string part = xff.substr(pos, comma == std::string::npos ? std::string::npos : comma - pos);
        size_t b = part.find_first_not_of(" \t");
        if (b == std::string::npos) b = part.size();
        size_t e = part.find_last_not_of(" \t");
        if (e == std::string::npos) e = part.size() ? part.size() - 1 : part.size();
        part = part.substr(b, e >= b ? e - b + 1 : 0);
        if (!part.empty() && !metricsPeerAllowed(part)) return false;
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
        << "ghassanstore_worker_queue_depth{pool=\"read\"} " << ::utils::WorkerPools::readPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"chat\"} " << ::utils::WorkerPools::chatPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"media\"} " << ::utils::WorkerPools::mediaPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"webhook\"} " << ::utils::WorkerPools::webhookPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"ai\"} " << ::utils::WorkerPools::aiPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"auth\"} " << ::utils::WorkerPools::authPool().queueSize() << "\n"
        << "ghassanstore_worker_queue_depth{pool=\"analytics\"} " << ::utils::WorkerPools::analyticsPool().queueSize() << "\n"
        << "# HELP ghassanstore_redis_available 1 when the Redis L2 pool has live connections.\n"
        << "# TYPE ghassanstore_redis_available gauge\n"
        << "ghassanstore_redis_available " << (::utils::RedisCache::instance().isAvailable() ? 1 : 0) << "\n"
        << "# HELP ghassanstore_db_configured 1 when a DB client exists (liveness, not a ping).\n"
        << "# TYPE ghassanstore_db_configured gauge\n"
        << "ghassanstore_db_configured " << (g_db ? 1 : 0) << "\n";
    const long rss = g_maxRssKb.load(std::memory_order_relaxed);
    if (rss >= 0) {
        out << "# HELP ghassanstore_max_rss_kb Peak resident set size in KiB (Linux only).\n"
            << "# TYPE ghassanstore_max_rss_kb gauge\n"
            << "ghassanstore_max_rss_kb " << rss << "\n";
    }
    auto resp = HttpResponse::newHttpResponse();
    resp->setBody(out.str());
    ::utils::setContentType(resp, "text/plain; version=0.0.4");
    resp->addHeader("Cache-Control", "no-store");
    cb(resp);
}
