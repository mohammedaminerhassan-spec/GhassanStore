#include "WorkerPools.h"
#include <cstdlib>
#include <algorithm>
#include <cmath>
#include <fstream>
#include <string>
#include <thread>
#include <trantor/utils/Logger.h>
namespace utils {
AsyncWorker& WorkerPools::cpuPool() { static AsyncWorker cpuWorker; return cpuWorker; }
AsyncWorker& WorkerPools::criticalPool() { static AsyncWorker criticalWorker; return criticalWorker; }
AsyncWorker& WorkerPools::callPool() { static AsyncWorker callWorker; return callWorker; }
AsyncWorker& WorkerPools::adminPool() { static AsyncWorker adminWorker; return adminWorker; }
AsyncWorker& WorkerPools::healthPool() { static AsyncWorker healthWorker; return healthWorker; }
AsyncWorker& WorkerPools::readPool() { static AsyncWorker readWorker; return readWorker; }
AsyncWorker& WorkerPools::chatPool() { static AsyncWorker chatWorker; return chatWorker; }
AsyncWorker& WorkerPools::notificationPool() { static AsyncWorker notificationWorker; return notificationWorker; }
AsyncWorker& WorkerPools::mediaPool() { static AsyncWorker mediaWorker; return mediaWorker; }
AsyncWorker& WorkerPools::webhookPool() { static AsyncWorker webhookWorker; return webhookWorker; }
AsyncWorker& WorkerPools::moderationPool() { static AsyncWorker moderationWorker; return moderationWorker; }
AsyncWorker& WorkerPools::aiPool() { static AsyncWorker aiWorker; return aiWorker; }
AsyncWorker& WorkerPools::authPool() { static AsyncWorker authWorker; return authWorker; }
AsyncWorker& WorkerPools::analyticsPool() { static AsyncWorker analyticsWorker; return analyticsWorker; }
AsyncWorker& WorkerPools::metricsPool() { static AsyncWorker metricsWorker; return metricsWorker; }
namespace {
int envThreads(const char* name, int fallback, int ceiling) {
    if (const char* e = std::getenv(name)) {
        try {
            const int v = std::stoi(e);
            if (v > ceiling) {
                LOG_WARN << "[WorkerPools] " << name << "=" << v << " clamped to " << ceiling;
                return ceiling;
            }
            return std::clamp(v, 1, ceiling);
        } catch (...) {}
    }
    return fallback;
}
std::size_t readCap(const char* name, std::size_t fallback, std::size_t ceiling) {
    if (const char* e = std::getenv(name)) {
        try {
            auto v = static_cast<std::size_t>(std::stoull(e));
            if (v > ceiling) LOG_WARN << "[WorkerPools] " << name << "=" << v << " exceeds ceiling " << ceiling << " — clamped";
            return std::max<std::size_t>(1, std::min(v, ceiling));
        } catch (...) {}
    }
    return std::min(fallback, ceiling);
}
double cgroupCpuQuota() {
    {
        std::ifstream v2("/sys/fs/cgroup/cpu.max");
        std::string quotaStr, periodStr;
        if (v2 >> quotaStr >> periodStr) {
            if (quotaStr != "max") {
                try {
                    const double quota = std::stod(quotaStr);
                    const double period = periodStr == "max" ? 100000.0 : std::stod(periodStr);
                    if (quota > 0 && period > 0) return quota / period;
                } catch (...) {}
            } else {
                return 0.0;
            }
        }
    }
    {
        std::ifstream quotaFile("/sys/fs/cgroup/cpu/cpu.cfs_quota_us");
        std::ifstream periodFile("/sys/fs/cgroup/cpu/cpu.cfs_period_us");
        double quota = 0, period = 0;
        if ((quotaFile >> quota) && (periodFile >> period) && quota > 0 && period > 0) {
            return quota / period;
        }
    }
    return 0.0;
}
int dbConnSlots() {
    const char* e = std::getenv("DB_CONNS");
    if (!e) return 8;
    try {
        int v = std::stoi(e);
        return std::clamp(v, 1, 32);
    } catch (...) {
        return 8;
    }
}
}
void WorkerPools::startAll() {
    unsigned hw = std::thread::hardware_concurrency();
    if (hw == 0) hw = 4;
    const double quota = cgroupCpuQuota();
    unsigned effCores = hw;
    if (quota > 0) {
        effCores = static_cast<unsigned>(std::ceil(quota));
        if (effCores == 0) effCores = 1;
    }
    if (effCores > 16) effCores = 16;
    const int poolCeiling = std::max(2, static_cast<int>(effCores) * 4);
    // Worker pools are I/O-bound (DB, Redis, HTTPS), not CPU-bound: threads spend
    // their time parked, so thread count is bounded by connection pools and fds,
    // not by cores. Sizing the budget off cores starves every pool to a single
    // thread on a small box, which turns one slow provider call into a full stall
    // of that endpoint category. The budget exists only as a guard rail against
    // absurd misconfiguration, so keep it well above the shipped profile.
    const int totalBudget = std::max(48, static_cast<int>(effCores) * 24);
    // The read pool is the only pool whose throughput is bounded by the
    // DATABASE connection pool: every cache miss performs a blocking
    // execSqlSync, so a read thread can only ever have one query in flight.
    // Sizing it below the number of database connections leaves connections
    // idle and the read path artificially serialised.
    const int dbSlots = dbConnSlots();
    const int readDefault = std::max(2, std::min(dbSlots, 8));
    int t[15] = {
        envThreads("CPU_THREADS", 2, poolCeiling),
        envThreads("CRITICAL_THREADS", 3, poolCeiling),        envThreads("CALL_THREADS", 1, poolCeiling),
        envThreads("ADMIN_THREADS", 1, poolCeiling),
        envThreads("HEALTH_THREADS", 1, poolCeiling),
        envThreads("READ_THREADS", readDefault, poolCeiling),
        envThreads("CHAT_THREADS", 2, poolCeiling),
        envThreads("NOTIF_THREADS", 2, poolCeiling),
        envThreads("MEDIA_THREADS", 1, poolCeiling),
        envThreads("WEBHOOK_THREADS", 1, poolCeiling),
        envThreads("MODERATION_THREADS", 2, poolCeiling),
        envThreads("AI_THREADS", 2, poolCeiling),
        envThreads("AUTH_THREADS", 1, poolCeiling),
        envThreads("ANALYTICS_THREADS", 1, poolCeiling),
        envThreads("METRICS_THREADS", 1, poolCeiling),
    };
    // Pools whose tasks can block on an external provider (Groq moderation,
    // FCM fan-out, Agora, PayPal) must never run with a single thread: one slow
    // provider call would then stall that entire endpoint category, because the
    // caller waits on the provider result. This floor is enforced in code so a
    // too-small environment variable cannot reintroduce that failure mode.
    {
        constexpr int kProviderFloor = 2;
        // indices: 1 critical, 2 call, 6 chat, 8 media, 9 webhook, 10 moderation, 11 ai
        constexpr int kProviderPools[] = {1, 2, 6, 8, 9, 10, 11};
        for (const int idx : kProviderPools) {
            if (t[idx] < kProviderFloor) {
                LOG_WARN << "[WorkerPools] pool #" << idx << " configured with " << t[idx]
                         << " thread(s); raising to " << kProviderFloor
                         << " because its tasks block on external providers";
                t[idx] = kProviderFloor;
            }
        }
    }
    int total = 0;
    for (const int v : t) total += v;
    if (total > totalBudget) {
        LOG_WARN << "[WorkerPools] worker thread total " << total << " exceeds budget "
                  << totalBudget << " for " << hw << " cores - scaling all pools down proportionally";
        // Never crush a pool to a single thread: a 1-thread pool means one slow
        // blocking call (LLM, Redis, HTTP) stalls that whole endpoint category.
        constexpr int kMinPool = 2;
        int scaled = 0;
        for (int& v : t) { v = std::max(kMinPool, (v * totalBudget) / total); scaled += v; }
        total = scaled;
        LOG_WARN << "[WorkerPools] after downscale total = " << total
                 << " (floor " << kMinPool << " thread/pool)";
    }
    LOG_INFO << "[WorkerPools] total worker threads = " << total << " (hw_cores=" << hw
             << ", cgroup_quota=" << quota << ", effective_cores=" << effCores
             << ", per-pool ceiling=" << poolCeiling << ", budget=" << totalBudget << ")";
    LOG_INFO << "[WorkerPools] plan cpu=" << t[0] << " critical=" << t[1] << " call=" << t[2]
             << " admin=" << t[3] << " health=" << t[4] << " read=" << t[5] << " chat=" << t[6]
             << " notif=" << t[7] << " media=" << t[8] << " webhook=" << t[9]
             << " moderation=" << t[10] << " ai=" << t[11] << " auth=" << t[12]
             << " analytics=" << t[13] << " metrics=" << t[14]
             << " | fixed threads: drogon_io + heartbeat + metrics_collector + redis_subscriber";
    cpuPool().start(t[0], readCap("CPU_QUEUE_CAPACITY", 512, 16384));
    criticalPool().start(t[1], readCap("CRITICAL_QUEUE_CAPACITY", 512, 16384));
    callPool().start(t[2], readCap("CALL_QUEUE_CAPACITY", 128, 8192));
    adminPool().start(t[3], readCap("ADMIN_QUEUE_CAPACITY", 64, 4096));
    healthPool().start(t[4], readCap("HEALTH_QUEUE_CAPACITY", 32, 2048));
    readPool().start(t[5], readCap("READ_QUEUE_CAPACITY", 1024, 32768));
    chatPool().start(t[6], readCap("CHAT_QUEUE_CAPACITY", 1024, 16384));
    notificationPool().start(t[7], readCap("NOTIF_QUEUE_CAPACITY", 2048, 32768));
    mediaPool().start(t[8], readCap("MEDIA_QUEUE_CAPACITY", 128, 8192));
    webhookPool().start(t[9], readCap("WEBHOOK_QUEUE_CAPACITY", 1024, 8192));
    moderationPool().start(t[10], readCap("MODERATION_QUEUE_CAPACITY", 256, 8192));
    aiPool().start(t[11], readCap("AI_QUEUE_CAPACITY", 64, 8192));
    authPool().start(t[12], readCap("AUTH_QUEUE_CAPACITY", 128, 8192));
    analyticsPool().start(t[13], readCap("ANALYTICS_QUEUE_CAPACITY", 512, 16384));
    metricsPool().start(t[14], readCap("METRICS_QUEUE_CAPACITY", 1024, 8192));
}
void WorkerPools::stopAll() {
    // Use a shared base deadline for fast pools, but give auth/critical more time
    // because PBKDF2 password hashing takes 200ms+ per call.
    const auto base = std::chrono::steady_clock::now();
    // Fast I/O-bound pools: 1s each
    const auto fastDl    = base + std::chrono::milliseconds(1000);
    // CPU-bound or transactional pools: 2s
    const auto normalDl  = base + std::chrono::milliseconds(2000);
    // Auth pool does PBKDF2 (200ms+): needs longer drain
    const auto authDl    = base + std::chrono::milliseconds(4000);
    // Critical pool does DB transactions: 3s
    const auto criticalDl = base + std::chrono::milliseconds(3000);

    cpuPool().stop(normalDl);
    criticalPool().stop(criticalDl);
    callPool().stop(fastDl);
    adminPool().stop(fastDl);
    healthPool().stop(fastDl);
    readPool().stop(normalDl);
    chatPool().stop(fastDl);
    notificationPool().stop(fastDl);
    mediaPool().stop(normalDl);
    webhookPool().stop(fastDl);
    moderationPool().stop(normalDl);
    aiPool().stop(normalDl);
    authPool().stop(authDl);
    analyticsPool().stop(normalDl);
    metricsPool().stop(fastDl);
}
}
