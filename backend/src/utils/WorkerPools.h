#pragma once
#include "AsyncWorker.h"
#include <string>
namespace utils {
class WorkerPools {
public:
    static AsyncWorker& cpuPool();
    static AsyncWorker& criticalPool();
    static AsyncWorker& callPool();
    static AsyncWorker& adminPool();
    static AsyncWorker& healthPool();
    static AsyncWorker& readPool();
    static AsyncWorker& chatPool();
    static AsyncWorker& notificationPool();
    static AsyncWorker& mediaPool();
    static AsyncWorker& verifyPool();
    static AsyncWorker& webhookPool();
    static AsyncWorker& moderationPool();
    static AsyncWorker& aiPool();
    static AsyncWorker& authPool();
    static AsyncWorker& analyticsPool();
    static AsyncWorker& metricsPool();
    static void startAll();
    static void stopAll();
};
// Effective CPU quota (cores) from cgroup v2/v1, 0 = unlimited/unknown.
// Shared with HttpClient sizing (M-8) so loop/pool budgets derive from one
// quota reader instead of hardware_concurrency.
double cgroupCpuQuota();
}