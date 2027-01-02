// A recording's clock: CLOCK_MONOTONIC since its start, less the time it was
// paused. Video frames and the game's sound are placed on it, and none are
// taken while it is paused, so a paused stretch leaves nothing in the file.
#pragma once
#include <cstdint>
#include <mutex>
#include <utility>
#include <vector>

namespace robian::recorder {

class Timeline {
public:
    explicit Timeline(int64_t startNs) : startNs_(startNs) {}

    // From |nowNs| on (CLOCK_MONOTONIC) the recording is paused, or runs again.
    void setPaused(bool paused, int64_t nowNs) {
        std::lock_guard<std::mutex> lock(lock_);
        if (paused && openSince_ < 0) {
            openSince_ = nowNs;
        } else if (!paused && openSince_ >= 0) {
            closed_.emplace_back(openSince_, nowNs);
            openSince_ = -1;
        }
    }

    bool paused() const {
        std::lock_guard<std::mutex> lock(lock_);
        return openSince_ >= 0;
    }

    // Was it paused at |ns|? A time before the newest change is answered as it was then.
    bool pausedAt(int64_t ns) const {
        std::lock_guard<std::mutex> lock(lock_);
        if (openSince_ >= 0 && ns >= openSince_) return true;
        for (const auto& pause : closed_)
            if (ns >= pause.first && ns < pause.second) return true;
        return false;
    }

    // The recording's time at |ns|: since the start, less the pauses before it.
    // A time inside a pause is the pause's start.
    int64_t at(int64_t ns) const {
        std::lock_guard<std::mutex> lock(lock_);
        int64_t paused = 0;
        for (const auto& pause : closed_) {
            if (ns >= pause.second)
                paused += pause.second - pause.first;
            else if (ns > pause.first)
                paused += ns - pause.first;
        }
        if (openSince_ >= 0 && ns > openSince_) paused += ns - openSince_;
        return ns - startNs_ - paused;
    }

    // Each pause from its start to its end, in ns since the recording's start;
    // one still on ends at |nowNs|.
    std::vector<std::pair<int64_t, int64_t>> pauses(int64_t nowNs) const {
        std::lock_guard<std::mutex> lock(lock_);
        std::vector<std::pair<int64_t, int64_t>> all;
        for (const auto& pause : closed_) all.emplace_back(pause.first - startNs_, pause.second - startNs_);
        if (openSince_ >= 0) all.emplace_back(openSince_ - startNs_, nowNs - startNs_);
        return all;
    }

    int64_t startNs() const { return startNs_; }

private:
    const int64_t startNs_;
    mutable std::mutex lock_;
    std::vector<std::pair<int64_t, int64_t>> closed_;
    int64_t openSince_ = -1;
};

}  // namespace robian::recorder
