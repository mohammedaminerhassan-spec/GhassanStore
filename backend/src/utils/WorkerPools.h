#pragma once
#include "AsyncWorker.h"
#include <string>

namespace utils {

class WorkerPools {
public:
    static AsyncWorker& cpuPool();
    static AsyncWorker& criticalPool();
    static AsyncWorker& readPool();
    static AsyncWorker& chatPool();
    static AsyncWorker& notificationPool();
    static AsyncWorker& mediaPool();
    static AsyncWorker& webhookPool();
    static AsyncWorker& aiPool();
    static AsyncWorker& authPool();
    static AsyncWorker& analyticsPool();
    static void startAll();
    static void stopAll();
};

}
