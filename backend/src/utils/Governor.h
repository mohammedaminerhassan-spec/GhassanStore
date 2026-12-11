#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <string>
#include "Config.h"

namespace utils
{
class Governor
{
  public:
    enum class Class
    {
        Light = 0,
        Normal = 1,
        Heavy = 2,
        Bulk = 3,
        kClassCount = 4
    };
    struct Limits
    {
        int light{192};
        int normal{64};
        int heavy{12};
        int bulk{1};
    };

    struct Stats
    {
        unsigned long long admitted{0};
        unsigned long long rejected{0};
        int inFlight[static_cast<std::size_t>(Class::kClassCount)]{};
    };

    static Governor& instance()
    {
        static Governor governor;
        return governor;
    }
    bool admit(Class c)
    {
        const auto idx = static_cast<std::size_t>(c);
        if (idx >= static_cast<std::size_t>(Class::kClassCount))
            return false;
        int current = inFlight_[idx].load(std::memory_order_relaxed);
        const int limit = limitFor(c);
        while (current < limit) {
            if (inFlight_[idx].compare_exchange_weak(current,
                                                      current + 1,
                                                      std::memory_order_acq_rel,
                                                      std::memory_order_relaxed)) {
                admitted_.fetch_add(1, std::memory_order_relaxed);
                return true;
            }
        }
        rejected_.fetch_add(1, std::memory_order_relaxed);
        return false;
    }

    void release(Class c)
    {
        const auto idx = static_cast<std::size_t>(c);
        if (idx >= static_cast<std::size_t>(Class::kClassCount))
            return;
        int current = inFlight_[idx].load(std::memory_order_relaxed);
        while (current > 0) {
            if (inFlight_[idx].compare_exchange_weak(current,
                                                      current - 1,
                                                      std::memory_order_acq_rel,
                                                      std::memory_order_relaxed)) {
                return;
            }
        }
    }
    class Ticket
    {
      public:
        explicit Ticket(Class c) : class_(c), held_(Governor::instance().admit(c))
        {
        }
        ~Ticket()
        {
            if (held_)
                Governor::instance().release(class_);
        }
        Ticket(const Ticket&) = delete;
        Ticket& operator=(const Ticket&) = delete;
        Ticket(Ticket&& other) noexcept : class_(other.class_), held_(other.held_)
        {
            other.held_ = false;
        }
        Ticket& operator=(Ticket&& other) noexcept
        {
            if (this != &other) {
                if (held_)
                    Governor::instance().release(class_);
                class_ = other.class_;
                held_ = other.held_;
                other.held_ = false;
            }
            return *this;
        }
        bool admitted() const
        {
            return held_;
        }
        Class cls() const
        {
            return class_;
        }

      private:
        Class class_;
        bool held_;
    };
    void configureFromEnv()
    {
        Limits l = limits_;
        l.light = static_cast<int>(strictEnvInt("GOVERNOR_LIGHT_LIMIT", l.light, 1, 100000));
        l.normal = static_cast<int>(strictEnvInt("GOVERNOR_NORMAL_LIMIT", l.normal, 1, 10000));
        l.heavy = static_cast<int>(strictEnvInt("GOVERNOR_HEAVY_LIMIT", l.heavy, 1, 1000));
        l.bulk = static_cast<int>(strictEnvInt("GOVERNOR_BULK_LIMIT", l.bulk, 1, 100));
        limits_ = l;
        LOG_INFO << "[Governor] effective limits light=" << l.light << " normal=" << l.normal
                 << " heavy=" << l.heavy << " bulk=" << l.bulk;
    }
    Stats stats() const
    {
        Stats s;
        s.admitted = admitted_.load(std::memory_order_relaxed);
        s.rejected = rejected_.load(std::memory_order_relaxed);
        for (std::size_t i = 0; i < static_cast<std::size_t>(Class::kClassCount); ++i)
            s.inFlight[i] = inFlight_[i].load(std::memory_order_relaxed);
        return s;
    }

  private:
    Governor() = default;

    int limitFor(Class c) const
    {
        switch (c)
        {
            case Class::Light:
                return limits_.light;
            case Class::Normal:
                return limits_.normal;
            case Class::Heavy:
                return limits_.heavy;
            case Class::Bulk:
                return limits_.bulk;
            default:
                return limits_.normal;
        }
    }

    Limits limits_{};
    std::array<std::atomic<int>, static_cast<std::size_t>(Class::kClassCount)> inFlight_{};
    std::atomic<unsigned long long> admitted_{0};
    std::atomic<unsigned long long> rejected_{0};
};
}
