#pragma once
#include <thread>
#include <mutex>
#include <condition_variable>
#include <queue>
#include <functional>
#include <vector>
#include <atomic>

/**
 * AsyncWorker — خفيف جدا على RAM/CPU، queue pointer-safe.
 * يستخدم ل FCM / Gemini / Groq حتى لا يبلوك Drogon event-loop.
 * 2-4 threads فقط، كل task هو shared_ptr<function>.
 * عند 100K مستخدم: الطلب يرجع فورا (10ms) والـ push/AI يكمل في background.
 */
namespace utils {

class AsyncWorker {
public:
    static AsyncWorker& instance();
    void start(size_t nThreads = 2);
    void stop();
    void enqueue(std::function<void()> task);
    size_t queueSize() const;
private:
    AsyncWorker() = default;
    ~AsyncWorker(){ stop(); }
    std::vector<std::thread> workers_;
    std::queue<std::function<void()>> q_;
    mutable std::mutex mtx_;
    std::condition_variable cv_;
    std::atomic<bool> running_{false};
};

} // namespace utils
