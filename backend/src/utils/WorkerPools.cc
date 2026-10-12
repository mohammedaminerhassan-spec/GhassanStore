#include "WorkerPools.h"
#include <cstdlib>
#include <algorithm>
#include <iostream>

namespace utils {

AsyncWorker& WorkerPools::cpuPool() { static AsyncWorker cpuWorker; return cpuWorker; }
AsyncWorker& WorkerPools::criticalPool() { static AsyncWorker criticalWorker; return criticalWorker; }
AsyncWorker& WorkerPools::readPool() { static AsyncWorker readWorker; return readWorker; }
AsyncWorker& WorkerPools::chatPool() { static AsyncWorker chatWorker; return chatWorker; }
AsyncWorker& WorkerPools::notificationPool() { static AsyncWorker notificationWorker; return notificationWorker; }
AsyncWorker& WorkerPools::mediaPool() { static AsyncWorker mediaWorker; return mediaWorker; }
AsyncWorker& WorkerPools::webhookPool() { static AsyncWorker webhookWorker; return webhookWorker; }
AsyncWorker& WorkerPools::aiPool() { static AsyncWorker aiWorker; return aiWorker; }
AsyncWorker& WorkerPools::authPool() { static AsyncWorker authWorker; return authWorker; }
AsyncWorker& WorkerPools::analyticsPool() { static AsyncWorker analyticsWorker; return analyticsWorker; }

void WorkerPools::startAll() {
    int cpuThreads = 2, critThreads = 2, readThreads = 3, chatThreads = 2, notifThreads = 8, mediaThreads = 2, webhookThreads = 8, aiThreads = 8, authThreads = 4, analyticsThreads = 2;
    std::size_t cpuCapacity = 256, critCapacity = 1024, readCapacity = 2048, chatCapacity = 2048, notifCapacity = 2048, mediaCapacity = 256, webhookCapacity = 1024, aiCapacity = 256, authCapacity = 64, analyticsCapacity = 1000;

    if (const char* e = std::getenv("CPU_THREADS")) try{ cpuThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("CRITICAL_THREADS")) try{ critThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("READ_THREADS")) try{ readThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("CHAT_THREADS")) try{ chatThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("NOTIF_THREADS")) try{ notifThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("MEDIA_THREADS")) try{ mediaThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("WEBHOOK_THREADS")) try{ webhookThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("AI_THREADS")) try{ aiThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("AUTH_THREADS")) try{ authThreads=std::clamp(std::stoi(e),1,32);}catch(...){}
    if (const char* e = std::getenv("ANALYTICS_THREADS")) try{ analyticsThreads=std::clamp(std::stoi(e),1,32);}catch(...){}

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
    readCapacity = std::max<std::size_t>(1, readCap("READ_QUEUE_CAPACITY", readCapacity, 2048));
    chatCapacity = std::max<std::size_t>(1, readCap("CHAT_QUEUE_CAPACITY", chatCapacity, 2048));
    notifCapacity = std::max<std::size_t>(1, readCap("NOTIF_QUEUE_CAPACITY", notifCapacity, 2048));
    mediaCapacity = std::max<std::size_t>(1, readCap("MEDIA_QUEUE_CAPACITY", mediaCapacity, 256));
    webhookCapacity = std::max<std::size_t>(1, readCap("WEBHOOK_QUEUE_CAPACITY", webhookCapacity, 1024));
    aiCapacity = std::max<std::size_t>(1, readCap("AI_QUEUE_CAPACITY", aiCapacity, 128));
    authCapacity = std::max<std::size_t>(1, readCap("AUTH_QUEUE_CAPACITY", authCapacity, 256));
    analyticsCapacity = std::max<std::size_t>(1, readCap("ANALYTICS_QUEUE_CAPACITY", analyticsCapacity, 1000));

    cpuPool().start(cpuThreads, cpuCapacity);
    criticalPool().start(critThreads, critCapacity);
    readPool().start(readThreads, readCapacity);
    chatPool().start(chatThreads, chatCapacity);
    notificationPool().start(notifThreads, notifCapacity);
    mediaPool().start(mediaThreads, mediaCapacity);
    webhookPool().start(webhookThreads, webhookCapacity);
    aiPool().start(aiThreads, aiCapacity);
    authPool().start(authThreads, authCapacity);
    analyticsPool().start(analyticsThreads, analyticsCapacity);
}

void WorkerPools::stopAll() {
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(8);
    cpuPool().stop(deadline);
    criticalPool().stop(deadline);
    readPool().stop(deadline);
    chatPool().stop(deadline);
    notificationPool().stop(deadline);
    mediaPool().stop(deadline);
    webhookPool().stop(deadline);
    aiPool().stop(deadline);
    authPool().stop(deadline);
    analyticsPool().stop(deadline);
}

}
