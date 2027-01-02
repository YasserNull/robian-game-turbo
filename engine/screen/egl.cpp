// EGL windows: surfaces, swaps, swap intervals, display timestamps.
#include "internal.h"
#include "../shadermods/shadermods.h"

namespace robian::screen {
// Guards the window maps below and the measured sizes of their windows.
std::mutex registry;
static std::map<EglKey, std::shared_ptr<Window>> eglWindows;
static std::map<EglKey, std::shared_ptr<Pacer>> eglPacers;
static std::map<EglKey, EGLint> requestedSwapIntervals;
static std::set<EglKey> uncappedEglSurfaces;
std::map<VkSurfaceKHR, std::shared_ptr<Window>> vkWindows;
std::map<VkQueue, std::shared_ptr<Pacer>> vkPacers;
std::map<VkSwapchainKHR, std::weak_ptr<Window>> vkSwapchains;
std::map<VkSwapchainKHR, VkUpscaleTarget> vkUpscaleTargets;
bool rememberedGameSize(ANativeWindow* window, int& width, int& height) {
    std::lock_guard<std::mutex> lock(registry);
    auto found = gameSizes.find(window);
    const GameSize size = found != gameSizes.end() ? found->second : lastGameSize;
    if (size.width <= 0 || size.height <= 0) return false;
    width = size.width;
    height = size.height;
    return true;
}
// Caller holds |registry|. A size of 0 returns the window to its own size.
void rememberGameSize(ANativeWindow* window, int width, int height) {
    if (width <= 0 || height <= 0) {
        gameSizes.erase(window);
        lastGameSize = {0, 0};
        return;
    }
    lastGameSize = {width, height};
    // Windows are not reference-held here; keep the few a game uses.
    if (gameSizes.size() >= 8 && gameSizes.find(window) == gameSizes.end()) gameSizes.clear();
    gameSizes[window] = {width, height};
}
std::shared_ptr<Window> findEgl(EGLDisplay display, EGLSurface surface) {
    std::lock_guard<std::mutex> lock(registry);
    auto found = eglWindows.find({display, surface});
    return found == eglWindows.end() ? nullptr : found->second;
}
static bool hasEglExtension(const char* extensions, const char* target) {
    if (!extensions || !target || !*target) return false;
    const size_t length = std::strlen(target);
    const char* current = extensions;
    while ((current = std::strstr(current, target)) != nullptr) {
        const bool left = current == extensions || current[-1] == ' ';
        const bool right = current[length] == '\0' || current[length] == ' ';
        if (left && right) return true;
        current += length;
    }
    return false;
}
static bool recordUniqueDisplayTimestamp(int64_t timestamp) {
    if (timestamp <= 0) return false;
    std::lock_guard<std::mutex> lock(displayTimestampMutex);
    if (!recentDisplayTimestampSet.insert(timestamp).second) return false;
    recentDisplayTimestamps.push_back(timestamp);
    constexpr size_t maximumRememberedTimestamps = 512;
    while (recentDisplayTimestamps.size() > maximumRememberedTimestamps) {
        recentDisplayTimestampSet.erase(recentDisplayTimestamps.front());
        recentDisplayTimestamps.pop_front();
    }
    return true;
}
static void disableEglDisplayMetric(const std::shared_ptr<Window>& window, EGLDisplay display, EGLSurface surface) {
    if (!window) return;
    if (window->displayMetricSourceActive) {
        window->displayMetricSourceActive = false;
        setDisplayedSourceActive(false);
    }
    window->pendingDisplayFrames.clear();
    window->lastDisplayNs = window->displayReportNs = window->displayGapSum = window->displayGapMin =
        window->displayGapMax = 0;
    window->displayGapCount = window->displayedFrames = window->displayInvalid = 0;
    if (window->displayTimestampsEnabled && surfaceAttribEgl) {
        surfaceAttribEgl(display, surface, EGL_TIMESTAMPS_ANDROID, EGL_FALSE);
        window->displayTimestampsEnabled = false;
    }
}
static bool enableEglDisplayMetric(const std::shared_ptr<Window>& window, EGLDisplay display, EGLSurface surface) {
    if (!window || !fpsOverlayEnabled.load()) return false;
    if (!window->displayTimestampSupportChecked) {
        window->displayTimestampSupportChecked = true;
        const char* extensions = queryStringEgl ? queryStringEgl(display, EGL_EXTENSIONS) : nullptr;
        window->displayTimestampSupported =
            hasEglExtension(extensions, "EGL_ANDROID_get_frame_timestamps") && getNextFrameIdAndroid &&
            getFrameTimestampsAndroid && getFrameTimestampSupportedAndroid && surfaceAttribEgl &&
            getFrameTimestampSupportedAndroid(display, surface, EGL_DISPLAY_PRESENT_TIME_ANDROID) == EGL_TRUE;
        if (!window->displayTimestampSupported) {
            __android_log_print(
                ANDROID_LOG_INFO, "VirtualDisplayMetrics",
                "EGL display FPS unavailable: EGL_ANDROID_get_frame_timestamps or display-present timestamp unsupported");
        }
    }
    if (!window->displayTimestampSupported) return false;
    if (!window->displayTimestampsEnabled) {
        if (surfaceAttribEgl(display, surface, EGL_TIMESTAMPS_ANDROID, EGL_TRUE) != EGL_TRUE) {
            window->displayTimestampSupported = false;
            __android_log_print(ANDROID_LOG_WARN, "VirtualDisplayMetrics",
                                "EGL display FPS unavailable: enabling frame timestamps failed (eglError=0x%x)",
                                eglGetError());
            return false;
        }
        window->displayTimestampsEnabled = true;
    }
    if (!window->displayMetricSourceActive) {
        window->displayMetricSourceActive = true;
        setDisplayedSourceActive(true);
        __android_log_print(ANDROID_LOG_INFO, "VirtualDisplayMetrics", "EGL display-present timestamps active");
    }
    return true;
}
template <class Call>
EGLBoolean swapWithDisplayMetric(const std::shared_ptr<Window>& window, EGLDisplay display, EGLSurface surface,
                                 Call call) {
    EGLuint64KHR frameId = 0;
    const bool haveFrameId = window && window->displayTimestampsEnabled && getNextFrameIdAndroid &&
                             getNextFrameIdAndroid(display, surface, &frameId) == EGL_TRUE;
    const EGLBoolean result = call();
    if (!result || !haveFrameId || !window->displayMetricSourceActive) return result;

    window->pendingDisplayFrames.push_back(frameId);
    constexpr size_t maximumPendingFrames = 96;
    if (window->pendingDisplayFrames.size() > maximumPendingFrames) window->pendingDisplayFrames.pop_front();

    // Poll a small bounded number of older submissions. EGL reports PENDING
    // until presentation completes and INVALID when the compositor dropped it.
    // Never wait for the timestamp on the game's rendering thread.
    unsigned queried = 0;
    for (auto it = window->pendingDisplayFrames.begin(); it != window->pendingDisplayFrames.end() && queried < 2;) {
        EGLnsecsANDROID presentTime = EGL_TIMESTAMP_PENDING_ANDROID;
        const EGLint presentTimestamp = EGL_DISPLAY_PRESENT_TIME_ANDROID;
        const EGLBoolean queriedTimestamp =
            getFrameTimestampsAndroid(display, surface, *it, 1, &presentTimestamp, &presentTime);
        ++queried;
        if (queriedTimestamp != EGL_TRUE || presentTime != EGL_TIMESTAMP_PENDING_ANDROID) {
            if (queriedTimestamp == EGL_TRUE && recordUniqueDisplayTimestamp(presentTime)) {
                displayedPresents.fetch_add(1, std::memory_order_relaxed);
                ++window->displayedFrames;
                if (window->lastDisplayNs > 0 && presentTime > window->lastDisplayNs) {
                    const int64_t gap = presentTime - window->lastDisplayNs;
                    if (gap < 1000000000LL) {
                        window->displayGapSum += gap;
                        window->displayGapMin = window->displayGapCount ? std::min(window->displayGapMin, gap) : gap;
                        window->displayGapMax = std::max(window->displayGapMax, gap);
                        ++window->displayGapCount;
                    }
                }
                window->lastDisplayNs = std::max(window->lastDisplayNs, int64_t(presentTime));
            } else if (queriedTimestamp == EGL_TRUE && presentTime == EGL_TIMESTAMP_INVALID_ANDROID) {
                ++window->displayInvalid;
            }
            it = window->pendingDisplayFrames.erase(it);
        } else {
            ++it;
        }
    }
    const int64_t reportNow = nowNs();
    if (!window->displayReportNs) window->displayReportNs = reportNow;
    if (reportNow - window->displayReportNs >= 1000000000LL) {
        const double seconds = double(reportNow - window->displayReportNs) / 1e9;
        __android_log_print(
            ANDROID_LOG_INFO, "VirtualDisplayCadence",
            "api=GLES displayedFPS=%.1f gapAvgMs=%.2f gapMinMs=%.2f gapMaxMs=%.2f gapSamples=%u invalidTimestamp=%u",
            window->displayedFrames / seconds,
            window->displayGapCount ? window->displayGapSum / (1e6 * window->displayGapCount) : -1.0,
            window->displayGapCount ? window->displayGapMin / 1e6 : -1.0,
            window->displayGapCount ? window->displayGapMax / 1e6 : -1.0, window->displayGapCount,
            window->displayInvalid);
        window->displayReportNs = reportNow;
        window->displayGapSum = window->displayGapMin = window->displayGapMax = 0;
        window->displayGapCount = window->displayedFrames = window->displayInvalid = 0;
    }
    publishFpsIfDue();
    return result;
}
static void applyEglSwapInterval(EGLDisplay display, EGLSurface surface, bool force = false) {
    if (!swapIntervalEgl || surface == EGL_NO_SURFACE) return;
    const auto window = findEgl(display, surface);
    // Android's own UI follows the display; uncapped, a menu over the game stutters.
    if (!window || !window->gameWindow) return;
    EglKey key{display, surface};
    bool uncapped = bypassVsync.load();
    EGLint requested = 1;
    {
        std::lock_guard<std::mutex> lock(registry);
        auto found = requestedSwapIntervals.find(key);
        if (found != requestedSwapIntervals.end()) requested = found->second;
        bool wasUncapped = uncappedEglSurfaces.count(key) != 0;
        if ((!force && uncapped == wasUncapped) || (force && !uncapped && !wasUncapped)) return;
    }
    EGLBoolean result = swapIntervalEgl(display, uncapped ? 0 : requested);
    if (result == EGL_TRUE) {
        std::lock_guard<std::mutex> lock(registry);
        if (uncapped)
            uncappedEglSurfaces.insert(key);
        else
            uncappedEglSurfaces.erase(key);
        if (uncapped && !swapIntervalLogged.exchange(true))
            __android_log_print(
                ANDROID_LOG_INFO, "VirtualRender",
                "EGL swap interval 0 requested for FPS target; driver and game pacing can still limit submissions");
    } else {
        static std::atomic<bool> warned{false};
        if (!warned.exchange(true))
            __android_log_print(ANDROID_LOG_WARN, "VirtualRender",
                                "EGL swap interval change rejected; output may remain display paced");
    }
}
EGLBoolean selectedEglSwapInterval(EGLDisplay display, EGLint requested) {
    if (!swapIntervalEgl) return EGL_FALSE;
    if (framegen::onPresenterThread()) return swapIntervalEgl(display, requested);
    EGLSurface surface = eglGetCurrentSurface(EGL_DRAW);
    const auto window = surface != EGL_NO_SURFACE ? findEgl(display, surface) : nullptr;
    const bool tracked = window && window->gameWindow;
    EglKey key{display, surface};
    if (tracked) {
        std::lock_guard<std::mutex> lock(registry);
        requestedSwapIntervals[key] = requested;
    }
    bool uncapped = tracked && bypassVsync.load();
    EGLBoolean result = swapIntervalEgl(display, uncapped ? 0 : requested);
    if (tracked && result == EGL_TRUE) {
        std::lock_guard<std::mutex> lock(registry);
        if (uncapped)
            uncappedEglSurfaces.insert(key);
        else
            uncappedEglSurfaces.erase(key);
        if (uncapped && !swapIntervalLogged.exchange(true))
            __android_log_print(
                ANDROID_LOG_INFO, "VirtualRender",
                "EGL swap interval 0 requested for FPS target; driver and game pacing can still limit submissions");
    }
    return result;
}
// The real value, not the one reported to the game.
void rawInteger(GLenum name, GLint* data) {
    if (getIntegerGl)
        getIntegerGl(name, data);
    else if (getIntegerGl3)
        getIntegerGl3(name, data);
    else if (getIntegerGl1)
        getIntegerGl1(name, data);
    else
        glGetIntegerv(name, data);
}
// After eglMakeCurrent and each swap: while the current draw surface is an
// upscaled GLES window, the game's framebuffer 0 is the surface's redirect:
// it renders the reduced frame there, and the swap upscales it onto the
// window. The window's back buffer is never read, so a driver may store it
// pre-rotated (a landscape game on a portrait phone). Otherwise framebuffer
// 0 is the window again. Framebuffers of the game's own stay bound.
static void syncRedirect(EGLDisplay display, EGLSurface draw, const std::shared_ptr<Window>& window) {
    if (!bindGl) return;
    const bool wanted = window && !window->vulkan && !window->frameGen && !window->redirectFailed &&
                        window->upscale.load() && !window->upscaleBlocked.load() && window->width > 0 &&
                        window->height > 0;
    if (!wanted && !redirectFramebuffer && !virtual_blur::hasUpscaleRedirectsGles()) return;
    const bool previous = internalRendering;
    internalRendering = true;
    GLuint next = 0;
    if (wanted) {
        next =
            virtual_blur::upscaleRedirectGles(display, draw, window->width, window->height, window->upscaleMode.load());
        if (!next) window->redirectFailed = true;
    } else if (window) {
        virtual_blur::releaseUpscaleRedirectGles(draw);
    }
    GLint drawBinding = 0, readBinding = 0;
    rawInteger(GL_DRAW_FRAMEBUFFER_BINDING, &drawBinding);
    rawInteger(GL_READ_FRAMEBUFFER_BINDING, &readBinding);
    // Bound to the window, or to a redirect that no longer stands for it.
    auto stale = [next](GLint binding) {
        return GLuint(binding) != next && (binding == 0 || virtual_blur::isUpscaleRedirectGles(GLuint(binding)));
    };
    if (stale(drawBinding)) bindGl(GL_DRAW_FRAMEBUFFER, next);
    if (stale(readBinding)) bindGl(GL_READ_FRAMEBUFFER, next);
    redirectFramebuffer = next;
    internalRendering = previous;
}
// A redirect deleted with its surface or context no longer stands for framebuffer 0.
static void forgetDeletedRedirect() {
    if (!redirectFramebuffer) return;
    const bool previous = internalRendering;
    internalRendering = true;
    if (!virtual_blur::isUpscaleRedirectGles(redirectFramebuffer)) redirectFramebuffer = 0;
    internalRendering = previous;
}
EGLBoolean madeCurrentEgl(EGLDisplay display, EGLSurface draw, EGLSurface read, EGLContext context) {
    EGLBoolean result = makeCurrentEgl(display, draw, read, context);
    if (result == EGL_TRUE && context != EGL_NO_CONTEXT && !framegen::onPresenterThread() && !internalRendering) {
        bool first;
        {
            std::lock_guard<std::mutex> lock(diagMutex);
            first = diagContexts.insert(context).second;
        }
        if (first) {
            EGLint client = 0, width = 0, height = 0;
            eglQueryContext(display, context, EGL_CONTEXT_CLIENT_VERSION, &client);
            if (draw != EGL_NO_SURFACE && queryEgl) {
                queryEgl(display, draw, EGL_WIDTH, &width);
                queryEgl(display, draw, EGL_HEIGHT, &height);
            }
            const char* version = reinterpret_cast<const char*>(glGetString(GL_VERSION));
            const char* renderer = reinterpret_cast<const char*>(glGetString(GL_RENDERER));
            DIAG(
                "Render API: OpenGL ES %d context=%p owner=%s engine=%s version=\"%s\" gpu=\"%s\" surface=%dx%d window=%s",
                client, context, surfaceOwner(), engineName(), version ? version : "?", renderer ? renderer : "?",
                width, height,
                draw == EGL_NO_SURFACE   ? "none"
                : findEgl(display, draw) ? "tracked"
                                         : "offscreen/untracked");
        }
    }
    // Only windows with a reduced resolution can upscale.
    if (result == EGL_TRUE && context != EGL_NO_CONTEXT && draw != EGL_NO_SURFACE && requestedWidth.load() > 0 &&
        !framegen::onPresenterThread()) {
        auto window = findEgl(display, draw);
        if (window && !window->frameGen && window->upscaleEligible && !window->upscaleBlocked.load() &&
            !virtual_blur::currentContextSupportsGles3(display))
            window->stopUpscale("context is not GLES 3");
    }
    if (result == EGL_TRUE && !framegen::onPresenterThread() && !internalRendering) {
        if (context == EGL_NO_CONTEXT)
            redirectFramebuffer = 0;
        else if (requestedWidth.load() > 0)
            syncRedirect(display, draw, draw == EGL_NO_SURFACE ? nullptr : findEgl(display, draw));
    }
    if (result == EGL_TRUE && context != EGL_NO_CONTEXT && bypassVsync.load() && !framegen::onPresenterThread()) {
        applyEglSwapInterval(display, draw, true);
    }
    return result;
}
EGLBoolean contextDestroyed(EGLDisplay display, EGLContext context) {
    if (framegen::onPresenterThread()) return destroyContext(display, context);
    virtual_blur::releaseContext(context);
    {
        // Its GL objects go with the context.
        std::lock_guard<std::mutex> lock(resolveMutex);
        resolveTargets.erase(context);
    }
    forgetDeletedRedirect();
    EGLBoolean result = destroyContext(display, context);
    if (result) raster.forget(context);
    return result;
}
EGLBoolean queriedEgl(EGLDisplay d, EGLSurface s, EGLint attribute, EGLint* value) {
    EGLBoolean result = queryEgl(d, s, attribute, value);
    if (result && value && attribute == EGL_BUFFER_AGE_EXT && !framegen::onPresenterThread()) {
        // Post-processed frames replace the whole buffer, so no earlier
        // contents may be reused. The upscaler also overwrites the render region.
        if (virtual_blur::enabled() || virtual_blur::frameBlendEnabled() || virtual_blur::colorCorrectionEnabled() ||
            virtual_blur::antiAliasing() != virtual_blur::AntiAliasOff)
            *value = 0;
        else if (requestedWidth.load() > 0) {
            auto window = findEgl(d, s);
            if (window && window->upscale.load()) *value = 0;
        }
    }
    // A redirect resized by the game reports its new size from the next frame
    // on; the game checks it at once, as it does on its own window.
    if (result && value && (attribute == EGL_WIDTH || attribute == EGL_HEIGHT) && !passThrough()) {
        if (auto window = findEgl(d, s)) {
            if (window->upscale.load() && window->width > 0 && window->height > 0) {
                // The upscaled window keeps its full-size buffer, but the game
                // must size its render targets for the reduced resolution, as
                // it does without the upscaler. Otherwise it renders at the
                // display size and only its final draw is reduced.
                *value = attribute == EGL_WIDTH ? window->width : window->height;
            } else if (window->frameGen) {
                const int w = window->gameWidth.load(), h = window->gameHeight.load();
                if (w > 0 && h > 0) *value = attribute == EGL_WIDTH ? w : h;
                if (sizeLog())
                    __android_log_print(ANDROID_LOG_INFO, "VirtualFrameGen", "Game queried surface %s: %d",
                                        attribute == EGL_WIDTH ? "width" : "height", *value);
            }
        }
    }
    return result;
}
int32_t changedGeometry(ANativeWindow* window, int32_t width, int32_t height, int32_t format) {
    // The presenter sizes the real window itself.
    if (framegen::onPresenterThread()) return geometry(window, width, height, format);
    std::lock_guard<std::mutex> lock(registry);
    auto resize = [&](const std::shared_ptr<Window>& tracked, int32_t& result) {
        if (tracked->native != window) return false;
        // A redirected game resizes the buffers it renders into, never the
        // window the presenter owns.
        if (tracked->frameGen) {
            result = tracked->targetGeometry(tracked->width > 0 ? tracked->width : width,
                                             tracked->width > 0 ? tracked->height : height, format);
            if (tracked->width <= 0 && result == 0) {
                const bool reset = width <= 0 || height <= 0;
                tracked->gameWidth = reset ? 0 : width;
                tracked->gameHeight = reset ? 0 : height;
                rememberGameSize(window, width, height);
            }
            return true;
        }
        if (tracked->width <= 0) return false;
        if (tracked->fullBuffers())
            result = geometry(window, tracked->sourceWidth, tracked->sourceHeight, format);
        else
            result = geometry(window, tracked->width, tracked->height, format);
        return true;
    };
    int32_t result = 0;
    for (const auto& entry : eglWindows)
        if (resize(entry.second, result)) {
            if (sizeLog())
                __android_log_print(ANDROID_LOG_INFO, "VirtualFrameGen",
                                    "Game set %dx%d on its surface window %p (result %d)", width, height, window,
                                    result);
            return result;
        }
    for (const auto& entry : vkWindows)
        if (resize(entry.second, result)) return result;
    result = geometry(window, width, height, format);
    if (presenterWanted()) {
        // Set between two redirected surfaces: the next redirect starts at it.
        if (result == 0) rememberGameSize(window, width, height);
        // Set through another handle of the window the game renders to: with
        // a single redirect, it is that one.
        std::shared_ptr<Window> only;
        int redirects = 0;
        for (const auto& entry : eglWindows)
            if (entry.second->frameGen && !entry.second->width) {
                only = entry.second;
                ++redirects;
            }
        for (const auto& entry : vkWindows)
            if (entry.second->frameGen && !entry.second->width) {
                only = entry.second;
                ++redirects;
            }
        if (redirects == 1 && result == 0) {
            only->targetGeometry(width, height, format);
            const bool reset = width <= 0 || height <= 0;
            only->gameWidth = reset ? 0 : width;
            only->gameHeight = reset ? 0 : height;
        }
        if (sizeLog())
            __android_log_print(ANDROID_LOG_INFO, "VirtualFrameGen",
                                "Game set %dx%d on window %p (redirects %d, result %d)", width, height, window,
                                redirects, result);
    }
    return result;
}
template <class Call>
EGLSurface created(EGLDisplay display, EGLConfig config, ANativeWindow* window, Call call) {
    if (!window || framegen::onPresenterThread()) return call(window);
    nextLiveConfigCheckNs = 0;
    refreshLiveConfig();
    auto tracked = std::make_shared<Window>(window, !onHwuiRenderThread());
    tracked->eglConfig = config;
    EGLint visual = 0;
    if (!eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &visual) || visual <= 0)
        visual = WINDOW_FORMAT_RGBA_8888;
    tracked->redirectFormat = visual;
    // Frame generation must be on when the surface is created, or have been on
    // before; the level and on/off then apply live.
    if (presenterWanted()) tracked->startFrameGen();
    tracked->apply();
    EGLSurface surface = EGL_NO_SURFACE;
    if (tracked->frameGen) {
        surface = call(framegen::sessionWindow(tracked->frameGen));
        if (surface == EGL_NO_SURFACE) {
            __android_log_print(ANDROID_LOG_WARN, "VirtualFrameGen",
                                "EGL surface on the redirect failed (0x%x); presenting directly", eglGetError());
            framegen::destroySession(tracked->frameGen);
            tracked->syncUpscale();
            tracked->apply();
        }
    }
    if (surface == EGL_NO_SURFACE) surface = call(window);
    if (surface != EGL_NO_SURFACE) {
        tracked->apply();
        std::lock_guard<std::mutex> lock(registry);
        eglWindows[{display, surface}] = tracked;
        DIAG("EGL window surface owner=%s engine=%s window=%dx%d (as created) buffer=%dx%d resolution=%dx%d",
             surfaceOwner(), engineName(), tracked->sourceWidth, tracked->sourceHeight, tracked->bufferWidth(),
             tracked->bufferHeight(), tracked->width, tracked->height);
        __android_log_print(
            ANDROID_LOG_INFO, "VirtualRender",
            "EGL window buffer requested=%dx%d render=%dx%d upscaler=%d frameGen=%d window=%p game=%dx%d",
            tracked->bufferWidth(), tracked->bufferHeight(), tracked->width, tracked->height,
            tracked->frameGen         ? tracked->outputScale().mode
            : tracked->upscale.load() ? upscalerMode.load()
                                      : 0,
            tracked->frameGen ? 1 : 0, window, tracked->gameWidth.load(), tracked->gameHeight.load());
    } else {
        framegen::destroySession(tracked->frameGen);
    }
    return surface;
}
EGLSurface createdEgl(EGLDisplay d, EGLConfig c, EGLNativeWindowType w, const EGLint* a) {
    c = virtual_msaa::config(d, c);
    return created(d, c, w, [&](ANativeWindow* target) { return createEgl(d, c, target, a); });
}
EGLSurface createdPlatform(EGLDisplay d, EGLConfig c, void* w, const EGLAttrib* a) {
    c = virtual_msaa::config(d, c);
    return created(d, c, static_cast<ANativeWindow*>(w),
                   [&](ANativeWindow* target) { return createPlatform(d, c, target ? target : w, a); });
}
EGLSurface createdPlatformExt(EGLDisplay d, EGLConfig c, void* w, const EGLint* a) {
    c = virtual_msaa::config(d, c);
    return created(d, c, static_cast<ANativeWindow*>(w),
                   [&](ANativeWindow* target) { return createPlatformExt(d, c, target ? target : w, a); });
}
EGLBoolean destroyedEgl(EGLDisplay d, EGLSurface s) {
    if (framegen::onPresenterThread()) return destroyEgl(d, s);
    auto window = findEgl(d, s);
    std::unique_lock<std::mutex> renderLock;
    if (window) renderLock = std::unique_lock<std::mutex>(window->renderMutex);
    if (!destroyEgl(d, s)) return EGL_FALSE;
    if (window) {
        window->displayTimestampsEnabled = false;
        disableEglDisplayMetric(window, d, s);
        // The game no longer renders into the redirect: stop presenting.
        framegen::destroySession(window->frameGen);
    }
    virtual_blur::releaseSurface(d, s);
    forgetDeletedRedirect();
    std::lock_guard<std::mutex> lock(registry);
    eglWindows.erase({d, s});
    eglPacers.erase({d, s});
    requestedSwapIntervals.erase({d, s});
    uncappedEglSurfaces.erase({d, s});
    return EGL_TRUE;
}
static thread_local bool swapping = false;
// Whether the system asks for |window|'s buffers rotated 90 degrees (a
// landscape surface on a portrait panel): drivers may then store them
// pre-rotated. Unknown counts as rotated.
static bool rotatedWindow(ANativeWindow* window) {
    using Query = int (*)(const ANativeWindow*, int, int*);
    static Query query = [] {
        void* library = dlopen("libnativewindow.so", RTLD_NOW | RTLD_NOLOAD);
        if (!library) library = dlopen("libnativewindow.so", RTLD_NOW);
        return library ? reinterpret_cast<Query>(dlsym(library, "ANativeWindow_query")) : nullptr;
    }();
    constexpr int kTransformHint = 8;  // NATIVE_WINDOW_TRANSFORM_HINT
    constexpr int kRotate90 = 0x04;    // NATIVE_WINDOW_TRANSFORM_ROT_90
    int hint = 0;
    if (!query || query(window, kTransformHint, &hint) != 0) return true;
    return (hint & kRotate90) != 0;
}

template <class Call>
EGLBoolean swapped(EGLDisplay d, EGLSurface s, Call call) {
    if (swapping || framegen::onPresenterThread()) return call(false);
    // The game's frame ends here; what the engine draws from here on is not the game's.
    robian::render_log::frameEnd("egl");
    robian::render_log::Mute logMute;
    refreshLiveConfig();
    robian::shader_mods::frame();
    auto window = findEgl(d, s);
    if (window && !window->gameWindow) {
        window->followWindowSize();
        // Reduced ones are redrawn whole: their damage is in the window's own pixels.
        if (window->overGame()) return call(window->width > 0);
    }
    swapping = true;
    std::unique_lock<std::mutex> renderLock;
    if (window) renderLock = std::unique_lock<std::mutex>(window->renderMutex);

    // A mod's passes first: they are part of the game's picture.
    const bool modded = robian::shader_mods::wantsFrame() && eglGetCurrentDisplay() == d &&
                        eglGetCurrentSurface(EGL_DRAW) == s && (window ? window->gameWindow : !onHwuiRenderThread());
    if (modded) {
        EGLint width = 0, height = 0;
        if (redirectFramebuffer && window) {
            width = window->width;
            height = window->height;
        } else {
            const auto query = queryEgl ? queryEgl : eglQuerySurface;  // the game is told another size
            query(d, s, EGL_WIDTH, &width);
            query(d, s, EGL_HEIGHT, &height);
        }
        robian::shader_mods::finish(redirectFramebuffer, width, height);
    }

    // Upscale first (anti-aliasing runs on its smaller input): color correction and motion
    // blur then work on the full-size image. Frame generation works on the game's own
    // size and upscales what it shows.
    bool upscaled = false;
    if (window && window->upscale.load() && eglGetCurrentDisplay() == d && eglGetCurrentSurface(EGL_DRAW) == s &&
        eglGetCurrentContext() != EGL_NO_CONTEXT) {
        internalRendering = true;
        upscaled = virtual_blur::drawUpscaleGles(d, s, window->width, window->height, window->upscaleMode.load(),
                                                 rotatedWindow(window->native));
        internalRendering = false;
        if (!upscaled) window->stopUpscale("upscale pass unavailable");
    }
    if (window) {
        window->syncUpscale();
        window->followWindowSize();
    }

    std::shared_ptr<Pacer> fallbackPacer;
    Pacer* pacer = window ? &window->pacer : nullptr;
    if (window) {
        window->apply();
    } else if (s != EGL_NO_SURFACE) {
        std::lock_guard<std::mutex> lock(registry);
        auto& entry = eglPacers[{d, s}];
        if (!entry) entry = std::make_shared<Pacer>();
        fallbackPacer = entry;
        pacer = fallbackPacer.get();
    }

    // With frame generation, motion blur and frame blending apply to what
    // the presenter shows (presenterEffects): on the game's frames they
    // would smear the images the motion is estimated from. Color correction
    // is part of the presenter's own draws (framegen::setColorCorrection).
    const bool outputEffects = !(window && window->frameGen);
    const bool blur = outputEffects && virtual_blur::enabled();
    const bool frameBlend = outputEffects && virtual_blur::frameBlendEnabled();
    const bool colorCorrection = outputEffects && virtual_blur::colorCorrectionEnabled();
    const bool antiAlias = !upscaled && virtual_blur::antiAliasing() != virtual_blur::AntiAliasOff;
    const bool sameReadAndDraw = (blur || frameBlend || colorCorrection || antiAlias) && eglGetCurrentDisplay() == d &&
                                 eglGetCurrentSurface(EGL_DRAW) == s && eglGetCurrentSurface(EGL_READ) == s;
    const EGLContext context = sameReadAndDraw ? eglGetCurrentContext() : EGL_NO_CONTEXT;
    const bool scaledWindow = window && window->width > 0 && window->height > 0;

    // The real-frame cap. Frame generation paces its own output.
    if (pacer) pacer->wait();
    const bool holds = lowLatency.load() && window && window->gameWindow && eglGetCurrentContext() != EGL_NO_CONTEXT;
    if (holds) {
        if (!pacer->marks) pacer->marks = std::make_unique<robian::GlesMarks>(d);
        pacer->handing(*pacer->marks, 0);
    }
    applyEglSwapInterval(d, s);
    if (context != EGL_NO_CONTEXT) {
        // Without a known window, assume it may be stored rotated.
        const bool rotated = window ? rotatedWindow(window->native) : true;
        internalRendering = true;
        if (antiAlias) virtual_blur::drawAntiAliasGles(d, s, rotated);
        if (frameBlend) virtual_blur::drawFrameBlendGles(d, s, rotated);
        if (blur) virtual_blur::drawGles(d, s);
        // Last, as the presenter and Vulkan have it: the effects before it see the game's own colors.
        if (colorCorrection) virtual_blur::drawColorCorrectionGles(d, s, rotated);
        internalRendering = false;
    }

    EGLBoolean result;
    if (window && window->frameGen) {
        // The frame goes to the presenter; the window's display metric does not apply.
        disableEglDisplayMetric(window, d, s);
        const auto session = window->frameGen;
        const int64_t swapStart = nowNs();
        result = call(modded || sameReadAndDraw || scaledWindow);
        renderLock.unlock();
        if (result) {
            framegen::sourceQueued(session);
            framegen::sourceWaits(session, 0, nowNs() - swapStart);
        }
    } else {
        if (!enableEglDisplayMetric(window, d, s)) disableEglDisplayMetric(window, d, s);
        result = swapWithDisplayMetric(window, d, s, [&] { return call(modded || sameReadAndDraw || scaledWindow); });
    }
    if (result) recordFps(false);
    // The upscaler switched on or off, or the render size changed, with this frame.
    if (window && requestedWidth.load() > 0 && eglGetCurrentDisplay() == d && eglGetCurrentSurface(EGL_DRAW) == s &&
        eglGetCurrentContext() != EGL_NO_CONTEXT)
        syncRedirect(d, s, window);
    if (holds && result)
        pacer->hold(*pacer->marks);
    else if (pacer && pacer->marks)
        pacer->release();
    swapping = false;
    // The swap worked: no error of the engine's own queries may be left for the
    // caller. Android's UI renderer aborts the app on one.
    if (result) eglGetError();
    return result;
}

EGLBoolean swappedEgl(EGLDisplay d, EGLSurface s) {
    return swapped(d, s, [&](bool) { return swapEgl(d, s); });
}
template <class Swap>
EGLBoolean swappedWithDamage(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint count, Swap swap) {
    return swapped(d, s, [&](bool fullDamage) {
        EGLint full[4] = {};
        // The real buffer size: the game is told a reduced one while upscaling.
        auto query = queryEgl ? queryEgl : eglQuerySurface;
        if (fullDamage && query(d, s, EGL_WIDTH, &full[2]) && query(d, s, EGL_HEIGHT, &full[3]) && full[2] > 0 &&
            full[3] > 0) {
            return swap(d, s, full, 1);
        }
        return swap(d, s, rects, count);
    });
}
EGLBoolean damagedKhr(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint count) {
    return swappedWithDamage(d, s, rects, count, swapDamageKhr);
}
EGLBoolean damagedExt(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint count) {
    return swappedWithDamage(d, s, rects, count, swapDamageExt);
}
}  // namespace robian::screen
