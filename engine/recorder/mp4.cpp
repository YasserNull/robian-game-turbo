// The recording's MP4 parts (mp4.h).
#include "mp4.h"
#include <android/log.h>
#include <fcntl.h>
#include <unistd.h>
#include <cinttypes>
#include <cstdio>

#define MP4_LOG(level, ...) __android_log_print(level, "Recorder", __VA_ARGS__)

namespace robian::recorder {

Mp4::Mp4(std::string folder, bool audio) : folder_(std::move(folder)), audio_(audio) {}

Mp4::~Mp4() {
    close();
    for (Format*& format : formats_) {
        if (format) media().deleteFormat(format);
        format = nullptr;
    }
}

void Mp4::setFormat(Track track, Format* format) {
    std::lock_guard<std::mutex> lock(lock_);
    if (formats_[track]) media().deleteFormat(formats_[track]);
    formats_[track] = format;
}

bool Mp4::open() {
    char name[32];
    std::snprintf(name, sizeof(name), "video-%03d.mp4", part_);
    const std::string path = folder_ + name;
    fd_ = ::open(path.c_str(), O_CREAT | O_TRUNC | O_RDWR | O_CLOEXEC, 0644);
    if (fd_ < 0) {
        MP4_LOG(ANDROID_LOG_ERROR, "Cannot create %s", path.c_str());
        return false;
    }
    const Media& m = media();
    muxer_ = m.newMuxer(fd_, kMuxerMp4);
    tracks_[Video] = muxer_ ? m.addTrack(muxer_, formats_[Video]) : -1;
    tracks_[Audio] = muxer_ && audio_ ? m.addTrack(muxer_, formats_[Audio]) : -1;
    if (!muxer_ || tracks_[Video] < 0 || (audio_ && tracks_[Audio] < 0) || m.startMuxer(muxer_) != 0) {
        MP4_LOG(ANDROID_LOG_ERROR, "Cannot start the muxer of %s", path.c_str());
        if (muxer_) m.deleteMuxer(muxer_);
        muxer_ = nullptr;
        ::close(fd_);
        fd_ = -1;
        return false;
    }
    ++part_;
    partStartUs_ = -1;
    firstUs_[Video] = firstUs_[Audio] = -1;
    return true;
}

void Mp4::finish() {
    if (!muxer_) return;
    const Media& m = media();
    m.stopMuxer(muxer_);
    m.deleteMuxer(muxer_);
    muxer_ = nullptr;
    fsync(fd_);
    ::close(fd_);
    fd_ = -1;
    // Where the part starts on the recording's clock: a reader of the file sees
    // its own times, which the MP4 writer may have moved to start at zero.
    const std::string meta = folder_ + "meta";
    if (FILE* file = std::fopen(meta.c_str(), "a")) {
        std::fprintf(file, "part=%d %" PRId64 " %" PRId64 "\n", part_ - 1, firstUs_[Video], firstUs_[Audio]);
        std::fclose(file);
    }
}

void Mp4::put(Track track, const uint8_t* data, const BufferInfo& info) {
    const bool key = track == Video && (info.flags & kFlagKeyFrame);
    if (!muxer_) {
        // A part starts at a key frame: the samples before the first are of no use.
        if (!key || !open()) {
            if (key) failed_ = true;
            return;
        }
    } else if (key && partStartUs_ >= 0 && info.presentationTimeUs - partStartUs_ >= kPartUs) {
        finish();
        if (!open()) {
            failed_ = true;
            return;
        }
    }
    if (track == Video && partStartUs_ < 0) partStartUs_ = info.presentationTimeUs;
    if (firstUs_[track] < 0) firstUs_[track] = info.presentationTimeUs;
    BufferInfo sample = info;
    sample.offset = 0;
    sample.flags &= ~kFlagEndOfStream;
    if (media().writeSample(muxer_, size_t(tracks_[track]), data, &sample) == 0) {
        bytes_.fetch_add(uint64_t(info.size), std::memory_order_relaxed);
        if (track == Video) lastVideoUs_.store(info.presentationTimeUs, std::memory_order_relaxed);
    }
}

void Mp4::write(Track track, const uint8_t* data, const BufferInfo& info) {
    if (info.size <= 0 || (info.flags & kFlagCodecConfig)) return;
    std::lock_guard<std::mutex> lock(lock_);
    if (closed_ || failed_ || (track == Audio && !audio_)) return;
    if (audio_ && formats_[Video] && !formats_[Audio] && waitingBytes_ + size_t(info.size) > kMostWaiting) {
        // The sound's encoder never said its format: the picture goes on without it.
        MP4_LOG(ANDROID_LOG_WARN, "No sound format: recording without sound");
        audio_ = false;
        for (auto at = waiting_.begin(); at != waiting_.end();) at = at->track == Audio ? waiting_.erase(at) : std::next(at);
    }
    const bool ready = formats_[Video] && (!audio_ || formats_[Audio]);
    if (!ready) {
        // The other encoder has not said its format yet: held, up to a limit.
        if (waitingBytes_ + size_t(info.size) > kMostWaiting) return;
        waiting_.push_back({track, std::vector<uint8_t>(data + info.offset, data + info.offset + info.size), info});
        waitingBytes_ += size_t(info.size);
        return;
    }
    if (!waiting_.empty()) {
        for (Waiting& held : waiting_) {
            BufferInfo heldInfo = held.info;
            heldInfo.offset = 0;
            put(held.track, held.data.data(), heldInfo);
        }
        waiting_.clear();
        waitingBytes_ = 0;
    }
    put(track, data + info.offset, info);
}

void Mp4::withoutAudio() {
    std::lock_guard<std::mutex> lock(lock_);
    audio_ = false;
    for (auto at = waiting_.begin(); at != waiting_.end();) at = at->track == Audio ? waiting_.erase(at) : std::next(at);
}

void Mp4::close() {
    std::lock_guard<std::mutex> lock(lock_);
    if (closed_) return;
    closed_ = true;
    finish();
    waiting_.clear();
    MP4_LOG(ANDROID_LOG_INFO, "Recording closed: %d parts, %" PRIu64 " bytes", part_, bytes());
}

}  // namespace robian::recorder
