#pragma once
#include <atomic>
#include <chrono>
#include <mutex>
namespace utils {
class CircuitBreaker {
public:
    CircuitBreaker(int failThreshold = 5,
                   std::chrono::seconds openTimeout = std::chrono::seconds(30))
        : threshold_(failThreshold < 1 ? 1 : failThreshold),
          timeout_(openTimeout.count() < 0 ? std::chrono::seconds(30) : openTimeout) {}
    bool allow() {
        if (state_.load(std::memory_order_acquire) == State::Closed) return true;
        std::lock_guard<std::mutex> lk(mtx_);
        const auto now = std::chrono::steady_clock::now();
        if (state_.load(std::memory_order_relaxed) == State::Open) {
            if (now - openedAt_ < timeout_) return false;
            state_.store(State::HalfOpen, std::memory_order_release);
            fails_.store(0, std::memory_order_release);
            generation_.fetch_add(1, std::memory_order_acq_rel);
        }
        if (probeInFlight_) {
            if (now - probeStart_ < timeout_) return false;
            probeInFlight_ = false;
            // Takeover: bump generation so the timed-out probe's late
            // onSuccess/onFailure cannot clear or reopen under its replacement.
            generation_.fetch_add(1, std::memory_order_acq_rel);
        }
        probeInFlight_ = true;
        probeGen_ = generation_.load(std::memory_order_acquire);
        probeStart_ = now;
        return true;
    }
    void onSuccess() {
        std::lock_guard<std::mutex> lk(mtx_);
        const State s0 = state_.load(std::memory_order_relaxed);
        // Stale probe from a previous generation: ignore entirely so it
        // cannot clear the current probe or close the breaker.
        if (s0 == State::HalfOpen && probeInFlight_ &&
            probeGen_ != generation_.load(std::memory_order_acquire)) return;
        probeInFlight_ = false;
        const State s = s0;
        if (s == State::HalfOpen) {
            fails_.store(0, std::memory_order_release);
            state_.store(State::Closed, std::memory_order_release);
            return;
        }
        if (s == State::Open) return;
        // Closed state counts CONSECUTIVE failures: any success resets the
        // streak immediately (the old 60s window let failures spread over a
        // minute accumulate toward the threshold despite intervening success).
        fails_.store(0, std::memory_order_release);
    }
    void onFailure() {
        std::lock_guard<std::mutex> lk(mtx_);
        const bool wasProbe = probeInFlight_ && probeGen_ == generation_.load(std::memory_order_acquire);
        // Only the current probe may clear the in-flight flag; a stale
        // probe's late failure must not free the replacement probe's slot.
        if (wasProbe) probeInFlight_ = false;
        const State s = state_.load(std::memory_order_relaxed);
        if (s == State::HalfOpen && wasProbe) {
            fails_.store(threshold_, std::memory_order_release);
            openLocked();
            return;
        }
        // Stale-probe gate: a late failure from a superseded probe must not
        // increment the CURRENT generation's failure count.
        if (s == State::HalfOpen && probeInFlight_ &&
            probeGen_ != generation_.load(std::memory_order_acquire)) return;
        const int f = fails_.fetch_add(1, std::memory_order_acq_rel) + 1;
        lastFailureAt_ = std::chrono::steady_clock::now();
        if (s == State::Closed && f >= threshold_) openLocked();
    }
    // Generation-aware release used by ProbeGuard: a guard created before a
    // takeover must not clear the replacement probe's slot on destruction.
    void releaseProbe(unsigned long long gen) {
        std::lock_guard<std::mutex> lk(mtx_);
        if (probeInFlight_ && probeGen_ == gen) probeInFlight_ = false;
    }
    class ProbeGuard {
    public:
        explicit ProbeGuard(CircuitBreaker& cb)
            : cb_(&cb), gen_(cb.generation_.load(std::memory_order_acquire)) {}
        ProbeGuard(const ProbeGuard&) = delete;
        ProbeGuard& operator=(const ProbeGuard&) = delete;
        ~ProbeGuard() { if (cb_) cb_->releaseProbe(gen_); }
        void dismiss() { cb_ = nullptr; }
    private:
        CircuitBreaker* cb_;
        unsigned long long gen_ = 0;
    };
private:
    void openLocked() {
        lastFailureAt_ = std::chrono::steady_clock::now();
        state_.store(State::Open, std::memory_order_release);
        openedAt_ = std::chrono::steady_clock::now();
        generation_.fetch_add(1, std::memory_order_acq_rel);
    }
    enum class State { Closed, Open, HalfOpen };
    std::atomic<State> state_{State::Closed};
    std::atomic<int> fails_{0};
    std::atomic<unsigned long long> generation_{0};
    int threshold_;
    std::chrono::seconds timeout_;
    std::chrono::steady_clock::time_point openedAt_{};
    std::chrono::steady_clock::time_point lastFailureAt_{};
    std::mutex mtx_;
    bool probeInFlight_ = false;
    unsigned long long probeGen_ = 0;
    std::chrono::steady_clock::time_point probeStart_{};
};
}
