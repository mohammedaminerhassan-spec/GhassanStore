#include "WorkerPools.h"
#include <cstdlib>
#include <algorithm>
#include <iostream>

namespace utils {

// P1-10 FIX: Meyers singleton (function-local static) بدل global static — يمنع SIOF
// يُبنى عند أول استخدام (بعد بدء main) وليس قبل startAll()
AsyncWorker& WorkerPools::cpuPool() { static AsyncWorker cpuWorker; return cpuWorker; }
AsyncWorker& WorkerPools::criticalPool() { static AsyncWorker criticalWorker; return criticalWorker; }
AsyncWorker& WorkerPools::notificationPool() { static AsyncWorker notificationWorker; return notificationWorker; }
AsyncWorker& WorkerPools::mediaPool() { static AsyncWorker mediaWorker; return mediaWorker; }
AsyncWorker& WorkerPools::webhookPool() { static AsyncWorker webhookWorker; return webhookWorker; }
AsyncWorker& WorkerPools::aiPool() { static AsyncWorker aiWorker; return aiWorker; }
AsyncWorker& WorkerPools::analyticsPool() { static AsyncWorker analyticsWorker; return analyticsWorker; }

void WorkerPools::startAll() {
    // P1-1 FIX: الافتراضي 4 لـ cpu/critical (كان 2 — يختنق مع PBKDF2 600k ~150ms)
    // Keep defaults conservative for the user's local test server. Every pool is
    // independently bounded so a slow workload cannot consume all worker threads
    // needed by unrelated features. Values remain configurable through env vars.
    int cpuThreads = 4, critThreads = 4, notifThreads = 2, mediaThreads = 2, webhookThreads = 2, aiThreads = 2, analyticsThreads = 1;
    std::size_t cpuCapacity = 500, critCapacity = 5000, notifCapacity = 5000, mediaCapacity = 100, webhookCapacity = 500, aiCapacity = 200, analyticsCapacity = 1000;
    // P0 FIX: clamp threads 1..32 (env misconfig could spawn 1000s of threads / OOM).
    if (const char* e = std::getenv("CPU_THREADS")) try{ cpuThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("CRITICAL_THREADS")) try{ critThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("NOTIF_THREADS")) try{ notifThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("MEDIA_THREADS")) try{ mediaThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("WEBHOOK_THREADS")) try{ webhookThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("AI_THREADS")) try{ aiThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("ANALYTICS_THREADS")) try{ analyticsThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    // P1.16 FIX: hard ceiling per queue (prevents env misconfig RAM bomb).
    // Root-cause fix: log when an operator-provided value is clamped so the
    // effective capacity never silently differs from docker-compose docs.
    auto readCap = [](const char* name, std::size_t fallback, std::size_t ceiling) {
        if (const char* e = std::getenv(name)) {
            try {
                auto v = static_cast<std::size_t>(std::stoull(e));
                if (v > ceiling) std::cerr << "[WorkerPools] " << name << "=" << v << " exceeds ceiling " << ceiling << " — clamped" << std::endl;
                return std::min(v, ceiling);
            } catch (...) {}
        }
        return std::min(fallback, ceiling);
    };
    cpuCapacity = std::max<std::size_t>(1, readCap("CPU_QUEUE_CAPACITY", cpuCapacity, 512));
    critCapacity = std::max<std::size_t>(1, readCap("CRITICAL_QUEUE_CAPACITY", critCapacity, 1024));
    notifCapacity = std::max<std::size_t>(1, readCap("NOTIF_QUEUE_CAPACITY", notifCapacity, 2048));
    mediaCapacity = std::max<std::size_t>(1, readCap("MEDIA_QUEUE_CAPACITY", mediaCapacity, 256));
    webhookCapacity = std::max<std::size_t>(1, readCap("WEBHOOK_QUEUE_CAPACITY", webhookCapacity, 1024));
    aiCapacity = std::max<std::size_t>(1, readCap("AI_QUEUE_CAPACITY", aiCapacity, 128));
    analyticsCapacity = std::max<std::size_t>(1, readCap("ANALYTICS_QUEUE_CAPACITY", analyticsCapacity, 1000));

    cpuPool().start(cpuThreads, cpuCapacity);
    criticalPool().start(critThreads, critCapacity);
    notificationPool().start(notifThreads, notifCapacity);
    mediaPool().start(mediaThreads, mediaCapacity);
    webhookPool().start(webhookThreads, webhookCapacity);
    aiPool().start(aiThreads, aiCapacity);
    analyticsPool().start(analyticsThreads, analyticsCapacity);
}

void WorkerPools::stopAll() {
    cpuPool().stop();
    criticalPool().stop();
    notificationPool().stop();
    mediaPool().stop();
    webhookPool().stop();
    aiPool().stop();
    analyticsPool().stop();
}

} // namespace utils
