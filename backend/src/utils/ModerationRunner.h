#pragma once
#include "Globals.h"
#include "Governor.h"
#include "WorkerPools.h"
#include "../services/AiService.h"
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
    if (!g_ai) {
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation provider unavailable";
        return out;
    }
    auto slot = std::make_shared<services::ModerationResult>();
    // Capture a shared_ptr copy so a shutdown/reset of g_ai between enqueue
    // and execution cannot null-deref on the moderation thread.
    auto ai = g_ai;
    const bool done = runOnModerationPool(
        [title, category, description, language, providerTimeoutSeconds, slot, ai]() {
            *slot = ai->moderate(title, category, description, language, providerTimeoutSeconds);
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
//   moderationPool  -> does AI call -> cb(result)  [on moderationPool thread]
//   cb enqueues next step back to chatPool (or criticalPool) as needed
//
// Usage: call from a chatPool lambda. In your callback, avoid calling back
// into chatPool synchronously to prevent priority inversion.
//
// Contract: when a valid callback is supplied it is invoked EXACTLY ONCE --
// on the moderationPool thread normally, or inline on the calling thread
// when g_ai is null or the pool is saturated (with providerFailed=true).
// Callers must NOT also handle saturation themselves: doing so invoked the
// callback twice (double HTTP responses / duplicate persisted rows).
// Returns false only when no callback was supplied.
inline bool moderateOnPoolAsync(
    const std::string& title,
    const std::string& category,
    const std::string& description,
    const std::string& language,
    long providerTimeoutSeconds,
    std::function<void(services::ModerationResult)> callback)
{
    if (!callback) return false;
    if (!g_ai) {
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation provider unavailable";
        // g_ai == nullptr is a startup misconfiguration, not a runtime
        // latency concern -- deliver the result inline.
        try { callback(std::move(out)); } catch (...) {}
        return true;
    }
    auto cbPtr = std::make_shared<std::function<void(services::ModerationResult)>>(std::move(callback));
    auto ai = g_ai;
    // Governor Heavy admission for the provider wait (shard B disposition):
    // without it this enqueue bypassed admission control entirely (bounded
    // only by the moderation pool queue). Refusal delivers the same
    // providerFailed callback inline, exactly once, like saturation below.
    auto ticket = std::make_shared<Governor::Ticket>(Governor::Class::Heavy);
    if (!ticket->admitted()) {
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation governor saturated";
        try { if (*cbPtr) (*cbPtr)(std::move(out)); } catch (...) {}
        return true;
    }
    const bool queued = ::utils::WorkerPools::moderationPool().enqueue(
        [title, category, description, language, providerTimeoutSeconds, cbPtr, ai, ticket]() mutable {
            services::ModerationResult result;
            try {
                result = ai->moderate(title, category, description, language,
                                          providerTimeoutSeconds);
            } catch (const std::exception& e) {
                LOG_WARN << "moderateOnPoolAsync task failed: " << e.what();
                result.providerFailed = true;
                result.reason = "moderation exception";
            } catch (...) {
                result.providerFailed = true;
                result.reason = "moderation unknown exception";
            }
            try { if (*cbPtr) (*cbPtr)(std::move(result)); } catch (...) {}
        });
    if (!queued) {
        LOG_WARN << "moderateOnPoolAsync: moderationPool saturated, task dropped";
        services::ModerationResult out;
        out.providerFailed = true;
        out.reason = "moderation pool saturated";
        try { if (*cbPtr) (*cbPtr)(std::move(out)); } catch (...) {}
        // Callback already delivered exactly once (above); report handled,
        // like the g_ai-null path, so callers do not answer a second time.
        return true;
    }
    return true;
}
}