#pragma once
#include "Globals.h"
#include "WorkerPools.h"
#include "../services/GroqService.h"
#include <trantor/utils/Logger.h>
#include <chrono>
#include <functional>
#include <future>
#include <memory>
namespace utils {
inline bool runOnModerationPool(std::function<void()> task, int waitSeconds) {
    if (!task) return false;
    auto finished = std::make_shared<std::promise<bool>>();
    std::future<bool> ready = finished->get_future();
    const bool queued = ::utils::WorkerPools::moderationPool().enqueue([task, finished]() {
        bool ok = true;
        try {
            task();
        } catch (const std::exception& e) {
            LOG_WARN << "moderation task failed: " << e.what();
            ok = false;
        } catch (...) {
            LOG_WARN << "moderation task failed: unknown exception";
            ok = false;
        }
        try { finished->set_value(ok); } catch (...) {}
    });
    if (!queued) {
        LOG_WARN << "moderation task rejected (moderationPool saturated)";
        return false;
    }
    if (ready.wait_for(std::chrono::seconds(waitSeconds)) != std::future_status::ready) {
        LOG_WARN << "moderation task exceeded " << waitSeconds << "s budget";
        return false;
    }
    return ready.get();
}
inline services::ModerationResult moderateOnPool(const std::string& title,
                                                 const std::string& category,
                                                 const std::string& description,
                                                 const std::string& language,
                                                 long providerTimeoutSeconds,
                                                 int waitSeconds) {
    if (!g_groq) {
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation provider unavailable";
        return out;
    }
    auto slot = std::make_shared<services::ModerationResult>();
    const bool done = runOnModerationPool(
        [title, category, description, language, providerTimeoutSeconds, slot]() {
            *slot = g_groq->moderate(title, category, description, language, providerTimeoutSeconds);
        },
        waitSeconds);
    if (done) return *slot;
    services::ModerationResult out;
    out.providerFailed = true;
    out.reason = "moderation pool unavailable or timed out";
    return out;
}

// FIX #1 -- non-blocking async moderation for callers that MUST NOT block their
// calling thread (e.g. chatPool handlers).
//
// The old pattern was:
//   chatPool lambda -> moderateOnPool -> wait_for(5s) -> chatPool thread blocked
//
// With this helper the pattern becomes:
//   chatPool lambda -> moderateOnPoolAsync(cb) -> returns immediately
//   moderationPool  -> does Groq call -> cb(result)  [on moderationPool thread]
//   cb enqueues next step back to chatPool (or criticalPool) as needed
//
// Usage: call from a chatPool lambda. In your callback, avoid calling back
// into chatPool synchronously to prevent priority inversion.
inline void moderateOnPoolAsync(
    const std::string& title,
    const std::string& category,
    const std::string& description,
    const std::string& language,
    long providerTimeoutSeconds,
    std::function<void(services::ModerationResult)> callback)
{
    if (!callback) return;
    // Retain the callback independently of the queued task. If enqueue rejects
    // under backpressure, we must still deliver a deterministic failure result.
    auto callbackPtr = std::make_shared<std::function<void(services::ModerationResult)>>(std::move(callback));
    if (!g_groq) {
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation provider unavailable";
        // g_groq == nullptr is a startup misconfiguration, not a runtime
        // latency concern -- deliver the result inline.
        try { (*callbackPtr)(std::move(out)); } catch (...) {}
        return;
    }
    bool queued = false;
    try {
        queued = ::utils::WorkerPools::moderationPool().enqueue(
        [title, category, description, language, providerTimeoutSeconds,
         callbackPtr]() mutable {
            services::ModerationResult result;
            try {
                result = g_groq->moderate(title, category, description, language,
                                          providerTimeoutSeconds);
            } catch (const std::exception& e) {
                LOG_WARN << "moderateOnPoolAsync task failed: " << e.what();
                result.providerFailed = true;
                result.reason = "moderation exception";
            } catch (...) {
                result.providerFailed = true;
                result.reason = "moderation unknown exception";
            }
            try { (*callbackPtr)(std::move(result)); } catch (...) {}
        });
    } catch (const std::exception& e) {
        LOG_WARN << "moderateOnPoolAsync enqueue failed: " << e.what();
    } catch (...) {
        LOG_WARN << "moderateOnPoolAsync enqueue failed: unknown exception";
    }
    if (!queued) {
        LOG_WARN << "moderateOnPoolAsync: moderationPool saturated, task dropped";
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation pool saturated";
        // The task was rejected, so handle the failure through the same callback
        // path used for provider failures. This also preserves moved state captured
        // by the callback and avoids a silent/dangling request under queue pressure.
        try { (*callbackPtr)(std::move(out)); } catch (...) {}
    }
}
}