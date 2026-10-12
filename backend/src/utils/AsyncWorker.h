#pragma once
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <functional>
#include <mutex>
#include <queue>
#include <thread>
#include <vector>

namespace utils {

class AsyncWorker {
public:
    static AsyncWorker& instance();

    void start(std::size_t nThreads = 2, std::size_t capacity = 2048);
    void stop();
    void stop(std::chrono::steady_clock::time_point deadline);

    bool enqueue(std::function<void()> task);

    std::size_t queueSize() const;
    std::size_t capacity() const;
    bool running() const { return running_.load(std::memory_order_acquire); }

    AsyncWorker() = default;
    ~AsyncWorker() { stop(); }

private:
    AsyncWorker(const AsyncWorker&) = delete;
    AsyncWorker& operator=(const AsyncWorker&) = delete;

    bool pushLocked(std::function<void()> task);

    std::vector<std::thread> workers_;
    std::queue<std::function<void()>> q_;
    mutable std::mutex mtx_;
    std::condition_variable cv_;
    std::atomic<bool> running_{false};
    std::atomic<std::size_t> active_{0};

    std::atomic<std::size_t> capacity_{2048};
};

}
