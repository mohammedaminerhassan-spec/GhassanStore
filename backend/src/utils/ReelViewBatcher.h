#pragma once
#include <cstddef>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
namespace utils {
struct PendingReelView { std::string reelId; long long delta{0}; };
class ReelViewBatcher {
public:
    static ReelViewBatcher& instance();
    bool record(const std::string& reelId);
    std::vector<PendingReelView> snapshot(std::size_t maxItems = 200);
    void acknowledge(const std::vector<PendingReelView>& batch);
    std::size_t pendingReels() const;
private:
    mutable std::mutex mutex_;
    std::unordered_map<std::string, long long> pending_;
    static constexpr std::size_t kMaxPendingReels = 20000;
};
} // namespace utils
