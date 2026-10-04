#include "AsyncWorker.h"
#include <drogon/drogon.h>
#include <chrono>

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
                }
                try {
                    task();
                } catch (const std::exception& e) {
                    LOG_ERROR << "AsyncWorker task failed: " << e.what();
                } catch (...) {
                    LOG_ERROR << "AsyncWorker task failed: unknown exception";
                }
            }
        });
    }
}

void AsyncWorker::stop() {
    bool wasRunning = running_.exchange(false, std::memory_order_acq_rel);
    if (!wasRunning && workers_.empty()) return;

    cv_.notify_all();
    for (auto& t : workers_) {
        if (t.joinable()) t.join();
    }
    workers_.clear();

    std::queue<std::function<void()>> remaining;
    {
        std::lock_guard<std::mutex> lk(mtx_);
        remaining.swap(q_);
    }

    if (!remaining.empty()) {
        LOG_WARN << "AsyncWorker draining " << remaining.size() << " queued tasks synchronously on shutdown";
    }

    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(5);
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
