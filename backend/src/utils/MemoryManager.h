#pragma once

#include <cstddef>
#include <atomic>
#include <drogon/drogon.h>

#ifdef USE_MIMALLOC
#include <mimalloc.h>
#elif defined(__linux__) || defined(__GLIBC__)
#include <malloc.h>
#endif

namespace utils {

class MemoryManager {
public:
    /// Forces OS reclamation of unused heap pages from memory pools/arenas.
    /// Under mimalloc, invokes mi_collect(force).
    /// Under standard glibc, invokes malloc_trim(0).
    static void trim(bool force = false) {
#ifdef USE_MIMALLOC
        mi_collect(force);
#elif defined(__linux__) || defined(__GLIBC__)
        malloc_trim(0);
#else
        (void)force;
#endif
    }

    /// Attaches a periodic timer to the specified event loop to automatically reclaim heap
    /// back to the OS every `intervalSeconds` (default 30s).
    static void schedulePeriodicTrim(double intervalSeconds = 30.0) {
        static std::atomic<bool> scheduled{false};
        if (scheduled.exchange(true)) {
            return;
        }

        drogon::app().getLoop()->runEvery(intervalSeconds, []() {
            trim(false);
        });
    }
};

} // namespace utils
