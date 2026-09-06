#pragma once
#include <condition_variable>
#include <cstddef>
#include <functional>
#include <mutex>
#include <queue>
#include <thread>
#include <vector>
#include <atomic>

namespace utils {

/**
 * Bounded background executor.
 *
 * Design rules:
 * - Never silently drops work.
 * - enqueue() is non-blocking and returns false when saturated.
 * - There is deliberately NO blocking submit: a blocking wait on a bounded
 *   pool deadlocks when the waiter is a pool worker itself or a Drogon
 *   reactor thread, and an unbounded wait stalls shutdown. Callers must use
 *   tryEnqueue/enqueue and translate saturation into 429/503.
 * - The queue is drained during graceful shutdown before worker threads exit.
 *
 * IMPORTANT: request handlers should use tryEnqueue/WorkerPools and translate
 * saturation into an explicit 429/503 response rather than blocking a reactor.
 */
class AsyncWorker {
public:
    static AsyncWorker& instance();

    void start(std::size_t nThreads = 2, std::size_t capacity = 2048);
    void stop();

    // Fast, non-blocking submission. Returns false when the bounded queue is full.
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
    // P1: atomic — start() writes once while capacity() reads lock-free from
    // health/metrics threads; plain size_t was a data race.
    std::atomic<std::size_t> capacity_{2048};
};

} // namespace utils
