// A game shown through a virtual display (the copy of the phone's screen Shizuku makes): its frames reach
// a frame generation session in the app's own process, which shows them, real and generated.
// Nothing runs inside the game, so only what works on the finished picture applies.
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <jni.h>
#include <atomic>
#include <memory>
#include <mutex>
#include "engine/engine.h"
#include "engine/framegen/framegen.h"

namespace {
constexpr const char* kTag = "DisplayGame";

// SurfaceFlinger composes the screen into the reader and must find a free image each time: with the
// game's own two, the presenter held both while it worked on a pair, the screen's frames waited, and
// the game on it slowed to half (60 to 30 with frame generation on). The presenter holds up to three
// at once (two whose rendering runs, one taken in), so five leave two for SurfaceFlinger.
constexpr int kReaderImages = 5;

std::mutex hostMutex;
std::shared_ptr<framegen::Session> session;

struct Stats {
    std::atomic<int> native{0}, generated{0}, displayed{-1}, frameTenths{0};
};
Stats stats;

void publish(int native, int generated, int displayed, int frameTenths) {
    stats.native = native;
    stats.generated = generated;
    stats.displayed = displayed;
    stats.frameTenths = frameTenths;
}

void recordArrival() { robian::engine::recordNativeFrame(); }

// ANativeWindow_toSurface is Android 8.0's and Bcore builds for 7.0, so it is looked up when used.
// The copy of the screen needs Android 14, where it is always there.
jobject toSurface(JNIEnv* env, ANativeWindow* window) {
    using ToSurface = jobject (*)(JNIEnv*, ANativeWindow*);
    static const auto convert = reinterpret_cast<ToSurface>(dlsym(RTLD_DEFAULT, "ANativeWindow_toSurface"));
    return convert ? convert(env, window) : nullptr;
}

void stopLocked() {
    framegen::destroySession(session);
    stats.native = stats.generated = stats.frameTenths = 0;
    stats.displayed = -1;
}
}  // namespace

extern "C" {
// Starts a session that shows its frames in |output| and returns the surface the screen must draw
// into, |width| x |height| (the screen's size); null when it could not start. |upscaleMode| is
// virtual_blur::UpscaleMode: with it the frames are upscaled to |outputWidth| x |outputHeight|,
// without it the compositor scales them.
JNIEXPORT jobject JNICALL
Java_top_niunaijun_blackbox_core_NativeCore_startDisplayGame(JNIEnv* env, jclass, jobject output, jint width,
                                                             jint height, jint upscaleMode, jint outputWidth,
                                                             jint outputHeight) {
    std::lock_guard<std::mutex> lock(hostMutex);
    stopLocked();
    ANativeWindow* window = output ? ANativeWindow_fromSurface(env, output) : nullptr;
    if (!window) return nullptr;
    robian::engine::setFpsPublisher(publish);
    robian::engine::startFrameGenerationOutput();
    framegen::OutputScale scale;
    if (upscaleMode > 0 && outputWidth > 0 && outputHeight > 0 && (outputWidth != width || outputHeight != height)) {
        scale.mode = upscaleMode;
        scale.width = outputWidth;
        scale.height = outputHeight;
    }
    session = framegen::createSession(window, width, height, scale, kReaderImages);
    // The session holds its own reference to the window.
    ANativeWindow_release(window);
    if (!session) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "No frame generation session for %dx%d", width, height);
        return nullptr;
    }
    framegen::countArrivals(session, recordArrival);
    ANativeWindow* reader = framegen::sessionWindow(session);
    jobject surface = reader ? toSurface(env, reader) : nullptr;
    if (!surface) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "The reader has no surface");
        stopLocked();
        return nullptr;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "Screen %dx%d shown at %dx%d, upscaler %d", width, height,
                        outputWidth, outputHeight, scale.mode);
    return surface;
}

// Call after the screen has stopped drawing into the surface (Shizuku's setSurface(null)).
JNIEXPORT void JNICALL Java_top_niunaijun_blackbox_core_NativeCore_stopDisplayGame(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(hostMutex);
    stopLocked();
}

// {native, generated, displayed (-1 unknown), frame time in tenths of a ms}, once a second.
JNIEXPORT jintArray JNICALL Java_top_niunaijun_blackbox_core_NativeCore_getDisplayGameStats(JNIEnv* env, jclass) {
    const jint values[4] = {stats.native.load(), stats.generated.load(), stats.displayed.load(),
                            stats.frameTenths.load()};
    jintArray result = env->NewIntArray(4);
    if (result) env->SetIntArrayRegion(result, 0, 4, values);
    return result;
}
}
