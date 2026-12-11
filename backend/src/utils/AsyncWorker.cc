#include "AsyncWorker.h"
#include "Config.h"  // strictEnvInt for drain seconds
#include <drogon/drogon.h>
#include <chrono>
#include <cstdlib>
#include <thread>
namespace utils {
void AsyncWorker::start(std::size_t nThreads, std::size_t capacity) {
    std::lock_guard<std::mutex> lifecycle(lifecycleMtx_);
    if (nThreads == 0) nThreads = 1;
    if (!state_) state_ = std::make_shared<State>();
    bool expected = false;
    if (!state_->running.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) return;
    capacity_.store(capacity == 0 ? 1 : capacity, std::memory_order_release);
    auto s = state_;
    try {
    workers_.reserve(nThreads);
    for (std::size_t i = 0; i < nThreads; ++i) {
        workers_.emplace_back([s] {
            for (;;) {
                std::function<void()> task;
                {
                    std::unique_lock<std::mutex> lk(s->mtx);
                    s->cv.wait(lk, [s] { return !s->q.empty() || !s->running.load(std::memory_order_acquire); });
                    if (s->q.empty() && !s->running.load(std::memory_order_acquire)) return;
                    if (s->q.empty()) continue;
                    task = std::move(s->q.front());
                    s->q.pop();
                    s->active.fetch_add(1, std::memory_order_acq_rel);
                }
                try {
                    task();
                } catch (const std::exception& e) {
                    // Sampled failure logging: a systematically failing task
                    // must not flood the log (and stall workers on I/O).
                    const auto n = s->taskFailures.fetch_add(1, std::memory_order_relaxed) + 1;
                    if (n == 1 || n % 1000 == 0)
                        LOG_ERROR << "AsyncWorker task failed (#" << n << "): " << e.what();
                } catch (...) {
                    const auto n = s->taskFailures.fetch_add(1, std::memory_order_relaxed) + 1;
                    if (n == 1 || n % 1000 == 0)
                        LOG_ERROR << "AsyncWorker task failed (#" << n << "): unknown exception";
                }
                s->active.fetch_sub(1, std::memory_order_acq_rel);
            }
        });
    }
    } catch (...) {
        // Roll back a partially-started pool instead of leaving
        // running=true with a subset of workers.
        s->running.store(false, std::memory_order_release);
        s->cv.notify_all();
        for (auto& t : workers_) {
            if (t.joinable()) t.join();
        }
        workers_.clear();
        throw;
    }
}
void AsyncWorker::stop() {
    const int seconds = static_cast<int>(strictEnvInt("SHUTDOWN_DRAIN_SECONDS", 5, 1, 120));
    stop(std::chrono::steady_clock::now() + std::chrono::seconds(seconds));
}
void AsyncWorker::stop(std::chrono::steady_clock::time_point deadline) {
    std::lock_guard<std::mutex> lifecycle(lifecycleMtx_);
    if (!state_) return;
    bool wasRunning = state_->running.exchange(false, std::memory_order_acq_rel);
    if (!wasRunning && workers_.empty()) return;
    std::queue<std::function<void()>> remaining;
    {
        std::lock_guard<std::mutex> lk(state_->mtx);
        remaining.swap(state_->q);
    }
    state_->cv.notify_all();
    while (state_->active.load(std::memory_order_acquire) > 0) {
        if (std::chrono::steady_clock::now() >= deadline) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    const bool activeStuck = state_->active.load(std::memory_order_acquire) > 0;
    if (activeStuck) {
        // H-9: never detach normally. A detached thread keeps running user
        // code (DB transactions, HTTP callbacks) against a process that is
        // tearing down its pools/connections. Join to the deadline (done
        // above); past it, log and _Exit: shutdown is terminal anyway, and
        // an immediate exit is safer than detached threads racing statics.
        dropped_.fetch_add(remaining.size(), std::memory_order_relaxed);
        LOG_ERROR << "AsyncWorker shutdown: " << state_->active.load()
                  << " active task(s) exceeded drain deadline, dropping "
                  << remaining.size() << " queued task(s); exiting process";
        std::_Exit(1);
    }
    for (auto& t : workers_) {
        if (t.joinable()) t.join();
    }
    workers_.clear();
    if (!remaining.empty()) {
        LOG_WARN << "AsyncWorker draining " << remaining.size() << " queued tasks synchronously on shutdown";
    }
    size_t executed = 0;
    while (!remaining.empty()) {
        if (std::chrono::steady_clock::now() >= deadline) {
            dropped_.fetch_add(remaining.size(), std::memory_order_relaxed);
            LOG_ERROR << "AsyncWorker shutdown deadline exceeded, dropping "
                      << remaining.size() << " tasks (" << executed << " drained)";
            break;
        }
        auto task = std::move(remaining.front());
        remaining.pop();
        try { task(); ++executed; } catch (const std::exception& e) { LOG_ERROR << "AsyncWorker drain task failed: " << e.what(); } catch (...) { LOG_ERROR << "AsyncWorker drain task failed: unknown"; }
    }
}
bool AsyncWorker::pushLocked(std::function<void()> task) {
    if (!state_ || !state_->running.load(std::memory_order_acquire) || state_->q.size() >= capacity_.load(std::memory_order_acquire)) return false;
    state_->q.push(std::move(task));
    state_->cv.notify_one();
    return true;
}
bool AsyncWorker::enqueue(std::function<void()> task) {
    if (!task) return false;
    if (!state_) return false;
    // NOTE: do NOT read state_->q.size() here without the lock — that was a TOCTOU race.
    // All capacity enforcement is done atomically inside pushLocked() under the mutex.
    std::lock_guard<std::mutex> lk(state_->mtx);
    const bool accepted = pushLocked(std::move(task));
    if (!accepted) {
        // Sampled: a per-task WARN here floods logs exactly during saturation.
        static std::atomic<unsigned long long> rejects{0};
        if ((rejects.fetch_add(1, std::memory_order_relaxed) % 1000) == 0) {
            LOG_WARN << "AsyncWorker saturated: rejecting task instead of silently dropping queued work";
        }
    }
    return accepted;
}
std::size_t AsyncWorker::queueSize() const {
    if (!state_) return 0;
    std::lock_guard<std::mutex> lk(state_->mtx);
    return state_->q.size();
}
std::size_t AsyncWorker::capacity() const { return capacity_.load(std::memory_order_acquire); }
}
