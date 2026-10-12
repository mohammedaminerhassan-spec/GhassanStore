#include "AsyncWorker.h"
#include <drogon/drogon.h>
#include <chrono>
#include <thread>

namespace utils {

AsyncWorker& AsyncWorker::instance() {
    static AsyncWorker worker;
    return worker;
}

void AsyncWorker::start(std::size_t nThreads, std::size_t capacity) {
    bool expected = false;
    if (!running_.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) return;

    capacity_.store(capacity == 0 ? 1 : capacity, std::memory_order_release);
    workers_.reserve(nThreads);
    for (std::size_t i = 0; i < nThreads; ++i) {
        workers_.emplace_back([this] {
            for (;;) {
                std::function<void()> task;
                {
                    std::unique_lock<std::mutex> lk(mtx_);
                    cv_.wait(lk, [this] { return !q_.empty() || !running_.load(std::memory_order_acquire); });
                    if (q_.empty() && !running_.load(std::memory_order_acquire)) return;
                    if (q_.empty()) continue;
                    task = std::move(q_.front());
                    q_.pop();
                    active_.fetch_add(1, std::memory_order_acq_rel);
                }
                try {
                    task();
                } catch (const std::exception& e) {
                    LOG_ERROR << "AsyncWorker task failed: " << e.what();
                } catch (...) {
                    LOG_ERROR << "AsyncWorker task failed: unknown exception";
                }
                active_.fetch_sub(1, std::memory_order_acq_rel);
            }
        });
    }
}

void AsyncWorker::stop() {
    stop(std::chrono::steady_clock::now() + std::chrono::seconds(5));
}

void AsyncWorker::stop(std::chrono::steady_clock::time_point deadline) {
    bool wasRunning = running_.exchange(false, std::memory_order_acq_rel);
    if (!wasRunning && workers_.empty()) return;

    std::queue<std::function<void()>> remaining;
    {
        std::lock_guard<std::mutex> lk(mtx_);
        remaining.swap(q_);
    }
    cv_.notify_all();

    while (active_.load(std::memory_order_acquire) > 0) {
        if (std::chrono::steady_clock::now() >= deadline) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    const bool activeStuck = active_.load(std::memory_order_acquire) > 0;
    if (activeStuck) {
        LOG_ERROR << "AsyncWorker shutdown: " << active_.load() << " active task(s) exceeded 5s; detaching to avoid blocking SIGTERM";
        for (auto& t : workers_) {
            if (t.joinable()) {
                t.detach();
            }
        }
        workers_.clear();
        if (!remaining.empty()) {
            LOG_ERROR << "AsyncWorker shutdown: dropping " << remaining.size() << " queued tasks (active stuck)";
        }
        return;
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
    if (!running_.load(std::memory_order_acquire) || q_.size() >= capacity_.load(std::memory_order_acquire)) return false;
    q_.push(std::move(task));
    cv_.notify_one();
    return true;
}

bool AsyncWorker::enqueue(std::function<void()> task) {
    if (!task) return false;
    std::lock_guard<std::mutex> lk(mtx_);
    const bool accepted = pushLocked(std::move(task));
    if (!accepted) {
        LOG_WARN << "AsyncWorker saturated: rejecting task instead of silently dropping queued work";
    }
    return accepted;
}

std::size_t AsyncWorker::queueSize() const {
    std::lock_guard<std::mutex> lk(mtx_);
    return q_.size();
}

std::size_t AsyncWorker::capacity() const { return capacity_.load(std::memory_order_acquire); }

}
