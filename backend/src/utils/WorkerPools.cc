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
int envThreads(const char* name, int fallback) {
    if (const char* e = std::getenv(name)) {
        try { return std::clamp(std::stoi(e), 1, 64); } catch (...) {}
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

    // Tuned for Oracle Cloud Free Tier (4 vCPUs / 12 GB RAM)
    // Avoids heavy thread oversubscription: ~31 worker threads total instead of ~60.
    const int cpuThreads = envThreads("CPU_THREADS", 2);
    const int critThreads = envThreads("CRITICAL_THREADS", 2);
    const int callThreads = envThreads("CALL_THREADS", 2);
    const int adminThreads = envThreads("ADMIN_THREADS", 1);
    const int healthThreads = envThreads("HEALTH_THREADS", 1);
    const int readThreads = envThreads("READ_THREADS", 3);
    const int chatThreads = envThreads("CHAT_THREADS", 4);      // Raised: 3-4 SQL syncs per msg
    const int notifThreads = envThreads("NOTIF_THREADS", 4);
    const int mediaThreads = envThreads("MEDIA_THREADS", 2);
    const int webhookThreads = envThreads("WEBHOOK_THREADS", 2);
    const int aiThreads = envThreads("AI_THREADS", 3);          // Raised: Groq latency blocks
    const int providerThreads = envThreads("PROVIDER_THREADS", 2);
    const int authThreads = envThreads("AUTH_THREADS", 3);
    const int analyticsThreads = envThreads("ANALYTICS_THREADS", 2);
    const int metricsThreads = envThreads("METRICS_THREADS", 1);

    cpuPool().start(cpuThreads, readCap("CPU_QUEUE_CAPACITY", 512, 1024));
    criticalPool().start(critThreads, readCap("CRITICAL_QUEUE_CAPACITY", 1024, 2048));
    callPool().start(callThreads, readCap("CALL_QUEUE_CAPACITY", 256, 1024));
    adminPool().start(adminThreads, readCap("ADMIN_QUEUE_CAPACITY", 64, 256));
    healthPool().start(healthThreads, readCap("HEALTH_QUEUE_CAPACITY", 64, 256));
    readPool().start(readThreads, readCap("READ_QUEUE_CAPACITY", 2048, 4096));
    chatPool().start(chatThreads, readCap("CHAT_QUEUE_CAPACITY", 2048, 4096));
    notificationPool().start(notifThreads, readCap("NOTIF_QUEUE_CAPACITY", 4096, 8192));
    mediaPool().start(mediaThreads, readCap("MEDIA_QUEUE_CAPACITY", 256, 512));
    webhookPool().start(webhookThreads, readCap("WEBHOOK_QUEUE_CAPACITY", 1024, 2048));
    aiPool().start(aiThreads, readCap("AI_QUEUE_CAPACITY", 128, 512));
    providerPool().start(providerThreads, readCap("PROVIDER_QUEUE_CAPACITY", 64, 256));
    authPool().start(authThreads, readCap("AUTH_QUEUE_CAPACITY", 256, 512));
    analyticsPool().start(analyticsThreads, readCap("ANALYTICS_QUEUE_CAPACITY", 1000, 2048));
    metricsPool().start(metricsThreads, readCap("METRICS_QUEUE_CAPACITY", 2048, 4096));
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