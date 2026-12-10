#pragma once
#include <string>
#include <cstdio>
#ifdef USE_MIMALLOC
#include <mimalloc.h>
#endif
namespace utils {
class MimallocStats {
public:
    static bool isEnabled() {
#ifdef USE_MIMALLOC
        return true;
#else
        return false;
#endif
    }
    static std::string getStats() {
#ifdef USE_MIMALLOC
        size_t elapsed_msecs = 0, user_msecs = 0, system_msecs = 0;
        size_t current_rss = 0, peak_rss = 0;
        size_t current_commit = 0, peak_commit = 0, page_faults = 0;
        mi_process_info(&elapsed_msecs, &user_msecs, &system_msecs,
                        &current_rss, &peak_rss,
                        &current_commit, &peak_commit, &page_faults);
        char buffer[512];
        int len = std::snprintf(buffer, sizeof(buffer),
            "mimalloc_version %d\n"
            "mimalloc_elapsed_msecs %zu\n"
            "mimalloc_cpu_user_msecs %zu\n"
            "mimalloc_cpu_system_msecs %zu\n"
            "mimalloc_current_rss_bytes %zu\n"
            "mimalloc_peak_rss_bytes %zu\n"
            "mimalloc_current_commit_bytes %zu\n"
            "mimalloc_peak_commit_bytes %zu\n"
            "mimalloc_page_faults %zu\n",
            mi_version(),
            elapsed_msecs, user_msecs, system_msecs,
            current_rss, peak_rss,
            current_commit, peak_commit, page_faults
        );
        if (len <= 0) return {};
        const size_t n = static_cast<size_t>(len) < sizeof(buffer) - 1
                             ? static_cast<size_t>(len)
                             : sizeof(buffer) - 1;
        return std::string(buffer, n);
#else
        return "mimalloc not enabled\n";
#endif
    }
    static void appendToMetrics(std::string& out) {
        if (!isEnabled()) return;
        out += getStats();
    }
};
} // namespace utils
