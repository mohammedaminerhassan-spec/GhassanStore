#pragma once
#include "AsyncWorker.h"
#include <string>

/**
 * Segregated worker pools — per spec B.2
 * 5 pools with typed backpressure, zero silent drop for critical
 */
namespace utils {

class WorkerPools {
public:
    static AsyncWorker& cpuPool();          // PBKDF2/Argon2 — 2 threads, bounded 1000, 429 on full
    static AsyncWorker& criticalPool();     // DB transactional — 4 threads, bounded 5000, NEVER drop (503)
    static AsyncWorker& notificationPool(); // FCM — 4 threads, backoff retry
    static AsyncWorker& mediaPool();        // Media uploads & processing — isolated from critical DB transactions
    static AsyncWorker& webhookPool();      // PayPal & external webhooks
    static AsyncWorker& aiPool();           // Gemini/Groq — 2 threads, timeouts
    static AsyncWorker& analyticsPool();    // counters — 2 threads, coalesce
    static void startAll();
    static void stopAll();
};

} // namespace utils
