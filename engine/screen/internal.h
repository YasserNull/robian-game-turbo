// Internal state and helpers of the screen code (engine/screen/*.cpp).
// Not part of the engine's API: engine/screen.h is.
#pragma once
#include "../screen.h"
#include "../engine.h"
#include "../low_latency.h"
#include "../texture.h"
#include "../msaa.h"
#include "../scenecapture/scenecapture.h"
#include "../scenecapture/vulkan.h"
#include "../gles_raster.h"
#include "../effects/effects.h"
#include "../effects/frame_rate_limits.h"
#include "../framegen/framegen.h"
#include "../framegen/switches.h"
#include "../recorder/recorder.h"
#include "../hook.h"
#include "../renderlog/renderlog.h"
#include "../shadermods/shadermods.h"
#include <android/configuration.h>
#include <android/log.h>
#include <android/native_window.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <vulkan/vulkan.h>
#include <vulkan/vulkan_android.h>
#include <dlfcn.h>
#include <atomic>
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstring>
#include <map>
#include <set>
#include <deque>
#include <unordered_set>
#include <memory>
#include <vector>
#include <mutex>
#include <time.h>
#include <fstream>
#include <sstream>
#include <string>
#include <cstdlib>
#include <cstdio>
#include <unistd.h>
#include <sys/prctl.h>
#include <link.h>
#include <thread>
#include <cctype>
#include <android/input.h>

namespace robian::screen {
// Game windows go through frame generation's presenter when generation is or
// was on, and while the screen recorder is on: it records the presenter's
// frames, which with generation off are the game's own (x1).
inline bool presenterWanted() { return framegen::used() || robian::recorder::wanted(); }
extern std::atomic<int> requestedWidth, requestedHeight;
extern std::atomic<bool> androidUiReduced;
// VIRTUAL_TOUCH_SENSITIVITY: the swipe adjustment, -5 to 10, that Java touches take.
extern std::atomic<int> touchSensitivity;
extern std::atomic<int> realDisplayWidth, realDisplayHeight;
extern std::atomic<int> upscalerMode;
extern std::atomic<bool> lowLatency;
extern std::atomic<int64_t> interval;
extern std::atomic<float> physicalMaxRefreshRate;
extern std::atomic<float> configuredDisplayRate;
extern std::atomic<bool> bypassVsync;
extern std::string liveConfigPath;
extern std::atomic<int64_t> nextLiveConfigCheckNs;
extern std::atomic<bool> swapIntervalLogged;
extern std::atomic<bool> fpsOverlayEnabled;
extern std::atomic<uint64_t> displayedPresents;
extern std::mutex displayTimestampMutex;
extern std::deque<int64_t> recentDisplayTimestamps;
extern std::unordered_set<int64_t> recentDisplayTimestampSet;
extern robian::engine::FpsPublisher fpsPublisher;
int64_t nowNs();
void publishFpsIfDue();
extern std::atomic<int64_t> presentedFrameCount;
void recordFps(bool generated);
void recordGeneratedFrame();
void presenterEffects(EGLDisplay display, EGLSurface surface, int64_t intervalNs);
void presenterEffectsRelease(EGLDisplay display, EGLSurface surface, EGLContext context);
void setDisplayedSourceActive(bool active);
float displayCeilingHz();
void applyConfig(std::istream& input);
void refreshLiveConfig();
extern thread_local bool internalRendering;
using Geometry = decltype(&ANativeWindow_setBuffersGeometry);
extern Geometry geometry;
using SetWindowFrameRate = int32_t (*)(ANativeWindow*, float, int8_t);
extern SetWindowFrameRate setWindowFrameRate;
extern decltype(&eglCreateWindowSurface) createEgl;
extern PFNEGLCREATEPLATFORMWINDOWSURFACEPROC createPlatform;
extern PFNEGLCREATEPLATFORMWINDOWSURFACEEXTPROC createPlatformExt;
extern decltype(&eglDestroySurface) destroyEgl;
extern decltype(&eglDestroyContext) destroyContext;
extern decltype(&eglMakeCurrent) makeCurrentEgl;
extern decltype(&eglSwapInterval) swapIntervalEgl;
extern decltype(&eglQuerySurface) queryEgl;
extern decltype(&eglQueryString) queryStringEgl;
extern decltype(&eglSurfaceAttrib) surfaceAttribEgl;
extern decltype(&glViewport) viewportGl;
extern decltype(&glScissor) scissorGl;
extern decltype(&glBindFramebuffer) bindGl;
extern decltype(&glGetIntegerv) getIntegerGl, getIntegerGl1, getIntegerGl3;
// glInvalidateFramebuffer and glDiscardFramebufferEXT.
using InvalidateFramebuffer = void(GL_APIENTRYP)(GLenum, GLsizei, const GLenum*);
extern thread_local GLuint redirectFramebuffer;
extern robian::GlesRaster raster;
extern decltype(&eglGetCurrentDisplay) currentDisplay;
extern decltype(&eglGetCurrentSurface) currentSurface;
extern decltype(&eglSwapBuffers) swapEgl;
extern PFNEGLSWAPBUFFERSWITHDAMAGEKHRPROC swapDamageKhr;
extern PFNEGLSWAPBUFFERSWITHDAMAGEEXTPROC swapDamageExt;
extern PFNEGLGETNEXTFRAMEIDANDROIDPROC getNextFrameIdAndroid;
extern PFNEGLGETFRAMETIMESTAMPSANDROIDPROC getFrameTimestampsAndroid;
extern PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC getFrameTimestampSupportedAndroid;
extern PFN_vkCreateAndroidSurfaceKHR createVk;
extern PFN_vkDestroySurfaceKHR destroyVk;
extern PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR capsVk;
extern PFN_vkGetPhysicalDeviceSurfaceCapabilities2KHR caps2Vk;
extern PFN_vkCreateSwapchainKHR swapchainVk;
extern PFN_vkQueuePresentKHR presentVk;
extern PFN_vkAcquireNextImageKHR acquireVk;
extern thread_local int64_t lastAcquireNs;
int64_t nowNs();
struct Pacer {
    std::mutex mutex;
    int64_t next = 0;
    robian::LowLatency latency;
    std::unique_ptr<robian::GlesMarks> marks;  // of a GLES window
    int64_t loggedNs = 0;

    // VIRTUAL_LOW_LATENCY: before the game's frame goes out, and after.
    template <class Marks>
    void handing(Marks& marker, int64_t waitedNs) {
        std::lock_guard<std::mutex> lock(mutex);
        latency.handing(marker, nowNs(), waitedNs);
    }
    template <class Marks>
    void hold(Marks& marker) {
        std::lock_guard<std::mutex> lock(mutex);
        latency.frame(marker, nowNs);
        const int64_t now = nowNs();
        if (now - loggedNs < 5000000000LL) return;
        if (loggedNs > 0 && latency.frames > 0)
            __android_log_print(
                ANDROID_LOG_INFO, "VirtualLatency",
                "Low latency: held %.1f ms a frame, GPU %.1f ms, game %.1f ms, margin %.1f ms, late %d of %d%s",
                double(latency.heldNs) / 1e6 / latency.frames, double(latency.gpuNs) / 1e6, double(latency.cpuNs) / 1e6,
                double(latency.marginNs) / 1e6, latency.late, latency.frames, latency.paused ? ", paused" : "");
        loggedNs = now;
        latency.clear();
    }
    void release() {
        std::lock_guard<std::mutex> lock(mutex);
        latency = {};
        marks.reset();
        loggedNs = 0;
    }

    void wait() {
        int64_t step = interval.load();
        if (!step) return;
        std::lock_guard<std::mutex> lock(mutex);
        int64_t now = nowNs();
        if (next > now) {
            timespec deadline{time_t(next / 1000000000LL), long(next % 1000000000LL)};
            while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &deadline, nullptr) == EINTR) {}
        }
        // Use actual wake time so scheduler delays cannot cause a burst above the cap.
        next = nowNs() + step;
    }
};
// Buffer size a game set on a window while frame generation is on, kept per
// window across the game's surfaces. Unity sets its scaled size and then
// recreates its EGL surface: the size went to the old redirect (or to the
// window, which the presenter resizes), so each new redirect starts from it.
// Guarded by |registry|.
struct GameSize {
    int width, height;
};
extern std::map<ANativeWindow*, GameSize> gameSizes;
extern GameSize lastGameSize;
bool sizeLog();
bool rememberedGameSize(ANativeWindow* window, int& width, int& height);
void rememberGameSize(ANativeWindow* window, int width, int height);
bool onHwuiRenderThread();
// ---- Diagnostics: one-time lines under the "VirtualDiag" tag that say how a
// game draws (engine, API, sizes) and takes input, so a failure can be placed.
#define DIAG(...) __android_log_print(ANDROID_LOG_INFO, "VirtualDiag", __VA_ARGS__)

const char* engineName();
const char* surfaceOwner();
extern std::mutex diagMutex;
extern std::set<EGLContext> diagContexts;
extern std::map<EGLContext, int> diagViewports;
extern std::atomic<int> diagViewportQueries;
int ownWidth(ANativeWindow* window);
int ownHeight(ANativeWindow* window);
extern std::atomic<bool> nativeActivity;
extern std::atomic<int> displayDensity;
extern std::atomic<bool> densityFollowsSize, touchesInWindowPixels;
extern decltype(&AConfiguration_getDensity) configurationDensity;
int32_t gotConfigurationDensity(AConfiguration* configuration);
extern decltype(&ANativeWindow_getWidth) windowWidthOriginal;
extern decltype(&ANativeWindow_getHeight) windowHeightOriginal;
int32_t gotWindowWidth(ANativeWindow* window);
int32_t gotWindowHeight(ANativeWindow* window);
bool shownAtScreenSize(int& width, int& height);
bool coversScreen(int width, int height);
extern decltype(&setenv) setenvOriginal;
int setEnvironment(const char* name, const char* value, int overwrite);
extern std::atomic<float> touchScaleX, touchScaleY;
void observeGameSpace(int gameW, int gameH, int reducedW, int reducedH, int sourceW, int sourceH, const char* api);
extern decltype(&AMotionEvent_getX) motionX;
extern decltype(&AMotionEvent_getY) motionY;
extern decltype(&AMotionEvent_getRawX) motionRawX;
extern decltype(&AMotionEvent_getRawY) motionRawY;
extern decltype(&AMotionEvent_getHistoricalX) motionHistoricalX;
extern decltype(&AMotionEvent_getHistoricalY) motionHistoricalY;
extern decltype(&AMotionEvent_getHistoricalRawX) motionHistoricalRawX;
extern decltype(&AMotionEvent_getHistoricalRawY) motionHistoricalRawY;
float gotMotionX(const AInputEvent* e, size_t i);
float gotMotionY(const AInputEvent* e, size_t i);
float gotMotionRawX(const AInputEvent* e, size_t i);
float gotMotionRawY(const AInputEvent* e, size_t i);
float gotHistoricalX(const AInputEvent* e, size_t i, size_t h);
float gotHistoricalY(const AInputEvent* e, size_t i, size_t h);
float gotHistoricalRawX(const AInputEvent* e, size_t i, size_t h);
float gotHistoricalRawY(const AInputEvent* e, size_t i, size_t h);
extern decltype(&AMotionEvent_getAxisValue) motionAxisValue;
extern decltype(&AMotionEvent_getHistoricalAxisValue) motionHistoricalAxisValue;
float gotAxisValue(const AInputEvent* e, int32_t axis, size_t i);
float gotHistoricalAxisValue(const AInputEvent* e, int32_t axis, size_t i, size_t h);
extern decltype(&AInputQueue_finishEvent) inputQueueFinishEvent;
void finishedInputEvent(AInputQueue* queue, AInputEvent* event, int handled);
extern decltype(&AInputQueue_getEvent) inputQueueGetEvent;
int32_t gotInputEvent(AInputQueue* queue, AInputEvent** event);
extern std::mutex registry;
struct Window {
    ANativeWindow* native;
    int width, height, sourceWidth, sourceHeight;
    EGLConfig eglConfig = EGL_NO_CONFIG_KHR;
    std::mutex renderMutex;
    // Frame generation redirect: the game renders into the session's
    // window and the session presents to |native|.
    std::shared_ptr<framegen::Session> frameGen;
    // Buffer size the game renders at on a redirected window (0 = the
    // window's own): the redirect's buffers and its EGL surface have it.
    // ANativeWindow_getWidth/getHeight keep answering with the window's own
    // size, as on Android, where they report the consumer's default size
    // whatever buffer size was set: Unity maps touches with it. Only a
    // NativeActivity game is told the reduced one (gotWindowWidth).
    std::atomic<int> gameWidth{0}, gameHeight{0};
    // Pixel format of the redirect's buffers for a GLES game (0 = the
    // driver's). A size set with format 0 resets a window to its default
    // format, and the redirect's default is the reader's private one, which
    // the driver may allocate as YUV: a GLES config without a native visual
    // (wgpu's, Minecraft through Starling) then rendered into it and the
    // screen showed solid green.
    int32_t redirectFormat = 0;
    int32_t targetGeometry(int32_t width, int32_t height, int32_t format) const {
        return geometry ? geometry(target(), width, height, frameGen && format == 0 ? redirectFormat : format) : -1;
    }
    Pacer pacer;
    std::deque<EGLuint64KHR> pendingDisplayFrames;
    bool displayTimestampSupportChecked = false;
    bool displayTimestampSupported = false;
    bool displayTimestampsEnabled = false;
    bool displayMetricSourceActive = false;
    int64_t lastDisplayNs = 0, displayReportNs = 0, displayGapSum = 0, displayGapMin = 0, displayGapMax = 0;
    unsigned displayGapCount = 0, displayedFrames = 0, displayInvalid = 0;
    std::mutex frameRateMutex;
    float hintedFrameRate = 0.f;
    int64_t lastFrameRateHintNs = 0;
    // With an upscaler the window keeps its full-size buffer: the game
    // rasterizes into a reduced region of it and the swap hook upscales that
    // region. With frame generation its presenter upscales what it shows and
    // this stays off. Otherwise the buffer itself is reduced and the compositor scales.
    // Either way the game is told the reduced size and sizes its rendering by
    // it: GLES through eglQuerySurface (see fullBuffers), Vulkan through the
    // surface's extent while its swapchain images have the full size.
    std::atomic<bool> upscale{false};
    const bool vulkan;
    // A game window rendered at a reduced size: the upscaler can be switched
    // on and off for it while the game runs.
    bool upscaleEligible = false;
    // Set when the context or the pass cannot upscale; stays off for this window.
    std::atomic<bool> upscaleBlocked{false};
    // Mode of the pass. Kept while switching off so the last full-size frame
    // is still upscaled.
    std::atomic<int> upscaleMode{virtual_blur::UpscaleOff};
    // A game's window, not the Android UI's (HWUI): its drawing size is its touch space.
    const bool gameWindow;
    // The window's own size when it was last measured.
    int measuredWidth = 0, measuredHeight = 0;
    // No redirect could be made for this window: its back buffer is copied.
    bool redirectFailed = false;
    Window(ANativeWindow* value, bool upscaleCandidate, bool vulkanWindow = false)
        : native(value), vulkan(vulkanWindow), gameWindow(upscaleCandidate) {
        ANativeWindow_acquire(native);
        gameWindows += gameWindow;
        measure(ownWidth(native), ownHeight(native));
        upscaleMode = upscalerMode.load();
        upscale = upscaleEligible && upscaleMode.load() != virtual_blur::UpscaleOff;
    }
    void measure(int ownW, int ownH) {
        measuredWidth = ownW;
        measuredHeight = ownH;
        sourceWidth = ownW;
        sourceHeight = ownH;
        width = requestedWidth.load();
        height = requestedHeight.load();
        if ((sourceWidth > sourceHeight) != (width > height)) std::swap(width, height);
        // A surface sized to the reduced resolution is shown at screen size.
        shownAtScreenSize(sourceWidth, sourceHeight);
        if (sourceWidth > 0 && sourceHeight > 0 && !coversScreen(sourceWidth, sourceHeight)) width = height = 0;
        if (!gameWindow && !androidUiReduced.load()) width = height = 0;
        upscaleEligible = gameWindow && width > 0 && height > 0 && sourceWidth > 0 && sourceHeight > 0 &&
                          width <= sourceWidth && height <= sourceHeight &&
                          (width < sourceWidth || height < sourceHeight);
    }
    // Windows of this process a game draws into itself.
    static inline std::atomic<int> gameWindows{0};
    // A dialog, menu or toast of the Android UI over the game, or a view layer as
    // large as the screen while the game draws into a surface of its own. Its frames
    // are not the game's: not counted, not capped, and shown without effects.
    bool overGame() const {
        return !gameWindow && sourceWidth > 0 && sourceHeight > 0 &&
               (gameWindows.load() > 0 || !coversScreen(sourceWidth, sourceHeight));
    }
    // A window resized or rotated since it was measured (a game that
    // creates its surface before turning to landscape, a dialog that grows):
    // the reduced size and the upscaler follow from the next frame on, and so
    // do the buffers of a redirect, which nothing else resizes.
    void followWindowSize() {
        const int ownW = ownWidth(native), ownH = ownHeight(native);
        if (ownW <= 0 || ownH <= 0 || (ownW == measuredWidth && ownH == measuredHeight)) return;
        const int oldWidth = sourceWidth, oldHeight = sourceHeight;
        {
            std::lock_guard<std::mutex> lock(registry);
            measure(ownW, ownH);
        }
        if (frameGen) {
            // Unless the game chose a size itself: it sets the next one too.
            if (width > 0 && height > 0)
                targetGeometry(width, height, 0);
            else if (gameWidth.load() <= 0)
                targetGeometry(ownW, ownH, 0);
            framegen::setOutputScale(frameGen, outputScale());
            __android_log_print(ANDROID_LOG_INFO, "VirtualFrameGen",
                                "Window %p resized %dx%d -> %dx%d, redirect render=%dx%d", native, oldWidth, oldHeight,
                                sourceWidth, sourceHeight, width, height);
            return;
        }
        const int mode = upscalerMode.load();
        if (upscaleEligible && mode != virtual_blur::UpscaleOff && !upscaleBlocked.load()) upscaleMode = mode;
        upscale = upscaleEligible && !upscaleBlocked.load() && mode != virtual_blur::UpscaleOff;
        if (width <= 0 || height <= 0) {
            // No longer reduced: the window's own buffers again.
            if (geometry) geometry(native, 0, 0, 0);
        }
        apply();
        __android_log_print(ANDROID_LOG_INFO, "VirtualRender",
                            "Window %p resized %dx%d -> %dx%d render=%dx%d upscaler=%d", native, oldWidth, oldHeight,
                            sourceWidth, sourceHeight, width, height, upscale.load() ? 1 : 0);
    }
    // What the frame generation presenter upscales the shown frames to.
    framegen::OutputScale outputScale() const {
        const int mode = upscalerMode.load();
        if (!upscaleEligible || mode == virtual_blur::UpscaleOff) return {};
        return {mode, sourceWidth, sourceHeight};
    }
    // Vulkan: the full-size images for a swapchain requested at the reduced
    // size, or {0, 0} when it is not one.
    VkExtent2D fullVkExtent(VkExtent2D requested) const {
        if (!upscale.load() || upscaleBlocked.load() || width <= 0 || height <= 0) return {0, 0};
        if (requested.width == uint32_t(width) && requested.height == uint32_t(height))
            return {uint32_t(sourceWidth), uint32_t(sourceHeight)};
        if (requested.width == uint32_t(height) && requested.height == uint32_t(width))
            return {uint32_t(sourceHeight), uint32_t(sourceWidth)};
        return {0, 0};
    }
    // Follow the live setting after this frame's pass: switching on gives the
    // next buffer the full size, switching off returns to the reduced one.
    void syncUpscale() {
        if (frameGen) {
            framegen::setOutputScale(frameGen, outputScale());
            return;
        }
        const int mode = upscalerMode.load();
        const bool wanted = upscaleEligible && !upscaleBlocked.load() && mode != virtual_blur::UpscaleOff;
        if (wanted) upscaleMode = mode;
        if (upscale.exchange(wanted) == wanted) return;
        __android_log_print(ANDROID_LOG_INFO, "VirtualUpscale", "Upscaler %s for %dx%d window (mode %d)",
                            wanted ? "on" : "off", width, height, mode);
        apply();
    }
    // Fall back to the reduced buffer from the next dequeued buffer on.
    void stopUpscale(const char* reason) {
        upscaleBlocked = true;
        if (!upscale.exchange(false)) return;
        __android_log_print(ANDROID_LOG_WARN, "VirtualUpscale",
                            "Upscaler off for %dx%d window (%s); using system scaling", width, height, reason);
        apply();
    }
    ~Window() {
        if (displayMetricSourceActive) setDisplayedSourceActive(false);
        framegen::destroySession(frameGen);
        gameWindows -= gameWindow;
        ANativeWindow_release(native);
    }
    // Starts the redirect at the size the game will render at. Android's own
    // UI renderer (HWUI, thread "RenderThread") draws the activity window
    // above the game's SurfaceView: redirecting it would repaint that window
    // opaque and hide the game, so only the game's surfaces are redirected.
    void startFrameGen() {
        char thread[16] = {};
        prctl(PR_GET_NAME, thread, 0, 0, 0);
        if (std::strcmp(thread, "RenderThread") == 0) return;
        int bufferWidth = width, bufferHeight = height;
        if (bufferWidth <= 0 || bufferHeight <= 0) {
            int setWidth = 0, setHeight = 0;
            if (rememberedGameSize(native, setWidth, setHeight)) {
                bufferWidth = setWidth;
                bufferHeight = setHeight;
                gameWidth = setWidth;
                gameHeight = setHeight;
            } else {
                bufferWidth = ownWidth(native);
                bufferHeight = ownHeight(native);
            }
        }
        frameGen = framegen::createSession(native, bufferWidth, bufferHeight, outputScale());
        if (frameGen) {
            upscale = false;
            __android_log_print(ANDROID_LOG_INFO, "VirtualFrameGen", "Frame generation redirect %dx%d x%d", bufferWidth,
                                bufferHeight, framegen::multiplier());
        }
    }
    ANativeWindow* target() const {
        ANativeWindow* redirected = framegen::sessionWindow(frameGen);
        return redirected ? redirected : native;
    }
    // An upscaled GLES window on its own (not redirected): full-size buffers,
    // and the full size as the window's own too. The GLES driver sizes the
    // surface by the window's size (the one setBuffersGeometry sets), not by
    // its buffers: told the reduced size it rendered only into a corner of
    // the full buffer and reported the reduced size to the upscale pass, which
    // then had nothing to upscale. The game is still told the reduced size,
    // by eglQuerySurface, and its viewport is mapped into it.
    // Only the window size is set (setBuffersGeometry), never the buffer
    // dimensions (ANativeWindow_setBuffersDimensions): the driver sets those
    // itself, swapped, for a window it renders pre-rotated (a landscape game
    // on a portrait phone). Setting them unswapped made the compositor read
    // the buffer with the wrong layout (repeated, sheared bands).
    bool fullBuffers() const { return !vulkan && !frameGen && upscale.load(); }
    int bufferWidth() const { return fullBuffers() ? sourceWidth : width; }
    int bufferHeight() const { return fullBuffers() ? sourceHeight : height; }
    void apply() {
        if (width > 0 && height > 0 && geometry) {
            if (fullBuffers())
                geometry(native, sourceWidth, sourceHeight, 0);
            else
                targetGeometry(width, height, 0);
        }
        // A redirect that could not start leaves the game on its window, at
        // the size it set for the redirect.
        else if (!frameGen && gameWidth.load() > 0 && gameHeight.load() > 0 && geometry)
            geometry(native, gameWidth.load(), gameHeight.load(), 0);
        applyFrameRate();
    }
    // The presenter hints redirected windows itself.
    void applyFrameRate() {
        if (!setWindowFrameRate || frameGen) return;
        const int64_t targetInterval = interval.load();
        float target = targetInterval > 0 ? float(1e9 / targetInterval) : 0.f;
        const float displayMax = displayCeilingHz();
        if (target <= 0.f && configuredDisplayRate.load() > 0.f) target = displayMax;
        if (displayMax > 0.f) target = std::min(target, displayMax);
        const int64_t now = nowNs();
        std::lock_guard<std::mutex> lock(frameRateMutex);
        if (target == hintedFrameRate && (target == 0.f || now - lastFrameRateHintNs < 1000000000LL)) return;
        const int result = setWindowFrameRate(native, target, ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_DEFAULT);
        lastFrameRateHintNs = now;
        if (result == 0) {
            if (target != hintedFrameRate)
                __android_log_print(ANDROID_LOG_INFO, "VirtualRender", "Display rate hint %.1f Hz", target);
            hintedFrameRate = target;
        }
    }
};
using EglKey = std::pair<EGLDisplay, EGLSurface>;
extern std::map<VkSurfaceKHR, std::shared_ptr<Window>> vkWindows;
extern std::map<VkQueue, std::shared_ptr<Pacer>> vkPacers;
extern std::map<VkSwapchainKHR, std::weak_ptr<Window>> vkSwapchains;
// Swapchains of windows rendered at a reduced size, and whether their images
// have the full size with the upscale pass.
struct VkUpscaleTarget {
    std::weak_ptr<Window> window;
    bool upscaled = false;
};
extern std::map<VkSwapchainKHR, VkUpscaleTarget> vkUpscaleTargets;
bool rememberedGameSize(ANativeWindow* window, int& width, int& height);
void rememberGameSize(ANativeWindow* window, int width, int height);
std::shared_ptr<Window> findEgl(EGLDisplay display, EGLSurface surface);
EGLBoolean selectedEglSwapInterval(EGLDisplay display, EGLint requested);
void rawInteger(GLenum name, GLint* data);
EGLBoolean madeCurrentEgl(EGLDisplay display, EGLSurface draw, EGLSurface read, EGLContext context);
std::shared_ptr<Window> findVk(VkSurfaceKHR surface);
bool rasterSize(robian::RasterSize& size);
bool passThrough();
void viewport(GLint x, GLint y, GLsizei w, GLsizei h);
void scissor(GLint x, GLint y, GLsizei w, GLsizei h);
void bindFramebuffer(GLenum target, GLuint name);
bool redirectBound(GLenum target);
GLenum redirectAttachment(GLenum buffer);
void reportWindow(GLenum name, GLint* data);
template <decltype(&glDrawBuffers)* Original>
void drawBuffers(GLsizei count, const GLenum* buffers) {
    const auto original = *Original;
    if (!original) return;
    if (count == 1 && buffers && buffers[0] == GL_BACK && redirectBound(GL_DRAW_FRAMEBUFFER)) {
        const GLenum attachment = GL_COLOR_ATTACHMENT0;
        original(1, &attachment);
        return;
    }
    original(count, buffers);
}
template <decltype(&glReadBuffer)* Original>
void readBuffer(GLenum buffer) {
    const auto original = *Original;
    if (!original) return;
    original(buffer == GL_BACK && redirectBound(GL_READ_FRAMEBUFFER) ? GL_COLOR_ATTACHMENT0 : buffer);
}
// Window attachments are named GL_COLOR, GL_DEPTH and GL_STENCIL.
template <InvalidateFramebuffer* Original>
void invalidateFramebuffer(GLenum target, GLsizei count, const GLenum* attachments) {
    const auto original = *Original;
    if (!original) return;
    if (!passThrough() && target != GL_READ_FRAMEBUFFER) robian::shader_mods::leavingFramebuffer();
    GLenum mapped[8];
    if (count <= 0 || count > 8 || !attachments || !redirectBound(target)) {
        original(target, count, attachments);
        return;
    }
    for (GLsizei i = 0; i < count; ++i) mapped[i] = redirectAttachment(attachments[i]);
    original(target, count, mapped);
}
template <decltype(&glGetFramebufferAttachmentParameteriv)* Original>
void attachmentParameter(GLenum target, GLenum attachment, GLenum name, GLint* data) {
    const auto original = *Original;
    if (!original) return;
    if ((attachment != GL_BACK && attachment != GL_DEPTH && attachment != GL_STENCIL) || !redirectBound(target)) {
        original(target, attachment, name, data);
        return;
    }
    original(target, redirectAttachment(attachment), name, data);
    if (data && name == GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE && *data != GL_NONE) *data = GL_FRAMEBUFFER_DEFAULT;
}
// One replacement per library: each must forward to its own original.
template <decltype(&glGetIntegerv)* Original>
void getInteger(GLenum name, GLint* data) {
    GLint rect[4];
    if (data && !passThrough() && raster.query(name, rect)) {
        std::copy(rect, rect + 4, data);
        if (diagViewportQueries.fetch_add(1) == 0)
            DIAG("Game queried %s; reported game coordinates %d,%d %dx%d",
                 name == GL_VIEWPORT ? "GL_VIEWPORT" : "GL_SCISSOR_BOX", rect[0], rect[1], rect[2], rect[3]);
        return;
    }
    if (*Original) (*Original)(name, data);
    reportWindow(name, data);
}
template <decltype(&glGetFloatv)* Original>
void getFloat(GLenum name, GLfloat* data) {
    GLint rect[4];
    if (data && !passThrough() && raster.query(name, rect)) {
        for (int i = 0; i < 4; ++i) data[i] = GLfloat(rect[i]);
        return;
    }
    if (*Original) (*Original)(name, data);
}
// Single-sample copy of a multisampled framebuffer, for blits that must be
// scaled into the window: a multisample resolve cannot change the size.
struct ResolveTarget {
    GLuint framebuffer = 0, renderbuffer = 0;
    GLint width = 0, height = 0;
    GLenum format = 0;
};
extern std::mutex resolveMutex;
extern std::map<EGLContext, ResolveTarget> resolveTargets;
GLenum readColorFormat(GLint read);
// The game blits a frame drawn at the display size into a window rendered at
// a reduced size: like its viewport, the window side of the blit is scaled.
// Without this only the bottom-left part of the frame would be shown.
template <decltype(&glBlitFramebuffer)* Original>
void blitFramebuffer(GLint sx0, GLint sy0, GLint sx1, GLint sy1, GLint dx0, GLint dy0, GLint dx1, GLint dy1,
                     GLbitfield mask, GLenum filter) {
    const auto original = *Original;
    if (!original) return;
    robian::RasterSize size{};
    if (passThrough() || !rasterSize(size) || size.width <= 0 || size.height <= 0 || size.sourceWidth <= 0 ||
        size.sourceHeight <= 0) {
        original(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask, filter);
        return;
    }
    GLint draw = 0, read = 0;
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &draw);
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &read);
    // A rectangle within the reduced window already uses its real size.
    auto beyond = [&](GLint x0, GLint y0, GLint x1, GLint y1) {
        return std::max(x0, x1) > size.width || std::max(y0, y1) > size.height;
    };
    const bool scaleDraw = draw == 0 && beyond(dx0, dy0, dx1, dy1);
    const bool scaleRead = read == 0 && beyond(sx0, sy0, sx1, sy1);
    if (!scaleDraw && !scaleRead) {
        original(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask, filter);
        return;
    }
    const double fx = double(size.width) / size.sourceWidth, fy = double(size.height) / size.sourceHeight;
    auto x = [fx](GLint v) { return GLint(std::lround(v * fx)); };
    auto y = [fy](GLint v) { return GLint(std::lround(v * fy)); };
    if (scaleRead) {
        sx0 = x(sx0);
        sx1 = x(sx1);
        sy0 = y(sy0);
        sy1 = y(sy1);
    }
    if (scaleDraw) {
        dx0 = x(dx0);
        dx1 = x(dx1);
        dy0 = y(dy0);
        dy1 = y(dy1);
    }
    // Depth and stencil can only be blitted with nearest filtering.
    if (mask & (GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT)) filter = GL_NEAREST;
    const bool sameSize = std::abs(sx1 - sx0) == std::abs(dx1 - dx0) && std::abs(sy1 - sy0) == std::abs(dy1 - dy0);
    // The bindings themselves, where the game was told 0 for the redirect.
    const GLuint drawName = draw == 0 ? redirectFramebuffer : GLuint(draw);
    const GLuint readName = read == 0 ? redirectFramebuffer : GLuint(read);
    internalRendering = true;
    GLint samples = 0;
    if (!sameSize && read != 0) {
        // SAMPLE_BUFFERS describes the draw framebuffer.
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, readName);
        glGetIntegerv(GL_SAMPLE_BUFFERS, &samples);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawName);
    }
    if (samples <= 0 || mask != GL_COLOR_BUFFER_BIT || !raster.currentContext) {
        original(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask, filter);
        internalRendering = false;
        return;
    }
    // Resolve at the game's coordinates first, then scale the resolved copy.
    const GLint width = std::max(sx0, sx1), height = std::max(sy0, sy1);
    const GLenum format = readColorFormat(read);
    std::lock_guard<std::mutex> lock(resolveMutex);
    auto& target = resolveTargets[raster.currentContext()];
    if (!target.framebuffer || target.width < width || target.height < height || target.format != format) {
        GLint previous = 0;
        glGetIntegerv(GL_RENDERBUFFER_BINDING, &previous);
        if (!target.framebuffer) glGenFramebuffers(1, &target.framebuffer);
        if (!target.renderbuffer) glGenRenderbuffers(1, &target.renderbuffer);
        target.width = std::max(width, target.width);
        target.height = std::max(height, target.height);
        target.format = format;
        glBindRenderbuffer(GL_RENDERBUFFER, target.renderbuffer);
        glRenderbufferStorage(GL_RENDERBUFFER, format, target.width, target.height);
        glBindRenderbuffer(GL_RENDERBUFFER, GLuint(previous));
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer);
        glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, target.renderbuffer);
    }
    const GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    if (scissor) glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer);
    original(sx0, sy0, sx1, sy1, sx0, sy0, sx1, sy1, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    if (scissor) glEnable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawName);
    original(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask, filter);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, readName);
    internalRendering = false;
}
EGLBoolean contextDestroyed(EGLDisplay display, EGLContext context);
EGLBoolean queriedEgl(EGLDisplay d, EGLSurface s, EGLint attribute, EGLint* value);
int32_t changedGeometry(ANativeWindow* window, int32_t width, int32_t height, int32_t format);
EGLSurface createdEgl(EGLDisplay d, EGLConfig c, EGLNativeWindowType w, const EGLint* a);
EGLSurface createdPlatform(EGLDisplay d, EGLConfig c, void* w, const EGLAttrib* a);
EGLSurface createdPlatformExt(EGLDisplay d, EGLConfig c, void* w, const EGLint* a);
EGLBoolean destroyedEgl(EGLDisplay d, EGLSurface s);
EGLBoolean swappedEgl(EGLDisplay d, EGLSurface s);
EGLBoolean damagedKhr(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint count);
EGLBoolean damagedExt(EGLDisplay d, EGLSurface s, const EGLint* rects, EGLint count);
VkResult createdVk(VkInstance instance, const VkAndroidSurfaceCreateInfoKHR* info,
                   const VkAllocationCallbacks* allocator, VkSurfaceKHR* surface);
void destroyedVk(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks* allocator);
VkResult queriedVk(VkPhysicalDevice device, VkSurfaceKHR surface, VkSurfaceCapabilitiesKHR* out);
VkResult queried2Vk(VkPhysicalDevice device, const VkPhysicalDeviceSurfaceInfo2KHR* info,
                    VkSurfaceCapabilities2KHR* out);
VkResult swapchainCreated(VkDevice device, const VkSwapchainCreateInfoKHR* info, const VkAllocationCallbacks* allocator,
                          VkSwapchainKHR* out);
VkResult acquiredVk(VkDevice device, VkSwapchainKHR swapchain, uint64_t timeout, VkSemaphore semaphore, VkFence fence,
                    uint32_t* index);
VkResult presentedVk(VkQueue queue, const VkPresentInfoKHR* info);
template <class Function>
void hook(void* lib, const char* name, void* replacement, Function& original) {
    void* symbol = lib ? dlsym(lib, name) : nullptr;
    if (!symbol) return;
    int result = robian::engine::hookFunction(symbol, replacement, reinterpret_cast<void**>(&original));
    if (result) original = nullptr;
    __android_log_print(result ? ANDROID_LOG_WARN : ANDROID_LOG_INFO, "VirtualRender",
                        "Hook %s target=%p replacement=%p original=%p result=%d", name, symbol, replacement,
                        reinterpret_cast<void*>(original), result);
}
}  // namespace robian::screen

using namespace robian::screen;
