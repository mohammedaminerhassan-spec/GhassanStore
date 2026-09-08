#pragma once
#include <atomic>
#include <chrono>
#include <mutex>

namespace utils {

// ARCH-4 FIX: Circuit breaker خفيف لمنع cascade failures عند تعطل APIs الخارجية
// (Google certs / Facebook Graph / FCM / PayPal).
// الحالات: CLOSED (عادي) -> OPEN (fail-fast) -> HALF_OPEN (تجربة واحدة) -> CLOSED
// الاستخدام: if (!breaker.allow()) return fail-fast; onSuccess()/onFailure() بعد النداء
class CircuitBreaker {
public:
    CircuitBreaker(int failThreshold = 5,
                   std::chrono::seconds openTimeout = std::chrono::seconds(30))
        : threshold_(failThreshold), timeout_(openTimeout) {}

    bool allow() {
        State s = state_.load(std::memory_order_acquire);
        if (s == State::Closed) return true;
        if (s == State::Open) {
            auto now = std::chrono::steady_clock::now();
            std::lock_guard<std::mutex> lk(mtx_);
            if (now - openedAt_ >= timeout_) {
                state_.store(State::HalfOpen, std::memory_order_release);
                probeInFlight_ = true;
                probeStart_ = now;
                return true; // probe واحد
            }
            return false; // fail-fast — لا نبلوك thread
        }
        // HalfOpen: نسمح بطلب واحد فقط (الباقي fail-fast)
        {
            std::lock_guard<std::mutex> lk(mtx_);
            // P2 FIX: probe مات thread صاحبها بلا onSuccess/onFailure كان يعلق
            // القاطع في HALF_OPEN للأبد. مهلة = openTimeout ثم probe جديد.
            if (probeInFlight_ && std::chrono::steady_clock::now() - probeStart_ < timeout_) return false;
            probeInFlight_ = true;
            probeStart_ = std::chrono::steady_clock::now();
            return true;
        }
    }

    void onSuccess() {
        fails_.store(0, std::memory_order_release);
        state_.store(State::Closed, std::memory_order_release);
        std::lock_guard<std::mutex> lk(mtx_);
        probeInFlight_ = false;
    }

    void onFailure() {
        int f = fails_.fetch_add(1, std::memory_order_acq_rel) + 1;
        std::lock_guard<std::mutex> lk(mtx_);
        probeInFlight_ = false;
        if (f >= threshold_ && state_.load() != State::Open) {
            state_.store(State::Open, std::memory_order_release);
            openedAt_ = std::chrono::steady_clock::now();
        }
        if (state_.load() == State::HalfOpen) {
            // probe فشل — ارجع لـ OPEN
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

} // namespace utils
