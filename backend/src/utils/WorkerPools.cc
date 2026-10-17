#include "WorkerPools.h"
#include <cstdlib>
#include <algorithm>
#include <iostream>
#include <thread>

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
AsyncWorker& WorkerPools::aiPool() { static AsyncWorker aiWorker; return aiWorker; }
AsyncWorker& WorkerPools::providerPool() { static AsyncWorker providerWorker; return providerWorker; }
AsyncWorker& WorkerPools::authPool() { static AsyncWorker authWorker; return authWorker; }
AsyncWorker& WorkerPools::analyticsPool() { static AsyncWorker analyticsWorker; return analyticsWorker; }
AsyncWorker& WorkerPools::metricsPool() { static AsyncWorker metricsWorker; return metricsWorker; }

namespace {
int envThreads(const char* name, int fallback, int ceiling) {
    if (const char* e = std::getenv(name)) {
        try {
            const int v = std::stoi(e);
            if (v > ceiling) {
                std::cerr << "[WorkerPools] " << name << "=" << v << " clamped to " << ceiling << std::endl;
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
            if (v > ceiling) std::cerr << "[WorkerPools] " << name << "=" << v << " exceeds ceiling " << ceiling << " — clamped" << std::endl;
            return std::max<std::size_t>(1, std::min(v, ceiling));
        } catch (...) {}
    }
    return std::min(fallback, ceiling);
}
}

void WorkerPools::startAll() {
    unsigned hw = std::thread::hardware_concurrency();
    if (hw == 0) hw = 4;
    if (hw > 16) hw = 16;

    // A pool parks its thread for the whole duration of a remote call, so its
    // size is the in-flight capacity of that work class. Two ceilings apply: per
    // pool (a typo must not spawn hundreds of threads) and a total budget (15
    // pools times generous per-pool values oversubscribe the box and cost ~15x
    // the RSS). Past the budget the pools scale down proportionally so the
    // configured ratios survive.
    const int poolCeiling = std::max(2, static_cast<int>(hw) * 4);
    const int totalBudget = std::max(30, static_cast<int>(hw) * 12);

    int t[15] = {
        envThreads("CPU_THREADS", 2, poolCeiling),
        envThreads("CRITICAL_THREADS", 2, poolCeiling),
        envThreads("CALL_THREADS", 2, poolCeiling),
        envThreads("ADMIN_THREADS", 1, poolCeiling),
        envThreads("HEALTH_THREADS", 1, poolCeiling),
        envThreads("READ_THREADS", 3, poolCeiling),
        envThreads("CHAT_THREADS", 4, poolCeiling),
        envThreads("NOTIF_THREADS", 4, poolCeiling),
        envThreads("MEDIA_THREADS", 2, poolCeiling),
        envThreads("WEBHOOK_THREADS", 2, poolCeiling),
        envThreads("AI_THREADS", 3, poolCeiling),
        envThreads("PROVIDER_THREADS", 2, poolCeiling),
        envThreads("AUTH_THREADS", 3, poolCeiling),
        envThreads("ANALYTICS_THREADS", 2, poolCeiling),
        envThreads("METRICS_THREADS", 1, poolCeiling),
    };

    int total = 0;
    for (const int v : t) total += v;
    if (total > totalBudget) {
        std::cerr << "[WorkerPools] worker thread total " << total << " exceeds budget "
                  << totalBudget << " for " << hw << " cores - scaling all pools down proportionally"
                  << std::endl;
        int scaled = 0;
        for (int& v : t) { v = std::max(1, (v * totalBudget) / total); scaled += v; }
        total = scaled;
    }
    std::cerr << "[WorkerPools] total worker threads = " << total << " (cores=" << hw
              << ", per-pool ceiling=" << poolCeiling << ", budget=" << totalBudget << ")" << std::endl;

    cpuPool().start(t[0], readCap("CPU_QUEUE_CAPACITY", 512, 16384));
    criticalPool().start(t[1], readCap("CRITICAL_QUEUE_CAPACITY", 1024, 16384));
    callPool().start(t[2], readCap("CALL_QUEUE_CAPACITY", 256, 8192));
    adminPool().start(t[3], readCap("ADMIN_QUEUE_CAPACITY", 64, 4096));
    healthPool().start(t[4], readCap("HEALTH_QUEUE_CAPACITY", 64, 2048));
    readPool().start(t[5], readCap("READ_QUEUE_CAPACITY", 2048, 32768));
    chatPool().start(t[6], readCap("CHAT_QUEUE_CAPACITY", 2048, 16384));
    notificationPool().start(t[7], readCap("NOTIF_QUEUE_CAPACITY", 4096, 32768));
    mediaPool().start(t[8], readCap("MEDIA_QUEUE_CAPACITY", 256, 8192));
    webhookPool().start(t[9], readCap("WEBHOOK_QUEUE_CAPACITY", 1024, 8192));
    aiPool().start(t[10], readCap("AI_QUEUE_CAPACITY", 128, 8192));
    providerPool().start(t[11], readCap("PROVIDER_QUEUE_CAPACITY", 64, 4096));
    authPool().start(t[12], readCap("AUTH_QUEUE_CAPACITY", 256, 8192));
    analyticsPool().start(t[13], readCap("ANALYTICS_QUEUE_CAPACITY", 1000, 16384));
    metricsPool().start(t[14], readCap("METRICS_QUEUE_CAPACITY", 2048, 8192));
}

void WorkerPools::stopAll() {
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(8);
    cpuPool().stop(deadline);
    criticalPool().stop(deadline);
    callPool().stop(deadline);
    adminPool().stop(deadline);
    healthPool().stop(deadline);
    readPool().stop(deadline);
    chatPool().stop(deadline);
    notificationPool().stop(deadline);
    mediaPool().stop(deadline);
    webhookPool().stop(deadline);
    aiPool().stop(deadline);
    providerPool().stop(deadline);
    authPool().stop(deadline);
    analyticsPool().stop(deadline);
    metricsPool().stop(deadline);
}

}