#include "ReelViewBatcher.h"
#include <algorithm>
#include <limits>

namespace utils {

ReelViewBatcher& ReelViewBatcher::instance() {
    static ReelViewBatcher batcher;
    return batcher;
}

bool ReelViewBatcher::record(const std::string& reelId) {
    if (reelId.empty() || reelId.size() > 128) return false;
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = pending_.find(reelId);
    if (it == pending_.end()) {
        if (pending_.size() >= kMaxPendingReels) return false;
        it = pending_.emplace(reelId, 0).first;
    }
    if (it->second < std::numeric_limits<long long>::max()) ++it->second;
    return true;
}

std::vector<PendingReelView> ReelViewBatcher::snapshot(std::size_t maxItems) {
    std::vector<PendingReelView> out;
    if (maxItems == 0) return out;
    std::lock_guard<std::mutex> lock(mutex_);
    out.reserve(std::min(maxItems, pending_.size()));
    for (const auto& item : pending_) {
        if (item.second <= 0) continue;
        out.push_back(PendingReelView{item.first, item.second});
        if (out.size() >= maxItems) break;
    }
    return out;
}

void ReelViewBatcher::acknowledge(const std::vector<PendingReelView>& batch) {
    std::lock_guard<std::mutex> lock(mutex_);
    for (const auto& item : batch) {
        auto it = pending_.find(item.reelId);
        if (it == pending_.end()) continue;
        if (it->second <= item.delta) pending_.erase(it);
        else it->second -= item.delta;
    }
}

std::size_t ReelViewBatcher::pendingReels() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return pending_.size();
}

} // namespace utils
