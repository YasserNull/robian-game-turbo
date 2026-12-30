// The game's own sound for the recording. The engine runs inside the game, so
// it takes the sound where the game hands it to Android: AAudio streams (the
// data callback and AAudioStream_write) and OpenSL ES buffer queues. The
// streams are mixed at 48 kHz stereo on the recording's clock and encoded as
// AAC into the MP4's sound track. Java's AudioTrack is not taken.
#pragma once
#include "mp4.h"
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

namespace robian::recorder {

// Samples as a stream gives them.
enum SampleType { SampleU8, SampleI16, SampleI24, SampleI32, SampleFloat };
struct StreamFormat {
    int rate = 0;
    int channels = 0;
    SampleType type = SampleI16;
};

class Timeline;

class Audio {
public:
    // |timeline|: the recording's clock, which outlives the Audio.
    Audio(Mp4& mp4, std::shared_ptr<const Timeline> timeline);
    ~Audio();
    // False when the AAC encoder could not start: the recording has no sound.
    bool start();
    // Any thread: |frames| frames of |stream| handed to Android now.
    void add(const void* stream, const void* data, int frames, const StreamFormat& format);
    // The game's sound is left out from now on (silence in its place), or taken again.
    void setMuted(bool muted) { muted_ = muted; }
    // Encodes what is mixed and ends the stream. Blocks.
    void finish();

    static constexpr int kRate = 48000;

private:
    struct Position {
        int64_t next = -1;  // the mix frame its next sample goes to
        double phase = 0.0;  // where the next output sample falls in its frames
        float last[2] = {0.f, 0.f};
        int64_t lastNs = 0;
    };
    void loop();
    bool encode(int64_t upTo, bool last);  // under nothing; takes lock_ for the mix
    void drain(int64_t timeoutUs);

    static constexpr int kRing = kRate * 4;   // four seconds of mix
    static constexpr int kChunk = 1024;       // an AAC frame
    static constexpr int64_t kLatencyNs = 200000000;  // what a stream may still add to the past

    Mp4& mp4_;
    const std::shared_ptr<const Timeline> timeline_;
    MediaCodec* codec_ = nullptr;
    std::mutex lock_;
    std::vector<float> ring_;           // stereo, under lock_
    int64_t base_ = 0;                  // the first mix frame not encoded yet, under lock_
    std::map<const void*, Position> streams_;  // under lock_
    std::atomic<bool> stopping_{false}, ended_{false}, muted_{false};
    std::thread thread_;
    std::mutex waitLock_;
    std::condition_variable wake_;
};

// The recording's sound now, or null; the taps give it what they take.
void setAudio(const std::shared_ptr<Audio>& audio);

// Installs the taps once, on a thread of their own.
void installAudioTaps();

}  // namespace robian::recorder
