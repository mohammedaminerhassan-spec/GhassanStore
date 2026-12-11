#pragma once
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <functional>
#include <memory>
#include <mutex>
#include <queue>
#include <thread>
#include <vector>
namespace utils {
class AsyncWorker {
public:
    void start(std::size_t nThreads = 2, std::size_t capacity = 2048);
    void stop();
    void stop(std::chrono::steady_clock::time_point deadline);
    bool enqueue(std::function<void()> task);
    std::size_t queueSize() const;
    std::size_t capacity() const;
    // running() deleted (dead symbol, zero callers). Dropped-task metric:
    // tasks discarded at shutdown deadlines (never enqueued rejects are
    // logged sampled in enqueue(), not counted here).
    unsigned long long droppedTasks() const { return dropped_.load(std::memory_order_relaxed); }
    AsyncWorker() = default;
    ~AsyncWorker() { stop(); }
private:
    AsyncWorker(const AsyncWorker&) = delete;
    AsyncWorker& operator=(const AsyncWorker&) = delete;
    bool pushLocked(std::function<void()> task);
    struct State {
        std::mutex mtx;
        std::condition_variable cv;
        std::queue<std::function<void()>> q;
        std::atomic<bool> running{false};
        std::atomic<std::size_t> active{0};
        std::atomic<unsigned long long> taskFailures{0};
    };
    std::atomic<unsigned long long> dropped_{0};
    std::shared_ptr<State> state_;
    std::vector<std::thread> workers_;
    std::atomic<std::size_t> capacity_{2048};
    // Serializes start()/stop() against each other (concurrent lifecycle
    // calls otherwise race state_ creation and the workers_ vector).
    std::mutex lifecycleMtx_;
};
}
