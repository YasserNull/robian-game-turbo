// The recording's files: MP4 parts of about 30 seconds each, so a game that is
// killed while it records loses only the part it was writing (an MP4 without
// its index cannot be read). Every part starts at a video key frame.
#pragma once
#include "media.h"
#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

namespace robian::recorder {

class Mp4 {
public:
    enum Track { Video = 0, Audio = 1 };

    // |folder| ends with '/'. |audio|: the parts have a sound track too.
    Mp4(std::string folder, bool audio);
    ~Mp4();

    // The encoder's output format of |track|; taken over (deleted by Mp4).
    void setFormat(Track track, Format* format);
    // An encoded sample, its time from the start of the recording.
    void write(Track track, const uint8_t* data, const BufferInfo& info);
    // Closes the last part. Idempotent.
    void close();
    // The sound could not be recorded: the parts have no sound track.
    void withoutAudio();

    uint64_t bytes() const { return bytes_.load(std::memory_order_relaxed); }
    int64_t videoUs() const { return lastVideoUs_.load(std::memory_order_relaxed); }
    int parts() const { return part_; }
    bool failed() const { return failed_.load(std::memory_order_relaxed); }

private:
    struct Waiting {
        Track track;
        std::vector<uint8_t> data;
        BufferInfo info;
    };
    bool open();      // the next part; under lock_
    void finish();    // the part being written; under lock_
    void put(Track track, const uint8_t* data, const BufferInfo& info);  // under lock_

    static constexpr int64_t kPartUs = 30000000;
    static constexpr size_t kMostWaiting = 64 * 1024 * 1024;  // bytes held before the formats are known

    const std::string folder_;
    bool audio_;  // under lock_
    std::mutex lock_;
    Format* formats_[2] = {nullptr, nullptr};
    Muxer* muxer_ = nullptr;
    int fd_ = -1;
    ssize_t tracks_[2] = {-1, -1};
    int part_ = 0;            // parts opened
    int64_t partStartUs_ = -1;
    int64_t firstUs_[2] = {-1, -1};  // of the part being written
    std::vector<Waiting> waiting_;
    size_t waitingBytes_ = 0;
    bool closed_ = false;
    std::atomic<uint64_t> bytes_{0};
    std::atomic<int64_t> lastVideoUs_{0};
    std::atomic<bool> failed_{false};
};

}  // namespace robian::recorder
