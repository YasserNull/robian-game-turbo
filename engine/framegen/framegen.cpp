// Frame generation: settings, run-time NDK binding and session lifetime.
#include "internal.h"
#include <algorithm>
#include <cstring>
#include <dlfcn.h>
#include <sys/prctl.h>
#include <time.h>

namespace framegen {
namespace {

std::atomic<int> gMultiplier{1};
std::atomic<bool> gUsed{false};
std::atomic<float> gDisplayHz{0.f};
std::atomic<int64_t> gSourceCapNs{0};
std::atomic<float> gGeneratedCapFps{120.f};
std::atomic<int> gMode{0};
std::atomic<bool> gHardwareMotion{false};
std::atomic<bool> gForce{false};
std::atomic<bool> gAhead{false};
std::atomic<int> gScale{100};
std::atomic<float> gShutter{0.f};
std::mutex gColorLock;
virtual_blur::ColorFilter gColor;  // under gColorLock
virtual_blur::ColorFilter colorFilter() {
    std::lock_guard<std::mutex> lock(gColorLock);
    return gColor;
}
std::atomic<void (*)()> gGenerated{nullptr};
thread_local bool gPresenterThread = false;
std::atomic<int> gLiveSessions{0};

template <class T>
void bind(void* library, const char* name, T& target) {
    target = library ? reinterpret_cast<T>(dlsym(library, name)) : nullptr;
}

Ndk load() {
    Ndk api;
    void* media = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
    void* window = dlopen("libnativewindow.so", RTLD_NOW | RTLD_LOCAL);
    void* android = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);
    bind(media, "AImageReader_newWithUsage", api.readerNew);
    bind(media, "AImageReader_delete", api.readerDelete);
    bind(media, "AImageReader_getWindow", api.readerWindow);
    bind(media, "AImageReader_setImageListener", api.readerListener);
    bind(media, "AImageReader_acquireNextImageAsync", api.acquireNext);
    bind(media, "AImage_deleteAsync", api.imageDelete);
    bind(media, "AImage_getHardwareBuffer", api.imageBuffer);
    bind(media, "AImage_getTimestamp", api.imageTimestamp);
    bind(window, "AHardwareBuffer_describe", api.bufferDescribe);
    bind(window, "AHardwareBuffer_acquire", api.bufferAcquire);
    bind(window, "AHardwareBuffer_release", api.bufferRelease);
    bind(android, "ANativeWindow_setFrameRate", api.setFrameRate);
    if (!api.setFrameRate) bind(window, "ANativeWindow_setFrameRate", api.setFrameRate);
    api.ok = api.readerNew && api.readerDelete && api.readerWindow && api.readerListener && api.acquireNext &&
             api.imageDelete && api.imageBuffer && api.imageTimestamp && api.bufferDescribe && api.bufferAcquire &&
             api.bufferRelease;
    if (!api.ok)
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "AImageReader/AHardwareBuffer APIs unavailable (Android 8.0+ required)");
    return api;
}

}  // namespace

const Ndk& ndk() {
    static const Ndk api = load();
    return api;
}

Pacing pacing() {
    return {gMultiplier.load(std::memory_order_relaxed),
            gDisplayHz.load(std::memory_order_relaxed),
            gSourceCapNs.load(std::memory_order_relaxed),
            gGeneratedCapFps.load(std::memory_order_relaxed),
            gMode.load(std::memory_order_relaxed),
            gHardwareMotion.load(std::memory_order_relaxed),
            gForce.load(std::memory_order_relaxed),
            gAhead.load(std::memory_order_relaxed),
            gScale.load(std::memory_order_relaxed),
            gShutter.load(std::memory_order_relaxed),
            colorFilter()};
}

void notifyGenerated() {
    if (auto callback = gGenerated.load(std::memory_order_relaxed)) callback();
}

std::atomic<OutputEffect> gOutputEffect{nullptr};
std::atomic<OutputEffectRelease> gOutputEffectRelease{nullptr};
OutputEffect outputEffect() { return gOutputEffect.load(std::memory_order_relaxed); }
OutputEffectRelease outputEffectRelease() { return gOutputEffectRelease.load(std::memory_order_relaxed); }
void setOutputEffects(OutputEffect draw, OutputEffectRelease release) {
    gOutputEffectRelease.store(release);
    gOutputEffect.store(draw);
}

void setFrameBlending(float shutter) { gShutter.store(std::clamp(shutter, 0.f, 1.f), std::memory_order_relaxed); }

void setColorCorrection(const virtual_blur::ColorFilter& filter) {
    std::lock_guard<std::mutex> lock(gColorLock);
    gColor = filter;
}

void markPresenterThread() { gPresenterThread = true; }

int64_t nowNs() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);
    return int64_t(time.tv_sec) * 1000000000LL + time.tv_nsec;
}

void configure(int multiplier) {
    // A saved level above the highest runs at the highest.
    const int value = multiplier >= 1 ? std::min(multiplier, kMaxMultiplier) : 1;
    if (value > 1) gUsed.store(true, std::memory_order_relaxed);
    if (gMultiplier.exchange(value) != value) FRAMEGEN_LOG(ANDROID_LOG_INFO, "Multiplier x%d", value);
}

int multiplier() { return gMultiplier.load(std::memory_order_relaxed); }

bool used() { return gUsed.load(std::memory_order_relaxed); }

void setPacing(float displayHz, int64_t sourceCapNs) {
    gDisplayHz.store(displayHz > 0.f && displayHz <= 1000.f ? displayHz : 0.f, std::memory_order_relaxed);
    gSourceCapNs.store(sourceCapNs > 0 ? sourceCapNs : 0, std::memory_order_relaxed);
}

void setGeneratedCap(float fps) {
    const float value = fps > 0.f && fps <= 1000.f ? fps : 0.f;
    if (gGeneratedCapFps.exchange(value) != value) {
        if (value > 0.f)
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "Generated cap %.0f fps", value);
        else
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "Generated cap off");
    }
}

void setMode(int mode) {
    static const char* const kNames[] = {"Quality", "Game first"};
    const int value = mode >= 0 && mode < kModes ? mode : kModeQuality;
    if (gMode.exchange(value) != value) FRAMEGEN_LOG(ANDROID_LOG_INFO, "Mode %s", kNames[value]);
}

void setHardwareMotion(bool on) {
    if (gHardwareMotion.exchange(on) != on)
        FRAMEGEN_LOG(ANDROID_LOG_INFO, "Hardware motion search %s", on ? "on" : "off");
}

void setForceGeneration(bool on) {
    if (gForce.exchange(on) != on) FRAMEGEN_LOG(ANDROID_LOG_INFO, "Force generation %s", on ? "on" : "off");
}

void setGuessAhead(bool on) {
    if (gAhead.exchange(on) != on) FRAMEGEN_LOG(ANDROID_LOG_INFO, "Guessing ahead %s", on ? "on" : "off");
}

void setGeneratedScale(int percent) {
    const int value = std::clamp(percent, 50, 100);
    if (gScale.exchange(value) != value) FRAMEGEN_LOG(ANDROID_LOG_INFO, "Generated frame resolution %d%%", value);
}

// A presenter thread is recognised by its flag and also by its name: a second
// copy of the engine in the same process (a game that bundles its own build)
// does not share this copy's flag, and would otherwise redirect the presenter's
// own surfaces, each redirect starting a presenter that creates more surfaces.
bool onPresenterThread() {
    if (gPresenterThread) return true;
    thread_local int named = -1;
    if (named < 0) {
        char name[16] = {};
        prctl(PR_GET_NAME, name, 0, 0, 0);
        named = std::strcmp(name, "FrameGen") == 0 ? 1 : 0;
    }
    return named == 1;
}

void setGeneratedFrameCallback(void (*callback)()) { gGenerated.store(callback); }

void setOutputScale(const std::shared_ptr<Session>& session, const OutputScale& scale) {
    if (session) session->setOutputScale(scale);
}

std::shared_ptr<Session> createSession(ANativeWindow* window, int width, int height, const OutputScale& scale,
                                       int readerImages) {
    if (!window || width <= 0 || height <= 0 || width > 16384 || height > 16384 || onPresenterThread()) return nullptr;
    if (!ndk().ok) return nullptr;
    // Each redirect owns a thread, a GL context and full-size buffers: a game
    // has a handful of surfaces, so more live sessions than this means a loop.
    constexpr int kMaxLiveSessions = 6;
    if (gLiveSessions.fetch_add(1) >= kMaxLiveSessions) {
        gLiveSessions.fetch_sub(1);
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Too many redirects (%d); the game presents directly", kMaxLiveSessions);
        return nullptr;
    }
    auto session = std::shared_ptr<Session>(new Session(window, width, height, readerImages), [](Session* released) {
        delete released;
        gLiveSessions.fetch_sub(1);
    });
    session->setOutputScale(scale);
    if (!session->start()) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Redirect unavailable for %dx%d; the game presents directly", width, height);
        return nullptr;
    }
    return session;
}

ANativeWindow* sessionWindow(const std::shared_ptr<Session>& session) {
    return session ? session->readerWindow() : nullptr;
}

void sourceQueued(const std::shared_ptr<Session>& session) {
    if (session) session->queued();
}

void countArrivals(const std::shared_ptr<Session>& session, void (*onArrival)()) {
    if (session) session->countArrivals(onArrival);
}

void sourceWaits(const std::shared_ptr<Session>& session, int64_t acquireNs, int64_t presentNs) {
    if (session) session->gameWaits(acquireNs, presentNs);
}

void destroySession(std::shared_ptr<Session>& session) {
    if (session) session->stop();
    session.reset();
}

}  // namespace framegen
