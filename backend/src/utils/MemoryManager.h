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
};

} // namespace utils
