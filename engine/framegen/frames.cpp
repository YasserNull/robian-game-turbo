// Taking frames in: from the AImageReader, the scene captures and the CPU motion search.
#include "presenter_util.h"

namespace framegen {

// Takes every queued frame in. A frame whose rendering has not finished
// is kept until it has: a game frame finishes about 1.2 periods after its
// present (Minecraft through Starling: 29 ms at 24 ms a frame), so waiting
// for one frame at a time let the game's next one be replaced in the
// reader, and x2 showed every other game frame. Beyond kInFlight the
// oldest goes back with its acquire fence as the release fence; with the
// reader full, newer frames wait in its queue. Game frames KeepUp leaves out
// go back at once, so none that is needed gets replaced.
int Session::acquireAll() {
    const Ndk& api = ndk();
    int dropped = 0;
    for (;;) {
        AImage* image = nullptr;
        int fence = -1;
        if (api.acquireNext(reader_, &image, &fence) != 0 || !image) break;
        int64_t stamp = 0;
        api.imageTimestamp(image, &stamp);
        const int64_t last = !inflight_.empty() ? inflight_.back().stamp : next_.taken ? next_.stamp : lastStamp_;
        if (last > 0 && stamp > last && stamp - last < apartNs_) {
            api.imageDelete(image, fence);
            ++leftOut_;
            ++dropped;
            continue;
        }
        const int64_t taken = nowNs();
        inflight_.push_back({image, fence, stamp, fence < 0 ? taken : 0, taken});
        while (inflight_.size() > kInFlight) {
            api.imageDelete(inflight_.front().image, inflight_.front().fence);
            inflight_.pop_front();
            ++dropped;
        }
    }
    return dropped;
}

void Session::takeQueued() { framesSkipped_ += uint64_t(acquireAll()); }

void Session::rest(int64_t untilNs) {
    const auto rendering =
        std::find_if(inflight_.begin(), inflight_.end(), [](const InFlight& frame) { return frame.readyNs == 0; });
    pollfd waits[3] = {{wakeFd_, POLLIN, 0},
                       {rendering != inflight_.end() ? rendering->fence : -1, POLLIN, 0},
                       {packedFence_, POLLIN, 0}};
    const int64_t start = nowNs(), left = std::max<int64_t>(untilNs - start, 0);
    const timespec most{time_t(left / 1000000000), long(left % 1000000000)};
    const int events = ppoll(waits, 3, &most, nullptr);
    const int64_t now = nowNs();
    waitedNs_ += now - start;
    if (events <= 0) return;
    if (waits[1].revents) rendering->readyNs = now;
    if (waits[2].revents) {
        close(packedFence_);
        packedFence_ = -1;
        gpu_.startSearch();
    }
    if (waits[0].revents) {
        uint64_t count;
        (void)!read(wakeFd_, &count, sizeof(count));
        takeQueued();
    }
}

bool Session::waitUntil(int64_t untilNs, bool motion) {
    while (!stopping_ && nowNs() < untilNs && !(motion && gpu_.searched())) {
        takeNext(true);
        if (searchAhead_) startSearch();
        rest(untilNs);
    }
    return !stopping_;
}

void Session::startSearch() {
    if (!gpu_.wantsPack()) return;
    gpu_.pack();
    packedBy(flushedFence());
}

void Session::packedBy(int fence) {
    if (packedFence_ >= 0) close(packedFence_);
    packedFence_ = fence;
    if (fence < 0) gpu_.startSearch();
}

// The frame's fence has signaled, so its capture is whole too.
// Hands the frame's depth and HUD-free picture to the generator. The capture's
// buffer goes back to the game once the GPU has read it.
void Session::takeScene(int64_t stamp) {
    returnScenes(false);
    if (!robian::scene_capture::enabled()) return;
    robian::scene_capture::Frame scene;
    if (!robian::scene_capture::acquire(stamp, scene)) return;
    ++scenesTaken_;
    const bool fits = scene.width == frameWidth_ && scene.height == frameHeight_;
    if (fits) {
        SceneFrame frame;
        frame.buffer = sceneReader_.buffer(scene);
        frame.width = scene.width;
        frame.height = scene.height;
        frame.depthWord = int(scene.depthOffset / 4);
        frame.colorWord = int(scene.colorOffset / 4);
        frame.depth = int(scene.depth);
        frame.color = int(scene.color);
        frame.reversed = scene.farthest < 0.5f;
        frame.depthKnown = scene.farthest >= 0.f;
        if (gpu_.ingestScene(frame)) ++scenesUsed_;
    }
    // Once per report: it waits for the GPU. A capture that belongs to the
    // frame before looks more like that one.
    robian::scene_capture::Probe probe, before;
    if (sceneLookedAt_ != reportAt_ && fits && gpu_.beforeNewestColor() &&
        sceneReader_.probe(scene, gpu_.newestColor(), probe) &&
        sceneReader_.probe(scene, gpu_.beforeNewestColor(), before)) {
        sceneLookedAt_ = reportAt_;
        char text[200];
        std::snprintf(
            text, sizeof(text),
            "%dx%d, %.0f%% of it as shown (%.0f%% as the frame before), depth %.5f to %.5f, cleared to %.0f, sky or empty %.0f%%",
            scene.width, scene.height, 100.f * probe.same, 100.f * before.same, probe.lowest, probe.highest,
            scene.farthest, 100.f * probe.cleared);
        sceneText_ = text;
    }
    EGLSyncKHR sync = clientWaitSync_ && createSync_ && destroySync_
                          ? createSync_(display_, EGL_SYNC_FENCE_KHR, nullptr)
                          : EGL_NO_SYNC_KHR;
    if (sync == EGL_NO_SYNC_KHR) {
        glFinish();
        robian::scene_capture::release(scene);
        return;
    }
    glFlush();
    scenesHeld_.push_back({scene, sync});
}

void Session::returnScenes(bool all) {
    if (all && !scenesHeld_.empty() && eglGetCurrentContext() == context_) glFinish();
    while (!scenesHeld_.empty()) {
        const HeldScene& held = scenesHeld_.front();
        if (!all && clientWaitSync_(display_, held.sync, 0, 0) == EGL_TIMEOUT_EXPIRED_KHR) return;
        destroySync_(display_, held.sync);
        robian::scene_capture::release(held.scene);
        scenesHeld_.pop_front();
    }
}

void Session::takeNext(bool early) {
    const auto finished = [](InFlight& frame) {
        pollfd ready{frame.fence, POLLIN, 0};
        if (frame.readyNs == 0 && poll(&ready, 1, 0) > 0) frame.readyNs = nowNs();
        return frame.readyNs > 0;
    };
    while (!next_.taken && !inflight_.empty() && finished(inflight_.front())) {
        const InFlight frame = inflight_.front();
        // Behind the game: when this frame's refresh has passed and a later one
        // has finished too, go to that one.
        if (inflight_.size() >= 2 && playout_.missed(frame.stamp, nowNs(), period_) && finished(inflight_[1])) {
            ndk().imageDelete(frame.image, frame.fence);
            ++framesSkipped_;
        } else if (!takeIn(frame, early)) {
            return;
        }
        inflight_.pop_front();
        // A frame that found the reader full comes in now. Nothing else wakes
        // this thread for it, and the game's next one would replace it.
        takeQueued();
    }
}

// False: not now, the frame needs the pair before it to be over.
bool Session::takeIn(const InFlight& frame, bool early) {
    const Ndk& api = ndk();
    AHardwareBuffer* buffer = nullptr;
    BufferDesc description{};
    const bool known = api.imageBuffer(frame.image, &buffer) == 0 && buffer;
    if (known) api.bufferDescribe(buffer, &description);
    const int width = int(description.width), height = int(description.height);
    const bool resized = known && (width != frameWidth_ || height != frameHeight_);
    if (early && resized) return false;
    if (frame.fence >= 0) close(frame.fence);
    if (resized) {
        dropImports();  // buffers of the old size are gone
        frameWidth_ = width;
        frameHeight_ = height;
        sizeWindow(width, height);
    }
    const int64_t importStart = nowNs();
    const GLuint texture = known ? import(buffer) : 0;
    importStat_.add(double(nowNs() - importStart) / 1e6);
    if (!texture) {
        api.imageDelete(frame.image, -1);
        return true;
    }
    const int64_t submitStart = nowNs();
    timer_.begin(GpuTimer::Ingest);
    const bool copied = gpu_.prepare(texture, width, height);
    timer_.end();
    if (copied) takeScene(frame.stamp);
    // One batch of GPU work with the copy: each batch of its own takes the GPU
    // from the game once more.
    const bool packed = copied && searchAhead_ && gpu_.wantsPack();
    if (packed) gpu_.pack();
    const int fence = flushedFence();
    if (packed) packedBy(fence >= 0 ? dup(fence) : -1);
    releaseImage(frame.image, fence);
    submitNs_ += nowNs() - submitStart;
    if (!copied) return true;
    next_ = {true, frame.stamp, frame.readyNs, frame.takenNs};
    ++framesIn_;
    return true;
}

}  // namespace framegen
