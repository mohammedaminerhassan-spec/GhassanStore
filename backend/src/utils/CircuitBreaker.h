#pragma once
#include <atomic>
#include <chrono>
#include <mutex>

namespace utils {

class CircuitBreaker {
public:
    CircuitBreaker(int failThreshold = 5,
                   std::chrono::seconds openTimeout = std::chrono::seconds(30))
        : threshold_(failThreshold), timeout_(openTimeout) {}

    bool allow() {
        if (state_.load(std::memory_order_acquire) == State::Closed) return true;
        const auto now = std::chrono::steady_clock::now();
        std::lock_guard<std::mutex> lk(mtx_);
        if (state_.load(std::memory_order_relaxed) == State::Open) {
            if (now - openedAt_ < timeout_) return false;
            state_.store(State::HalfOpen, std::memory_order_release);
        }
        if (probeInFlight_ && now - probeStart_ < timeout_) return false;
        probeInFlight_ = true;
        probeStart_ = now;
        return true;
    }

    void onSuccess() {
        std::lock_guard<std::mutex> lk(mtx_);
        probeInFlight_ = false;
        if (state_.load(std::memory_order_relaxed) == State::Open) return;
        fails_.store(0, std::memory_order_release);
        state_.store(State::Closed, std::memory_order_release);
    }

    void onFailure() {
        std::lock_guard<std::mutex> lk(mtx_);
        probeInFlight_ = false;
        const int f = fails_.fetch_add(1, std::memory_order_acq_rel) + 1;
        const State s = state_.load(std::memory_order_relaxed);
        if (s == State::HalfOpen || (s == State::Closed && f >= threshold_)) {
            state_.store(State::Open, std::memory_order_release);
            openedAt_ = std::chrono::steady_clock::now();
        }
    }

private:
    enum class State { Closed, Open, HalfOpen };
    std::atomic<State> state_{State::Closed};
    std::atomic<int> fails_{0};
    int threshold_;
    std::chrono::seconds timeout_;
    std::chrono::steady_clock::time_point openedAt_{};
    std::mutex mtx_;
    bool probeInFlight_ = false;
    std::chrono::steady_clock::time_point probeStart_{};
};

}