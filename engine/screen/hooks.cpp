// The originals of the hooked functions, the hook resolver and the engine control API.
#include "internal.h"

namespace robian::screen {
static bool installed = false;
thread_local bool internalRendering = false;
Geometry geometry = nullptr;
SetWindowFrameRate setWindowFrameRate = nullptr;
decltype(&eglCreateWindowSurface) createEgl = nullptr;
PFNEGLCREATEPLATFORMWINDOWSURFACEPROC createPlatform = nullptr;
PFNEGLCREATEPLATFORMWINDOWSURFACEEXTPROC createPlatformExt = nullptr;
decltype(&eglDestroySurface) destroyEgl = nullptr;
decltype(&eglDestroyContext) destroyContext = nullptr;
decltype(&eglMakeCurrent) makeCurrentEgl = nullptr;
decltype(&eglSwapInterval) swapIntervalEgl = nullptr;
decltype(&eglQuerySurface) queryEgl = nullptr;
decltype(&eglQueryString) queryStringEgl = nullptr;
decltype(&eglSurfaceAttrib) surfaceAttribEgl = nullptr;
decltype(&glViewport) viewportGl = nullptr;
decltype(&glScissor) scissorGl = nullptr;
decltype(&glBindFramebuffer) bindGl = nullptr;
static decltype(&glViewport) viewportGl1 = nullptr, viewportGl3 = nullptr;
static decltype(&glScissor) scissorGl1 = nullptr, scissorGl3 = nullptr;
static decltype(&glBindFramebuffer) bindGl3 = nullptr;
static decltype(&glBlitFramebuffer) blitGl = nullptr, blitGl3 = nullptr;
decltype(&glGetIntegerv) getIntegerGl = nullptr, getIntegerGl1 = nullptr, getIntegerGl3 = nullptr;
static decltype(&glGetFloatv) getFloatGl = nullptr, getFloatGl1 = nullptr, getFloatGl3 = nullptr;
static decltype(&glDrawBuffers) drawBuffersGl = nullptr, drawBuffersGl3 = nullptr;
static decltype(&glReadBuffer) readBufferGl = nullptr, readBufferGl3 = nullptr;
static InvalidateFramebuffer invalidateGl = nullptr, invalidateGl3 = nullptr, discardGl = nullptr;
static decltype(&glGetFramebufferAttachmentParameteriv) attachmentGl = nullptr, attachmentGl3 = nullptr;
// The upscale redirect standing in for framebuffer 0 (the window) of this
// thread's current context; 0 when the window itself is framebuffer 0.
thread_local GLuint redirectFramebuffer = 0;
robian::GlesRaster raster;
decltype(&eglGetCurrentDisplay) currentDisplay = nullptr;
decltype(&eglGetCurrentSurface) currentSurface = nullptr;
decltype(&eglSwapBuffers) swapEgl = nullptr;
PFNEGLSWAPBUFFERSWITHDAMAGEKHRPROC swapDamageKhr = nullptr;
PFNEGLSWAPBUFFERSWITHDAMAGEEXTPROC swapDamageExt = nullptr;
PFNEGLGETNEXTFRAMEIDANDROIDPROC getNextFrameIdAndroid = nullptr;
PFNEGLGETFRAMETIMESTAMPSANDROIDPROC getFrameTimestampsAndroid = nullptr;
PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC getFrameTimestampSupportedAndroid = nullptr;
static PFNEGLPRESENTATIONTIMEANDROIDPROC presentationTimeAndroid = nullptr;
PFN_vkCreateAndroidSurfaceKHR createVk = nullptr;
PFN_vkDestroySurfaceKHR destroyVk = nullptr;
PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR capsVk = nullptr;
PFN_vkGetPhysicalDeviceSurfaceCapabilities2KHR caps2Vk = nullptr;
PFN_vkCreateSwapchainKHR swapchainVk = nullptr;
PFN_vkQueuePresentKHR presentVk = nullptr;
PFN_vkAcquireNextImageKHR acquireVk = nullptr;
// Wall time of the game thread's last vkAcquireNextImageKHR: with frame
// generation it tells whether the game waits for the presenter.
thread_local int64_t lastAcquireNs = 0;

int64_t nowNs() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);
    return int64_t(time.tv_sec) * 1000000000LL + time.tv_nsec;
}
}  // namespace robian::screen

void* virtualScreenProc(const char* name, void* resolved) {
    if (!resolved || !name || !installed) return resolved;
#define RESOLVE(symbol, original, replacement)                                     \
    if (std::strcmp(name, symbol) == 0) {                                          \
        /* Extension entry points may only exist through the driver's resolver. */ \
        if (!original) original = reinterpret_cast<decltype(original)>(resolved);  \
        return reinterpret_cast<void*>(replacement);                               \
    }
    RESOLVE("eglCreateWindowSurface", createEgl, createdEgl);
    RESOLVE("eglCreatePlatformWindowSurface", createPlatform, createdPlatform);
    RESOLVE("eglCreatePlatformWindowSurfaceEXT", createPlatformExt, createdPlatformExt);
    RESOLVE("eglSwapBuffers", swapEgl, swappedEgl);
    RESOLVE("eglSwapBuffersWithDamageKHR", swapDamageKhr, damagedKhr);
    RESOLVE("eglSwapBuffersWithDamageEXT", swapDamageExt, damagedExt);
    RESOLVE("eglDestroySurface", destroyEgl, destroyedEgl);
    RESOLVE("eglDestroyContext", destroyContext, contextDestroyed);
    RESOLVE("eglMakeCurrent", makeCurrentEgl, madeCurrentEgl);
    RESOLVE("eglSwapInterval", swapIntervalEgl, selectedEglSwapInterval);
    RESOLVE("eglQuerySurface", queryEgl, queriedEgl);
    if (requestedWidth.load() > 0) {
        RESOLVE("glViewport", viewportGl, viewport);
        RESOLVE("glScissor", scissorGl, scissor);
        RESOLVE("glBindFramebuffer", bindGl, bindFramebuffer);
        RESOLVE("glBlitFramebuffer", blitGl, blitFramebuffer<&blitGl>);
        RESOLVE("glGetIntegerv", getIntegerGl, getInteger<&getIntegerGl>);
        RESOLVE("glGetFloatv", getFloatGl, getFloat<&getFloatGl>);
        RESOLVE("glDrawBuffers", drawBuffersGl, drawBuffers<&drawBuffersGl>);
        RESOLVE("glReadBuffer", readBufferGl, readBuffer<&readBufferGl>);
        RESOLVE("glInvalidateFramebuffer", invalidateGl, invalidateFramebuffer<&invalidateGl>);
        RESOLVE("glDiscardFramebufferEXT", discardGl, invalidateFramebuffer<&discardGl>);
        RESOLVE("glGetFramebufferAttachmentParameteriv", attachmentGl, attachmentParameter<&attachmentGl>);
    }
    RESOLVE("vkCreateAndroidSurfaceKHR", createVk, createdVk);
    RESOLVE("vkDestroySurfaceKHR", destroyVk, destroyedVk);
    RESOLVE("vkGetPhysicalDeviceSurfaceCapabilitiesKHR", capsVk, queriedVk);
    RESOLVE("vkGetPhysicalDeviceSurfaceCapabilities2KHR", caps2Vk, queried2Vk);
    RESOLVE("vkCreateSwapchainKHR", swapchainVk, swapchainCreated);
    RESOLVE("vkQueuePresentKHR", presentVk, presentedVk);
    RESOLVE("vkAcquireNextImageKHR", acquireVk, acquiredVk);
#undef RESOLVE
    if (void* texture = virtual_texture::route(name, resolved)) return texture;
    if (void* msaa = virtual_msaa::route(name, resolved)) return msaa;
    void* routed = virtual_blur::routeVulkan(name, resolved);
    // Functions no engine feature claims get RenderLog's wrapper (when it is on).
    return routed == resolved ? robian::scene_capture::route(name, robian::render_log::route(name, resolved)) : routed;
}

void installVirtualRasterHooks();

namespace robian::engine {
void setFpsPublisher(FpsPublisher publisher) { fpsPublisher = publisher; }

void setDisplayMaxRefreshRate(float fps) {
    physicalMaxRefreshRate = std::isfinite(fps) && fps > 0.f && fps <= 1000.f ? fps : 0.f;
}

void setScreen(int width, int height, float fps) {
    requestedWidth = width > 0 && width <= 16384 && height > 0 && height <= 16384 ? width : 0;
    requestedHeight = requestedWidth ? height : 0;
    interval = std::isfinite(fps) && fps > 0 && fps <= 1000 ? int64_t(std::ceil(1000000000.0 / fps)) : 0;
    bypassVsync = false;
    configuredDisplayRate = 0.f;
    nextLiveConfigCheckNs = 0;
    refreshLiveConfig();
    if (requestedWidth || interval) installVirtualPresentationHooks();
    // The presentation hooks may already be in place from the live config,
    // installed before this resolution was known.
    if (requestedWidth && installed) installVirtualRasterHooks();
}

void setWindowSize(int width, int height) {
    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return;
    realDisplayWidth = width;
    realDisplayHeight = height;
    DIAG("Real display %dx%d; reduced windows are shown at this size", width, height);
}

void setAndroidUiReduced(bool reduced) { androidUiReduced = reduced; }

void setNativeActivity(bool value) { nativeActivity = value; }

void setDisplayDensity(int dpi, bool follows) {
    densityFollowsSize = follows;
    if (displayDensity.exchange(dpi) != dpi && dpi > 0) DIAG("Display density told to the game: %d dpi", dpi);
}

bool mapsWindowTouches() { return touchesInWindowPixels.load(); }

long long presentedFrames() { return presentedFrameCount.load(std::memory_order_relaxed); }

void touchScale(float out[2]) {
    out[0] = touchScaleX.load();
    out[1] = touchScaleY.load();
}

long long gameFrameInterval() { return interval.load(); }

bool lowLatencyWanted() { return lowLatency.load(); }

int touchSensitivityWanted() { return touchSensitivity.load(); }

void setUpscaler(int mode) {
    upscalerMode =
        mode > virtual_blur::UpscaleOff && mode <= virtual_blur::UpscaleNearest ? mode : int(virtual_blur::UpscaleOff);
}

void applyConfigText(const std::string& text) {
    std::istringstream input(text);
    applyConfig(input);
}

#if ENGINE_HAS_LIVE_CONFIG_FILE
void setLiveConfigPath(const std::string& path) {
    liveConfigPath = path;
    {
        // Read once, before the hooks go in (motion blur in the profile
        // installs them while the profile is applied).
        std::ifstream input(path);
        std::stringstream profile;
        profile << input.rdbuf();
        robian::render_log::configure(robian::render_log::optionsFromProfile(profile.str()));
        robian::scene_capture::configure(robian::scene_capture::wantedBy(profile.str()));
    }
    nextLiveConfigCheckNs = 0;
    refreshLiveConfig();
    installVirtualPresentationHooks();
}
#endif

void installHooks() { installVirtualPresentationHooks(); }

void startFrameGenerationOutput() {
    framegen::setGeneratedFrameCallback(recordGeneratedFrame);
    framegen::setOutputEffects(presenterEffects, presenterEffectsRelease);
}

void recordNativeFrame() { recordFps(false); }
}  // namespace robian::engine

void initializeVirtualShortHooks() {
#if defined(__aarch64__)
    // The hardened Dobby archive requires a four-byte entry patch for every
    // ARM64 inline hook, not only Vulkan. Its near allocator no longer uses
    // destructive MAP_FIXED mappings. Enable it before any hook is installed.
    static std::once_flag once;
    std::call_once(once, [] {
        dobby_enable_near_branch_trampoline();
        __android_log_print(ANDROID_LOG_INFO, "VirtualRender",
                            "ARM64 short-branch trampoline enabled before native hooks");
    });
#endif
}

// GL hooks that keep the game's coordinates while it rasterizes into a reduced
// window. Installed once a resolution is configured, which can be after the
// presentation hooks: the live config path installs those first.
void installVirtualRasterHooks() {
    static std::once_flag once;
    std::call_once(once, [] {
        void* egl = dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL);
        void* gl = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
        raster.currentContext = reinterpret_cast<decltype(raster.currentContext)>(dlsym(egl, "eglGetCurrentContext"));
        currentDisplay = reinterpret_cast<decltype(currentDisplay)>(dlsym(egl, "eglGetCurrentDisplay"));
        currentSurface = reinterpret_cast<decltype(currentSurface)>(dlsym(egl, "eglGetCurrentSurface"));
        // Read the real binding: the hooked glGetIntegerv may replace a viewport query.
        // The redirect counts as the window.
        raster.getInteger = [](GLenum name, GLint* data) {
            rawInteger(name, data);
            if (name == GL_FRAMEBUFFER_BINDING && redirectFramebuffer && GLuint(*data) == redirectFramebuffer)
                *data = 0;
        };
        raster.size = rasterSize;
        raster.viewportOriginal = [](GLint x, GLint y, GLsizei w, GLsizei h) {
            if (viewportGl) viewportGl(x, y, w, h);
        };
        raster.scissorOriginal = [](GLint x, GLint y, GLsizei w, GLsizei h) {
            if (scissorGl) scissorGl(x, y, w, h);
        };
        raster.bindOriginal = [](GLenum target, GLuint name) {
            if (bindGl) bindGl(target, name);
        };
        hook(gl, "glViewport", reinterpret_cast<void*>(viewport), viewportGl);
        hook(gl, "glScissor", reinterpret_cast<void*>(scissor), scissorGl);
        hook(gl, "glBindFramebuffer", reinterpret_cast<void*>(bindFramebuffer), bindGl);
        // libandroid_runtime binds common GL symbols from GLES1 as well as GLES2/3.
        void* gl1 = dlopen("libGLESv1_CM.so", RTLD_NOW | RTLD_LOCAL);
        void* gl3 = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
        hook(gl1, "glViewport", reinterpret_cast<void*>(viewport), viewportGl1);
        hook(gl1, "glScissor", reinterpret_cast<void*>(scissor), scissorGl1);
        hook(gl3, "glViewport", reinterpret_cast<void*>(viewport), viewportGl3);
        hook(gl3, "glScissor", reinterpret_cast<void*>(scissor), scissorGl3);
        hook(gl3, "glBindFramebuffer", reinterpret_cast<void*>(bindFramebuffer), bindGl3);
        hook(gl, "glBlitFramebuffer", reinterpret_cast<void*>(blitFramebuffer<&blitGl>), blitGl);
        hook(gl3, "glBlitFramebuffer", reinterpret_cast<void*>(blitFramebuffer<&blitGl3>), blitGl3);
        // Hooked already where the profile names a GPU; both then share the hook.
        if (!chainGlGetIntegerv(2, getInteger<&getIntegerGl>, &getIntegerGl))
            hook(gl, "glGetIntegerv", reinterpret_cast<void*>(getInteger<&getIntegerGl>), getIntegerGl);
        if (!chainGlGetIntegerv(1, getInteger<&getIntegerGl1>, &getIntegerGl1))
            hook(gl1, "glGetIntegerv", reinterpret_cast<void*>(getInteger<&getIntegerGl1>), getIntegerGl1);
        if (!chainGlGetIntegerv(3, getInteger<&getIntegerGl3>, &getIntegerGl3))
            hook(gl3, "glGetIntegerv", reinterpret_cast<void*>(getInteger<&getIntegerGl3>), getIntegerGl3);
        hook(gl, "glGetFloatv", reinterpret_cast<void*>(getFloat<&getFloatGl>), getFloatGl);
        hook(gl1, "glGetFloatv", reinterpret_cast<void*>(getFloat<&getFloatGl1>), getFloatGl1);
        hook(gl3, "glGetFloatv", reinterpret_cast<void*>(getFloat<&getFloatGl3>), getFloatGl3);
        // The window's names for its buffers, while the upscale redirect stands in for it.
        hook(gl, "glDrawBuffers", reinterpret_cast<void*>(drawBuffers<&drawBuffersGl>), drawBuffersGl);
        hook(gl3, "glDrawBuffers", reinterpret_cast<void*>(drawBuffers<&drawBuffersGl3>), drawBuffersGl3);
        hook(gl, "glReadBuffer", reinterpret_cast<void*>(readBuffer<&readBufferGl>), readBufferGl);
        hook(gl3, "glReadBuffer", reinterpret_cast<void*>(readBuffer<&readBufferGl3>), readBufferGl3);
        hook(gl, "glInvalidateFramebuffer", reinterpret_cast<void*>(invalidateFramebuffer<&invalidateGl>),
             invalidateGl);
        hook(gl3, "glInvalidateFramebuffer", reinterpret_cast<void*>(invalidateFramebuffer<&invalidateGl3>),
             invalidateGl3);
        hook(gl, "glDiscardFramebufferEXT", reinterpret_cast<void*>(invalidateFramebuffer<&discardGl>), discardGl);
        hook(gl, "glGetFramebufferAttachmentParameteriv", reinterpret_cast<void*>(attachmentParameter<&attachmentGl>),
             attachmentGl);
        hook(gl3, "glGetFramebufferAttachmentParameteriv", reinterpret_cast<void*>(attachmentParameter<&attachmentGl3>),
             attachmentGl3);
        void* libc = dlopen("libc.so", RTLD_NOW | RTLD_NOLOAD);
        hook(libc, "setenv", reinterpret_cast<void*>(setEnvironment), setenvOriginal);
        __android_log_print(ANDROID_LOG_INFO, "VirtualRender", "Raster hooks enabled resolution=%dx%d",
                            requestedWidth.load(), requestedHeight.load());
    });
}

void installVirtualPresentationHooks() {
    initializeVirtualShortHooks();
    if (installed) return;
    installed = true;
    // One engine per process. A game that bundles its own copy of the engine
    // would hook the same functions twice and redirect every surface twice.
    // The marker is process-wide (shared by every copy of this code).
    if (getenv("ROBIAN_ENGINE_HOOKED")) {
        __android_log_print(ANDROID_LOG_WARN, "VirtualRender",
                            "Presentation hooks already installed by another engine copy; skipping");
        return;
    }
    setenv("ROBIAN_ENGINE_HOOKED", "1", 1);
    framegen::setGeneratedFrameCallback(recordGeneratedFrame);
    framegen::setOutputEffects(presenterEffects, presenterEffectsRelease);
    void* android = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    hook(android, "ANativeWindow_setBuffersGeometry", reinterpret_cast<void*>(changedGeometry), geometry);
    hook(android, "ANativeWindow_getWidth", reinterpret_cast<void*>(gotWindowWidth), windowWidthOriginal);
    hook(android, "ANativeWindow_getHeight", reinterpret_cast<void*>(gotWindowHeight), windowHeightOriginal);
    hook(android, "AConfiguration_getDensity", reinterpret_cast<void*>(gotConfigurationDensity), configurationDensity);
    hook(android, "AInputQueue_getEvent", reinterpret_cast<void*>(gotInputEvent), inputQueueGetEvent);

    hook(android, "AInputQueue_finishEvent", reinterpret_cast<void*>(finishedInputEvent), inputQueueFinishEvent);
    hook(android, "AMotionEvent_getX", reinterpret_cast<void*>(gotMotionX), motionX);
    hook(android, "AMotionEvent_getY", reinterpret_cast<void*>(gotMotionY), motionY);
    hook(android, "AMotionEvent_getRawX", reinterpret_cast<void*>(gotMotionRawX), motionRawX);
    hook(android, "AMotionEvent_getRawY", reinterpret_cast<void*>(gotMotionRawY), motionRawY);
    hook(android, "AMotionEvent_getHistoricalX", reinterpret_cast<void*>(gotHistoricalX), motionHistoricalX);
    hook(android, "AMotionEvent_getHistoricalY", reinterpret_cast<void*>(gotHistoricalY), motionHistoricalY);
    hook(android, "AMotionEvent_getHistoricalRawX", reinterpret_cast<void*>(gotHistoricalRawX), motionHistoricalRawX);
    hook(android, "AMotionEvent_getHistoricalRawY", reinterpret_cast<void*>(gotHistoricalRawY), motionHistoricalRawY);
    hook(android, "AMotionEvent_getAxisValue", reinterpret_cast<void*>(gotAxisValue), motionAxisValue);
    hook(android, "AMotionEvent_getHistoricalAxisValue", reinterpret_cast<void*>(gotHistoricalAxisValue),
         motionHistoricalAxisValue);
    setWindowFrameRate =
        android ? reinterpret_cast<SetWindowFrameRate>(dlsym(android, "ANativeWindow_setFrameRate")) : nullptr;
    void* egl = dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL);
    queryStringEgl = reinterpret_cast<decltype(queryStringEgl)>(dlsym(egl, "eglQueryString"));
    surfaceAttribEgl = reinterpret_cast<decltype(surfaceAttribEgl)>(dlsym(egl, "eglSurfaceAttrib"));
    auto getProcAddress = reinterpret_cast<decltype(&eglGetProcAddress)>(dlsym(egl, "eglGetProcAddress"));
    if (getProcAddress) {
        getNextFrameIdAndroid =
            reinterpret_cast<PFNEGLGETNEXTFRAMEIDANDROIDPROC>(getProcAddress("eglGetNextFrameIdANDROID"));
        getFrameTimestampsAndroid =
            reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSANDROIDPROC>(getProcAddress("eglGetFrameTimestampsANDROID"));
        getFrameTimestampSupportedAndroid = reinterpret_cast<PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC>(
            getProcAddress("eglGetFrameTimestampSupportedANDROID"));
        presentationTimeAndroid =
            reinterpret_cast<PFNEGLPRESENTATIONTIMEANDROIDPROC>(getProcAddress("eglPresentationTimeANDROID"));
    }
    hook(egl, "eglCreateWindowSurface", reinterpret_cast<void*>(createdEgl), createEgl);
    hook(egl, "eglCreatePlatformWindowSurface", reinterpret_cast<void*>(createdPlatform), createPlatform);
    hook(egl, "eglCreatePlatformWindowSurfaceEXT", reinterpret_cast<void*>(createdPlatformExt), createPlatformExt);
    hook(egl, "eglDestroySurface", reinterpret_cast<void*>(destroyedEgl), destroyEgl);
    hook(egl, "eglDestroyContext", reinterpret_cast<void*>(contextDestroyed), destroyContext);
    hook(egl, "eglMakeCurrent", reinterpret_cast<void*>(madeCurrentEgl), makeCurrentEgl);
    hook(egl, "eglSwapInterval", reinterpret_cast<void*>(selectedEglSwapInterval), swapIntervalEgl);
    hook(egl, "eglQuerySurface", reinterpret_cast<void*>(queriedEgl), queryEgl);
    hook(egl, "eglSwapBuffers", reinterpret_cast<void*>(swappedEgl), swapEgl);
    hook(egl, "eglSwapBuffersWithDamageKHR", reinterpret_cast<void*>(damagedKhr), swapDamageKhr);
    if (dlsym(egl, "eglSwapBuffersWithDamageEXT") == dlsym(egl, "eglSwapBuffersWithDamageKHR"))
        swapDamageExt = swapDamageKhr;
    else
        hook(egl, "eglSwapBuffersWithDamageEXT", reinterpret_cast<void*>(damagedExt), swapDamageExt);
    robian::shader_mods::setOwnDrawing([](bool on) { internalRendering = on; });
    // ShaderMods hears of framebuffer changes from these hooks. With no resolution set they pass every call on.
    if (requestedWidth.load() > 0 || robian::shader_mods::wantsScene()) installVirtualRasterHooks();
    void* vk = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    hook(vk, "vkCreateAndroidSurfaceKHR", reinterpret_cast<void*>(createdVk), createVk);
    hook(vk, "vkDestroySurfaceKHR", reinterpret_cast<void*>(destroyedVk), destroyVk);
    hook(vk, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR", reinterpret_cast<void*>(queriedVk), capsVk);
    hook(vk, "vkGetPhysicalDeviceSurfaceCapabilities2KHR", reinterpret_cast<void*>(queried2Vk), caps2Vk);
    hook(vk, "vkCreateSwapchainKHR", reinterpret_cast<void*>(swapchainCreated), swapchainVk);
    hook(vk, "vkQueuePresentKHR", reinterpret_cast<void*>(presentedVk), presentVk);
    hook(vk, "vkAcquireNextImageKHR", reinterpret_cast<void*>(acquiredVk), acquireVk);
    // Device, queue and swapchain tracking must precede the NativeActivity,
    // including sessions that enable frame generation after the game starts.
    virtual_blur::installVulkan();
    installVirtualGraphicsResolvers();
    // SceneCapture comes after the engine's hooks and before RenderLog, which goes
    // behind both: a function has one hook and a chain of originals.
    robian::scene_capture::installVulkan(&robian::render_log::engineOriginal);
    // Last, so every engine hook is in place and RenderLog leaves those alone.
    robian::render_log::setMutePredicate(&framegen::onPresenterThread);
    robian::render_log::install();
    virtual_msaa::chainVulkan([](const char* name, void* original) {
        return robian::scene_capture::behind(name, robian::render_log::engineOriginal(name, original));
    });
    swapchainVk = reinterpret_cast<decltype(swapchainVk)>(
        robian::render_log::engineOriginal("vkCreateSwapchainKHR", reinterpret_cast<void*>(swapchainVk)));
    __android_log_print(ANDROID_LOG_INFO, "VirtualRender", "Presentation hooks enabled resolution=%dx%d",
                        requestedWidth.load(), requestedHeight.load());
    DIAG("Hooks ready resolution=%dx%d engine so far=%s", requestedWidth.load(), requestedHeight.load(), engineName());
}
