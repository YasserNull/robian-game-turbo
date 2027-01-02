// The recording's picture: frames copied on the presenter's GPU context into
// hardware buffers, drawn by a thread of the recorder's own into the video
// encoder's input surface at the time each is due, and written to the MP4.
#pragma once
#include "media.h"
#include "mp4.h"
#include <EGL/egl.h>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>

namespace robian::recorder {

struct VideoSettings {
    int resolution = 0;  // as Settings::resolution
    int codec = 0;
    int bitrateMbps = 0;
    float quality = 1.6f;  // as Settings::quality
    bool constantBitrate = false;
    int keyframeSeconds = 1;
    int captureFps = 0;
    int encodeLimit = 0;
};

class Timeline;

class Video {
public:
    // |timeline|: the recording's clock, which frames are placed on and which
    // takes none while paused; it outlives the Video. |serial| tells this
    // recording's buffers from earlier ones.
    Video(const VideoSettings& settings, Mp4& mp4, std::shared_ptr<const Timeline> timeline, uint64_t serial);
    ~Video();

    // Presenter thread; see recorder.h captureGles.
    void capture(EGLDisplay display, EGLSurface surface, EGLContext context, int width, int height, int64_t dueNs);

    // Takes no more frames, encodes those waiting and ends the stream. Blocks.
    void finish();

    // The encoder could not start or stopped: the recording ends.
    bool failed() const { return failed_.load(std::memory_order_relaxed); }

    int width() const { return width_.load(std::memory_order_relaxed); }
    int height() const { return height_.load(std::memory_order_relaxed); }
    uint64_t framesTaken() const { return taken_.load(std::memory_order_relaxed); }
    uint64_t framesDropped() const { return dropped_.load(std::memory_order_relaxed); }
    uint64_t framesEncoded() const { return encoded_.load(std::memory_order_relaxed); }
    // Frames a second they were blended to while recording, 0 when not.
    int blendedTo() const { return blendFps_; }

    static constexpr int kSlots = 6;

private:
    enum SlotState { Free, Filling, Queued, Drawing };
    struct Slot {
        Buffer* buffer = nullptr;
        std::atomic<int> state{Free};
        int acquireFence = -1;  // the copy into it, written by the presenter
        int releaseFence = -1;  // the encoder thread's draw from it
        int64_t ptsNs = 0;
    };

    bool allocate(int sourceWidth, int sourceHeight);  // presenter thread, first frame
    void encodeLoop();
    void drainLoop();
    bool setupEncoder();      // encoder thread
    void teardownEncoder();   // encoder thread
    void draw(int slot);      // encoder thread
    void drawTexture(unsigned texture, bool toAccumulation, float weight);
    void present(int64_t ptsNs);
    void flushBlend();

    const VideoSettings settings_;
    Mp4& mp4_;
    const std::shared_ptr<const Timeline> timeline_;
    const uint64_t serial_;
    Slot slots_[kSlots];
    std::atomic<bool> allocated_{false}, accepting_{true}, stopping_{false}, failed_{false}, drained_{false};
    std::atomic<bool> inputEnded_{false};  // the encoder was told the stream ends
    std::atomic<int> width_{0}, height_{0};
    std::atomic<uint64_t> taken_{0}, dropped_{0}, encoded_{0};
    int64_t nextCaptureNs_ = 0;  // presenter thread: the capture rate's next frame
    int blendFps_ = 0;

    std::mutex lock_;
    std::condition_variable wake_;
    std::deque<int> queued_;  // under lock_
    std::thread encoder_, drain_;

    // Encoder thread.
    MediaCodec* codec_ = nullptr;
    Window* window_ = nullptr;
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    void* images_[kSlots] = {};
    unsigned textures_[kSlots] = {};
    unsigned program_ = 0, vertexArray_ = 0, accumulation_ = 0, accumulationTarget_ = 0;
    int textureUniform_ = -1;
    int64_t lastPtsNs_ = -1;
    int64_t blendNs_ = 0;       // length of a blended frame, 0 when frames are not blended
    int64_t blendIndex_ = -1;   // the period the frames waiting in the accumulation belong to
    int64_t blendPtsNs_ = 0;
    int blendCount_ = 0;
};

// With |context| current: frees the copies' objects made in it.
void releaseCopies(EGLContext context);

}  // namespace robian::recorder
