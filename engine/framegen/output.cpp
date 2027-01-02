// The presenter's EGL context on the game's window: buffer imports, fences, presents and the display rate.
#include "presenter_util.h"

namespace framegen {

bool Session::setupEgl() {
    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    // Never eglTerminate this display: the game shares it.
    if (display_ == EGL_NO_DISPLAY || eglInitialize(display_, nullptr, nullptr) != EGL_TRUE) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "EGL display unavailable");
        return false;
    }
    const char* extensions = eglQueryString(display_, EGL_EXTENSIONS);
    nativeClientBuffer_ = proc<PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC>("eglGetNativeClientBufferANDROID");
    createImage_ = proc<PFNEGLCREATEIMAGEKHRPROC>("eglCreateImageKHR");
    destroyImage_ = proc<PFNEGLDESTROYIMAGEKHRPROC>("eglDestroyImageKHR");
    imageTarget_ = proc<PFNGLEGLIMAGETARGETTEXTURE2DOESPROC>("glEGLImageTargetTexture2DOES");
    if (!hasExtension(extensions, "EGL_ANDROID_get_native_client_buffer") ||
        !hasExtension(extensions, "EGL_ANDROID_image_native_buffer") || !nativeClientBuffer_ || !createImage_ ||
        !destroyImage_ || !imageTarget_) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "EGL cannot import hardware buffers");
        return false;
    }
    createSync_ = proc<PFNEGLCREATESYNCKHRPROC>("eglCreateSyncKHR");
    destroySync_ = proc<PFNEGLDESTROYSYNCKHRPROC>("eglDestroySyncKHR");
    waitSync_ = proc<PFNEGLWAITSYNCKHRPROC>("eglWaitSyncKHR");
    clientWaitSync_ = proc<PFNEGLCLIENTWAITSYNCKHRPROC>("eglClientWaitSyncKHR");
    dupFence_ = proc<PFNEGLDUPNATIVEFENCEFDANDROIDPROC>("eglDupNativeFenceFDANDROID");
    nativeFence_ = hasExtension(extensions, "EGL_ANDROID_native_fence_sync") &&
                   hasExtension(extensions, "EGL_KHR_wait_sync") && createSync_ && destroySync_ && waitSync_ &&
                   dupFence_;
    if (!hasExtension(extensions, "EGL_KHR_fence_sync")) clientWaitSync_ = nullptr;
    if (hasExtension(extensions, "EGL_ANDROID_presentation_time"))
        presentationTime_ = proc<PFNEGLPRESENTATIONTIMEANDROIDPROC>("eglPresentationTimeANDROID");

    if (eglBindAPI(EGL_OPENGL_ES_API) != EGL_TRUE) return false;
    const EGLint configAttributes[] = {EGL_RENDERABLE_TYPE,
                                       EGL_OPENGL_ES3_BIT_KHR,
                                       EGL_SURFACE_TYPE,
                                       EGL_WINDOW_BIT,
                                       EGL_RED_SIZE,
                                       8,
                                       EGL_GREEN_SIZE,
                                       8,
                                       EGL_BLUE_SIZE,
                                       8,
                                       EGL_NONE};
    EGLConfig configs[64];
    EGLint count = 0;
    if (eglChooseConfig(display_, configAttributes, configs, 64, &count) != EGL_TRUE || count <= 0) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "No GLES 3 window config");
        return false;
    }
    config_ = configs[0];
    for (EGLint i = 0; i < count; ++i) {
        EGLint red = 0, green = 0, blue = 0, alpha = 0;
        eglGetConfigAttrib(display_, configs[i], EGL_RED_SIZE, &red);
        eglGetConfigAttrib(display_, configs[i], EGL_GREEN_SIZE, &green);
        eglGetConfigAttrib(display_, configs[i], EGL_BLUE_SIZE, &blue);
        eglGetConfigAttrib(display_, configs[i], EGL_ALPHA_SIZE, &alpha);
        if (red == 8 && green == 8 && blue == 8 && (alpha == 8 || alpha == 0)) {
            config_ = configs[i];
            break;
        }
    }
    // A high-priority context: the presenter's passes (under 1 ms) run
    // between the game's draws instead of after its whole frame. At medium
    // priority each swap waited for the game's frame in flight, about 22 ms
    // for Minecraft through Starling, so at most one present per game frame
    // went out and x2 halved the real frames.
    const bool priority = hasExtension(extensions, "EGL_IMG_context_priority");
    const EGLint context31[] = {
        EGL_CONTEXT_MAJOR_VERSION_KHR, 3,       EGL_CONTEXT_MINOR_VERSION_KHR, 1, EGL_CONTEXT_PRIORITY_LEVEL_IMG,
        EGL_CONTEXT_PRIORITY_HIGH_IMG, EGL_NONE};
    const EGLint context30[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_CONTEXT_PRIORITY_LEVEL_IMG,
                                EGL_CONTEXT_PRIORITY_HIGH_IMG, EGL_NONE};
    auto create = [&](const EGLint* attributes, int plainLength) {
        EGLContext context = EGL_NO_CONTEXT;
        if (priority) context = eglCreateContext(display_, config_, EGL_NO_CONTEXT, attributes);
        if (context == EGL_NO_CONTEXT) {
            EGLint plain[8] = {};
            for (int i = 0; i < plainLength; ++i) plain[i] = attributes[i];
            plain[plainLength] = EGL_NONE;
            context = eglCreateContext(display_, config_, EGL_NO_CONTEXT, plain);
        }
        return context;
    };
    context_ = create(context31, 4);
    compute_ = context_ != EGL_NO_CONTEXT;
    if (!compute_) context_ = create(context30, 2);
    if (context_ == EGL_NO_CONTEXT) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "GLES 3 context unavailable (0x%x)", eglGetError());
        return false;
    }
    EGLint granted = EGL_CONTEXT_PRIORITY_MEDIUM_IMG;
    if (priority) eglQueryContext(display_, context_, EGL_CONTEXT_PRIORITY_LEVEL_IMG, &granted);
    FRAMEGEN_LOG(ANDROID_LOG_INFO, "GPU priority %s",
                 granted == EGL_CONTEXT_PRIORITY_HIGH_IMG  ? "high"
                 : granted == EGL_CONTEXT_PRIORITY_LOW_IMG ? "low"
                                                           : "medium");
    sizeWindow(width_, height_);
    surface_ = eglCreateWindowSurface(display_, config_, window_, nullptr);
    if (surface_ == EGL_NO_SURFACE) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Cannot create the window surface (0x%x)", eglGetError());
        return false;
    }
    if (eglMakeCurrent(display_, surface_, surface_, context_) != EGL_TRUE) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Cannot make the presenter context current (0x%x)", eglGetError());
        return false;
    }
    // Presents never wait for the display. Android then keeps one frame
    // waiting and replaces it with the next one queued, so frames go out one
    // per refresh (Playout), never as a burst.
    eglSwapInterval(display_, 0);
    // When presents reach the display gives the vsync grid to align to.
    if (hasExtension(extensions, "EGL_ANDROID_get_frame_timestamps")) {
        nextFrameId_ = proc<PFNEGLGETNEXTFRAMEIDANDROIDPROC>("eglGetNextFrameIdANDROID");
        frameTimestamps_ = proc<PFNEGLGETFRAMETIMESTAMPSANDROIDPROC>("eglGetFrameTimestampsANDROID");
        compositorTiming_ = proc<PFNEGLGETCOMPOSITORTIMINGANDROIDPROC>("eglGetCompositorTimingANDROID");
        timestamps_ = nextFrameId_ && frameTimestamps_ &&
                      eglSurfaceAttrib(display_, surface_, EGL_TIMESTAMPS_ANDROID, EGL_TRUE) == EGL_TRUE;
    }
    frameWidth_ = width_;
    frameHeight_ = height_;
    return true;
}

void Session::teardownEgl() {
    if (display_ == EGL_NO_DISPLAY) return;
    returnScenes(true);
    if (context_ != EGL_NO_CONTEXT && eglGetCurrentContext() == context_) {
        if (auto release = outputEffectRelease()) release(display_, surface_, context_);
        robian::recorder::releaseGles(context_);
        timer_.release();
        sceneReader_.release();
        gpu_.release();
        dropImports();
    }
    eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
    if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
    // Hand the window back at its own size: the next session and the game
    // read it from there.
    if (window_ && surface_ != EGL_NO_SURFACE) ANativeWindow_setBuffersGeometry(window_, 0, 0, 0);
    surface_ = EGL_NO_SURFACE;
    context_ = EGL_NO_CONTEXT;
    eglReleaseThread();
}

GLuint Session::import(AHardwareBuffer* buffer) {
    for (Import& entry : imports_) {
        if (entry.buffer == buffer) {
            entry.used = ++importClock_;
            return entry.texture;
        }
    }
    EGLClientBuffer client = nativeClientBuffer_(buffer);
    if (!client) return 0;
    const EGLint attributes[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    EGLImageKHR image = createImage_(display_, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, client, attributes);
    if (image == EGL_NO_IMAGE_KHR) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "eglCreateImageKHR failed (0x%x)", eglGetError());
        return 0;
    }
    while (glGetError() != GL_NO_ERROR) {}
    GLuint texture = 0;
    glGenTextures(1, &texture);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    imageTarget_(GL_TEXTURE_EXTERNAL_OES, static_cast<GLeglImageOES>(image));
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, 0);
    if (glGetError() != GL_NO_ERROR) {
        glDeleteTextures(1, &texture);
        destroyImage_(display_, image);
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Cannot bind a game buffer to a texture");
        return 0;
    }
    if (imports_.size() >= kMaxImports) {
        auto oldest = std::min_element(imports_.begin(), imports_.end(),
                                       [](const Import& a, const Import& b) { return a.used < b.used; });
        glDeleteTextures(1, &oldest->texture);
        destroyImage_(display_, oldest->image);
        ndk().bufferRelease(oldest->buffer);
        imports_.erase(oldest);
    }
    // The reference keeps the pointer unique for as long as it is cached.
    ndk().bufferAcquire(buffer);
    imports_.push_back({buffer, image, texture, ++importClock_});
    return texture;
}

void Session::dropImports() {
    for (Import& entry : imports_) {
        glDeleteTextures(1, &entry.texture);
        destroyImage_(display_, entry.image);
        ndk().bufferRelease(entry.buffer);
    }
    imports_.clear();
}

int Session::flushedFence() {
    if (!nativeFence_) return -1;
    EGLSyncKHR sync = createSync_(display_, EGL_SYNC_NATIVE_FENCE_ANDROID, nullptr);
    if (sync == EGL_NO_SYNC_KHR) return -1;
    glFlush();
    const int fence = dupFence_(display_, sync);
    destroySync_(display_, sync);
    return fence;
}

// Returns the buffer to the game, which can draw into it again once |fence|, the
// copy's, has signaled. Without one this waits for the copy.
void Session::releaseImage(AImage* image, int fence) {
    if (fence < 0) {
        EGLSyncKHR sync = clientWaitSync_ && createSync_ && destroySync_
                              ? createSync_(display_, EGL_SYNC_FENCE_KHR, nullptr)
                              : EGL_NO_SYNC_KHR;
        if (sync != EGL_NO_SYNC_KHR) {
            clientWaitSync_(display_, sync, EGL_SYNC_FLUSH_COMMANDS_BIT_KHR, 1000000000ULL);
            destroySync_(display_, sync);
        } else {
            glFinish();
        }
    }
    ndk().imageDelete(image, fence);
}

void Session::hintFrameRate() {
    const Pacing settings = pacing();
    const float hz = settings.displayHz > 0.f ? settings.displayHz : 0.f;
    if (hz == hintedHz_ || !ndk().setFrameRate) return;
    hintedHz_ = hz;
    if (hz > 0.f) ndk().setFrameRate(window_, hz, 0);
}

bool Session::present(int64_t when, int64_t refreshNs, bool first) {
    // Effects see the frames as the display does: |when| apart, not as
    // close together as they were drawn.
    const int64_t shown = when > 0 ? when : nowNs();
    const int64_t interval = lastShown_ > 0 && shown > lastShown_ ? shown - lastShown_ : 0;
    lastShown_ = shown;
    if (upscaling_) {
        EGLint width = 0, height = 0;
        eglQuerySurface(display_, surface_, EGL_WIDTH, &width);
        eglQuerySurface(display_, surface_, EGL_HEIGHT, &height);
        gpu_.upscale(width, height);
    }
    if (auto effect = outputEffect()) {
        const int64_t effectStart = nowNs();
        effect(display_, surface_, interval);
        effectStat_.add(double(nowNs() - effectStart) / 1e6);
    }
    record(shown);
    // Half a refresh early, so jitter cannot push the frame to the next one.
    if (when > 0 && presentationTime_) presentationTime_(display_, surface_, when - refreshNs / 2);
    if (timestamps_) {
        EGLuint64KHR id = 0;
        if (nextFrameId_(display_, surface_, &id) == EGL_TRUE) {
            pendingFrames_.push_back({id, refreshNs > 0 ? when : 0, refreshNs, first, realSource_, nowNs()});
            while (pendingFrames_.size() > 16) pendingFrames_.pop_front();
        }
    }
    realSource_ = {};
    const int64_t swapStart = nowNs();
    const EGLBoolean swapped = eglSwapBuffers(display_, surface_);
    const int64_t swapTook = nowNs() - swapStart;
    swapNs_ += swapTook;
    swapStat_.add(double(swapTook) / 1e6);
    if (when > 0 && refreshNs > 0 && swapTook > refreshNs / 2) ++swapWaits_;
    if (swapped == EGL_TRUE) return true;
    const EGLint error = eglGetError();
    if (error == EGL_BAD_SURFACE || error == EGL_BAD_NATIVE_WINDOW || error == EGL_CONTEXT_LOST) {
        surfaceLost_ = true;
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Window lost (0x%x); frames are dropped until the game recreates it", error);
    }
    return false;
}

// The screen recorder takes the frame in the window's back buffer, as shown,
// at the time it is due on the display: the whole window, or the part drawn
// (an in-between frame of a refresh, before it is upscaled).
void Session::record(int64_t dueNs, int drawnWidth, int drawnHeight) {
    EGLint width = drawnWidth, height = drawnHeight;
    if (robian::recorder::recording() && (width <= 0 || height <= 0)) {
        eglQuerySurface(display_, surface_, EGL_WIDTH, &width);
        eglQuerySurface(display_, surface_, EGL_HEIGHT, &height);
    }
    robian::recorder::captureGles(display_, surface_, context_, width, height, dueNs);
}

// The hint for the display's rate is only a hint, and the rate changes while a
// game runs.
float Session::displayHz(const Pacing& settings) {
    const float asked = settings.displayHz > 0.f ? settings.displayHz : 60.f;
    if (timestamps_ && compositorTiming_ && displayRate_.due(nowNs())) {
        const EGLint name = EGL_COMPOSITE_INTERVAL_ANDROID;
        EGLnsecsANDROID interval = 0;
        const float before = displayRate_.limit(asked);
        if (compositorTiming_(display_, surface_, 1, &name, &interval) == EGL_TRUE &&
            displayRate_.found(int64_t(interval)) && displayRate_.limit(asked) != before) {
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "The display runs at %.0f Hz, %.0f asked for", 1e9 / double(interval),
                         asked);
            // Planned in refreshes of the old length.
            playout_ = Playout{};
            lead_ = Lead{};
            backlog_ = Backlog{};
            realOnly_ = RealOnly{};
            displayPhases_ = 0;
        }
    }
    return displayRate_.limit(asked);
}

void Session::pollVsync() {
    while (timestamps_ && !pendingFrames_.empty()) {
        const EGLint name = EGL_DISPLAY_PRESENT_TIME_ANDROID;
        EGLnsecsANDROID value = 0;
        const Presented& frame = pendingFrames_.front();
        if (frameTimestamps_(display_, surface_, frame.id, 1, &name, &value) != EGL_TRUE) {
            // Replaced in the queue: Android forgets such a frame.
            if (frame.target > 0) ++framesLost_;
            pendingFrames_.pop_front();
            continue;
        }
        if (value == EGL_TIMESTAMP_PENDING_ANDROID) break;
        if (value > 0) vsyncRef_ = int64_t(value);
        const RealSource& source = frame.source;
        if (value > 0 && source.stamp > 0 && source.takenNs >= source.stamp && frame.presentNs >= source.takenNs &&
            int64_t(value) >= frame.presentNs && int64_t(value) - source.stamp < 1000000000LL) {
            inStat_.add(double(source.takenNs - source.stamp) / 1e6);
            holdStat_.add(double(frame.presentNs - source.takenNs) / 1e6);
            showStat_.add(double(int64_t(value) - frame.presentNs) / 1e6);
            pathStat_.add(double(int64_t(value) - source.stamp) / 1e6);
        }
        if (frame.target > 0) {
            const bool late = value <= 0 || int64_t(value) - frame.target > frame.refreshNs / 2;
            if (value <= 0)
                ++framesLost_;
            else if (late)
                ++framesLate_;
            else
                ++framesOnTime_;
            const bool pushed = backlog_.shown(frame.target, value > 0 && late, frame.refreshNs);
            if (frame.first && !pushed) playout_.firstShown(late, frame.refreshNs, aheadMost_);
        }
        pendingFrames_.pop_front();
    }
}

// Frames of the window's own size use its default buffers, exactly as the game
// would: a fixed size stops the driver pre-rotating them for a rotated display,
// and the display hardware then shows the window black. Only scaled frames
// (resolution override) need an explicit size, which the compositor scales.
// Upscaled frames leave at the size they are upscaled to.
void Session::sizeWindow(int width, int height) {
    sizedScale_ = outputScale_.load();
    const int scaledWidth = int(sizedScale_ >> 8 & 0xffff), scaledHeight = int(sizedScale_ >> 24 & 0xffff);
    upscaling_ = (sizedScale_ & 0xff) != 0 && !upscaleFailed_ && scaledWidth >= width && scaledHeight >= height &&
                 (scaledWidth > width || scaledHeight > height);
    if (upscaling_) {
        FRAMEGEN_LOG(ANDROID_LOG_INFO, "Upscaling every shown frame, mode %d: %dx%d to %dx%d", int(sizedScale_ & 0xff),
                     width, height, scaledWidth, scaledHeight);
        width = scaledWidth;
        height = scaledHeight;
    }
    ANativeWindow_setBuffersGeometry(window_, 0, 0, 0);
    const int nativeWidth = ANativeWindow_getWidth(window_);
    const int nativeHeight = ANativeWindow_getHeight(window_);
    const bool fixed = width != nativeWidth || height != nativeHeight;
    if (fixed) ANativeWindow_setBuffersGeometry(window_, width, height, 0);
    FRAMEGEN_LOG(ANDROID_LOG_INFO, "Output %dx%d on a %dx%d window (%s buffers)", width, height, nativeWidth,
                 nativeHeight, fixed ? "fixed-size" : "default");
}

}  // namespace framegen
