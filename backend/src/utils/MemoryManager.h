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

}
