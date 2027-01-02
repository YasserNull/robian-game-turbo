// Settings read from the profile, the FPS counters and their publishing.
#include "internal.h"
#include "../shadermods/shadermods.h"

namespace robian::screen {
std::atomic<int> requestedWidth{0}, requestedHeight{0};
std::atomic<bool> androidUiReduced{true};
std::atomic<int> touchSensitivity{0};
// The real display size, 0 until known. A game surface whose own size is the
// reduced one (a SurfaceView given that fixed size by Java VirtualScreen, or
// by the game) is stretched over the screen by the compositor: its source,
// for the upscaler and for viewports in screen pixels, is the screen size.
std::atomic<int> realDisplayWidth{0}, realDisplayHeight{0};
std::atomic<int> upscalerMode{virtual_blur::UpscaleOff};
std::atomic<bool> lowLatency{false};
std::atomic<int64_t> interval{0};
std::atomic<float> physicalMaxRefreshRate{0.f};
std::atomic<float> configuredDisplayRate{0.f};
std::atomic<bool> bypassVsync{false};
std::string liveConfigPath;
std::atomic<int64_t> nextLiveConfigCheckNs{0};
std::atomic<bool> swapIntervalLogged{false};
std::atomic<bool> fpsOverlayEnabled{false};
static std::atomic<uint64_t> nativePresents{0}, generatedPresents{0};
std::atomic<uint64_t> displayedPresents{0};
static std::atomic<uint32_t> displayedMetricSources{0};
std::mutex displayTimestampMutex;
std::deque<int64_t> recentDisplayTimestamps;
std::unordered_set<int64_t> recentDisplayTimestampSet;
static std::atomic<int64_t> lastFpsPublishNs{0};
robian::engine::FpsPublisher fpsPublisher = nullptr;
void publishFpsIfDue() {
    if (!fpsOverlayEnabled.load() || (liveConfigPath.empty() && !fpsPublisher)) return;
    int64_t now = nowNs(), last = lastFpsPublishNs.load();
    if (!last) {
        lastFpsPublishNs.compare_exchange_strong(last, now);
        return;
    }
    if (now - last < 1000000000LL || !lastFpsPublishNs.compare_exchange_strong(last, now)) return;
    double seconds = double(now - last) / 1000000000.0;
    const uint64_t nativeCount = nativePresents.exchange(0);
    int native = int(std::lround(nativeCount / seconds));
    const int frameTenths = nativeCount > 0 ? int(std::lround(seconds * 10000.0 / double(nativeCount))) : 0;
    int extra = int(std::lround(generatedPresents.exchange(0) / seconds));
    const int displayed =
        displayedMetricSources.load() > 0 ? int(std::lround(displayedPresents.exchange(0) / seconds)) : -1;
    if (displayed < 0) displayedPresents = 0;
    if (fpsPublisher) {
        fpsPublisher(native, extra, displayed, frameTenths);
        return;
    }
    std::string path = liveConfigPath + ".fps." + std::to_string(getpid());
    std::string temporary = path + ".tmp";
    {
        std::ofstream output(temporary, std::ios::trunc);
        if (!output) return;
        output << native << ' ' << extra << ' ' << frameTenths << ' ' << displayed << '\n';
    }
    std::rename(temporary.c_str(), path.c_str());
}
// Frames the game presented, for the diagnostics' frame watchdog.
std::atomic<int64_t> presentedFrameCount{0};
void recordFps(bool generated) {
    if (!generated) presentedFrameCount.fetch_add(1, std::memory_order_relaxed);
    if (!fpsOverlayEnabled.load() || (liveConfigPath.empty() && !fpsPublisher)) return;
    (generated ? generatedPresents : nativePresents).fetch_add(1);
    publishFpsIfDue();
}
void recordGeneratedFrame() { recordFps(true); }
// Frame generation's output, real and generated frames alike: frame blending
// first (the frames merged into each refresh), then motion blur, timed by
// when each frame is shown. The presenter has already corrected the colors.
// Its surface is never multisampled.
void presenterEffects(EGLDisplay display, EGLSurface surface, int64_t intervalNs) {
    virtual_blur::drawFrameBlendGles(display, surface, false, intervalNs);
    virtual_blur::drawGles(display, surface, intervalNs);
}
void presenterEffectsRelease(EGLDisplay display, EGLSurface surface, EGLContext context) {
    virtual_blur::releaseSurface(display, surface);
    virtual_blur::releaseContext(context);
}
void setDisplayedSourceActive(bool active) {
    if (active) {
        displayedMetricSources.fetch_add(1);
    } else {
        uint32_t sources = displayedMetricSources.load();
        while (sources > 0 && !displayedMetricSources.compare_exchange_weak(sources, sources - 1)) {}
    }
    publishFpsIfDue();
}
float displayCeilingHz() {
    return virtual_blur::displayCeiling(configuredDisplayRate.load(), physicalMaxRefreshRate.load());
}
// Values of VIRTUAL_UPSCALER, as written by the app (core/Upscaler.kt).
static int parseUpscalerMode(const std::string& value) {
    if (value == "SGSR") return virtual_blur::UpscaleSgsr;
    if (value == "SGSR Quality") return virtual_blur::UpscaleSgsrQuality;
    if (value == "Nearest") return virtual_blur::UpscaleNearest;
    return virtual_blur::UpscaleOff;
}
// The FILTER_* setting |key| names in |filters|, or null.
static int* filterSetting(virtual_blur::ColorFilterValues& filters, const std::string& key) {
    if (key == "FILTER_RED") return &filters.red;
    if (key == "FILTER_GREEN") return &filters.green;
    if (key == "FILTER_BLUE") return &filters.blue;
    if (key == "FILTER_SATURATION") return &filters.saturation;
    if (key == "FILTER_EXPOSURE") return &filters.exposure;
    if (key == "FILTER_CONTRAST") return &filters.contrast;
    if (key == "FILTER_VIBRANCE") return &filters.vibrance;
    if (key == "FILTER_TEMPERATURE") return &filters.temperature;
    if (key == "FILTER_TINT") return &filters.tint;
    if (key == "FILTER_SHADOWS") return &filters.shadows;
    if (key == "FILTER_HIGHLIGHTS") return &filters.highlights;
    if (key == "FILTER_HUE") return &filters.hue;
    return nullptr;
}
// The screen recorder's settings (core/recorder/RecorderSettings.kt). The
// blending and the saved file are the app's; these are what the recording takes.
static int positiveSetting(const std::string& value, int highest) {
    const int number = std::atoi(value.c_str());
    return number > 0 ? std::min(number, highest) : 0;
}
static void readRecorderSetting(robian::recorder::Settings& recorder, const std::string& key, const std::string& value) {
    if (key == "VIRTUAL_RECORDER")
        recorder.enabled = value == "true";
    else if (key == "VIRTUAL_RECORDER_SESSION") {
        recorder.session = value;
        recorder.hasSession = true;
    }
    else if (key == "VIRTUAL_RECORDER_CAPTURE_FPS")
        recorder.captureFps = positiveSetting(value, 1000);
    else if (key == "VIRTUAL_RECORDER_RESOLUTION") {
        const int number = std::atoi(value.c_str());
        if (!value.empty() && value.back() == '%')
            recorder.resolution = number > 0 ? -std::clamp(number, 10, 100) : 0;
        else
            recorder.resolution = number >= 144 && number <= 4320 ? number : 0;
    } else if (key == "VIRTUAL_RECORDER_CODEC")
        recorder.codec = value == "avc"   ? robian::recorder::CodecAvc
                         : value == "av1" ? robian::recorder::CodecAv1
                                          : robian::recorder::CodecHevc;
    else if (key == "VIRTUAL_RECORDER_QUALITY")
        recorder.quality = value == "Low"      ? .5f
                           : value == "Medium" ? 1.f
                           : value == "Ultra"  ? 2.5f
                           : value == "Custom" ? 0.f
                                               : 1.6f;
    else if (key == "VIRTUAL_RECORDER_BITRATE")
        recorder.bitrateMbps = positiveSetting(value, 1000);
    else if (key == "VIRTUAL_RECORDER_BITRATE_MODE")
        recorder.constantBitrate = value == "cbr";
    else if (key == "VIRTUAL_RECORDER_KEYFRAME")
        recorder.keyframeSeconds = std::clamp(std::atoi(value.c_str()), 1, 10);
    else if (key == "VIRTUAL_RECORDER_ENCODE_LIMIT")
        recorder.encodeLimit = positiveSetting(value, 1000);
    else if (key == "VIRTUAL_RECORDER_AUDIO")
        recorder.internalAudio = value != "mic" && value != "mute";
    else if (key == "VIRTUAL_RECORDER_LIMIT_MINUTES")
        recorder.limitMinutes = positiveSetting(value, 24 * 60);
    else if (key == "VIRTUAL_RECORDER_PAUSED")
        recorder.paused = value == "true";
    else if (key == "VIRTUAL_RECORDER_MUTE_GAME")
        recorder.muteGame = value == "true";
    else if (key == "VIRTUAL_RECORDER_LIMIT_MB")
        recorder.limitMb = positiveSetting(value, 1024 * 1024);
}
// Where the recorder keeps recordings: "recordings" beside the folder of the
// game profiles (the app's files in the virtual environment, the game's own in
// a patched game). The module's game reads its profile from the companion and
// keeps them in its own data, where the app reaches them as root.
static std::string recordingsFolder() {
    if (!liveConfigPath.empty()) {
        const std::string config = liveConfigPath.substr(0, liveConfigPath.rfind('/'));
        return config.substr(0, config.rfind('/')) + "/recordings";
    }
    static const std::string own = [] {
        std::string package;
        std::ifstream cmdline("/proc/self/cmdline");
        std::getline(cmdline, package, '\0');
        package = package.substr(0, package.find(':'));
        if (package.empty() || package.find('/') != std::string::npos) return std::string();
        return "/data/user/" + std::to_string(getuid() / 100000) + "/" + package + "/files/robian/recordings";
    }();
    return own;
}
void applyConfig(std::istream& input) {
    std::string line;
    int upscaler = virtual_blur::UpscaleOff;
    float fps = 0.f, screenHz = 0.f;
    bool maxFps = false, blur = false, frameGen = false, showFps = false, reportFps = false, unlockFps = false;
    int frameGenLevel = 2;
    // Real + generated frames a second: 0 (or absent) = the default 120,
    // "max" = no cap.
    float generatedCap = 120.f;
    // Frame generation mode: quality (or absent, or a retired mode), gamefirst.
    int frameGenMode = 0;
    bool hardwareMotion = false, forceGeneration = false, guessAhead = false;
    int frameGenScale = 100;
    auto options = virtual_blur::settings();
    virtual_blur::ColorFilterValues filters;
    int antiAliasing = virtual_blur::AntiAliasOff;
    int smaaQuality = 2;
    float fxaaStrength = 0.75f, fxaaPrecision = 0.5f;
    bool frameBlend = false;
    float frameBlendShutter = 1.f;
    bool holdGame = false;
    int sensitivity = 0;
    robian::recorder::Settings recorder;
    std::string shaderValues;
    while (std::getline(input, line)) {
        auto split = line.find('=');
        if (split == std::string::npos) continue;
        auto key = line.substr(0, split), value = line.substr(split + 1);
        if (key == "SCREEN_FPS" || key == "GAME_FPS") {
            char* end = nullptr;
            const auto parsed = std::strtof(value.c_str(), &end);
            const float rate = end != value.c_str() && *end == '\0' ? virtual_blur::validFrameRate(parsed) : 0.f;
            if (key == "SCREEN_FPS") {
                screenHz = rate;
                maxFps = value == "Max" || value == "max";
            } else {
                fps = rate;
                // Unlimited game FPS also lets the game's frames past vsync.
                unlockFps = value == "max" || value == "Max";
            }
        } else if (key == "VIRTUAL_MOTION_BLUR")
            blur = value == "true";
        else if (key == "VIRTUAL_FRAMEGEN_X2")
            frameGen = value == "true";
        else if (key == "VIRTUAL_FRAMEGEN_LEVEL") {
            int level = std::atoi(value.c_str());
            frameGenLevel = level >= 1 ? std::min(level, framegen::kMaxMultiplier) : 2;
        } else if (key == "VIRTUAL_FRAMEGEN_MODE")
            frameGenMode = value == "gamefirst" ? 1 : 0;
        else if (key == "VIRTUAL_FRAMEGEN_HW_MOTION")
            hardwareMotion = value == "true";
        else if (key == "VIRTUAL_FRAMEGEN_FORCE")
            forceGeneration = value == "true";
        else if (key == "VIRTUAL_FRAMEGEN_AHEAD")
            guessAhead = value == "true";
        else if (key == "VIRTUAL_FRAMEGEN_SCALE") {
            const int percent = std::atoi(value.c_str());
            frameGenScale = percent > 0 ? percent : 100;
        } else if (key == "VIRTUAL_FRAMEGEN_MAX_GENERATED") {
            if (value == "max" || value == "Max")
                generatedCap = 0.f;
            else {
                const int cap = std::atoi(value.c_str());
                generatedCap = cap > 0 ? float(std::clamp(cap, 10, 1000)) : 120.f;
            }
        } else if (key == "VIRTUAL_FPS_OVERLAY")
            showFps = value == "true";
        else if (key == "VIRTUAL_FPS_REPORT")
            reportFps = value == "true";
        else if (key == "VIRTUAL_UPSCALER")
            upscaler = parseUpscalerMode(value);
        else if (key == "VIRTUAL_LOW_LATENCY")
            holdGame = value == "true";
        else if (key == "VIRTUAL_TOUCH_SENSITIVITY")
            sensitivity = std::clamp(std::atoi(value.c_str()), -5, 10);
        else if (key == "VIRTUAL_MOTION_BLUR_DEBUG")
            options.debug = value == "true";
        else if (key == "VIRTUAL_BLUR_LOG")
            options.blurLog = value == "true";
        else if (key == "VIRTUAL_MOTION_BLUR_STRENGTH")
            options.strength = std::clamp(std::strtof(value.c_str(), nullptr), 0.f, 8.f);
        else if (key == "VIRTUAL_MOTION_BLUR_EXPOSURE_MS")
            options.exposureMs = std::clamp(std::strtof(value.c_str(), nullptr), 1.f, 50.f);
        else if (key == "VIRTUAL_MOTION_BLUR_HISTORY_SCALE")
            options.scale = std::clamp(std::atoi(value.c_str()), 1, 4);
        else if (key == "VIRTUAL_MOTION_BLUR_TIMEOUT_MS")
            options.timeoutMs = std::clamp(std::atoi(value.c_str()), 16, 250);
        else if (key == "VIRTUAL_MOTION_BLUR_MEMORY_MB")
            options.memoryMb = std::clamp(std::atoi(value.c_str()), 8, 128);
        else if (int* filter = filterSetting(filters, key))
            *filter = std::atoi(value.c_str());
        else if (key == "FILTER_HSL") {
            // The 18 bands, comma separated.
            const char* at = value.c_str();
            for (int i = 0; i < 18 && *at; ++i) {
                char* end = nullptr;
                filters.bands[i] = int(std::strtol(at, &end, 10));
                at = *end == ',' ? end + 1 : end;
            }
        } else if (key == "VIRTUAL_ANTI_ALIASING")
            antiAliasing = value == "FXAA"   ? virtual_blur::AntiAliasFxaa
                           : value == "SMAA" ? virtual_blur::AntiAliasSmaa
                                             : virtual_blur::AntiAliasOff;
        else if (key == "VIRTUAL_SMAA_QUALITY")
            smaaQuality = value == "Low" ? 0 : value == "Medium" ? 1 : value == "Ultra" ? 3 : 2;
        else if (key == "VIRTUAL_FXAA_STRENGTH")
            fxaaStrength = std::clamp(std::strtof(value.c_str(), nullptr) / 100.f, 0.f, 1.f);
        else if (key == "VIRTUAL_FXAA_PRECISION")
            fxaaPrecision = std::clamp(std::strtof(value.c_str(), nullptr) / 100.f, 0.f, 1.f);
        else if (key == "VIRTUAL_FRAME_BLENDING")
            frameBlend = value == "true";
        else if (key == "VIRTUAL_FRAME_BLENDING_SHUTTER")
            frameBlendShutter = std::clamp(std::strtof(value.c_str(), nullptr) / 100.f, 0.1f, 1.f);
        else if (key.rfind("VIRTUAL_RECORDER", 0) == 0)
            readRecorderSetting(recorder, key, value);
        else if (key == "VIRTUAL_SHADER_VALUES")
            shaderValues = value;
    }
    // Absent keys mean the defaults, not the last values seen.
    options.color = virtual_blur::colorFilter(filters);
    options.antiAliasing = antiAliasing;
    options.fxaaStrength = fxaaStrength;
    options.fxaaPrecision = fxaaPrecision;
    options.smaaQuality = smaaQuality;
    interval = int64_t(virtual_blur::frameRatePeriod(fps));
    configuredDisplayRate = screenHz;
    // Frame blending merges frames down to the rate the display shows.
    options.frameBlend = frameBlend ? frameBlendShutter : 0.f;
    options.displayHz = displayCeilingHz();
    bypassVsync = maxFps || unlockFps;
    lowLatency = holdGame;
    touchSensitivity = sensitivity;
    robian::shader_mods::applyValues(shaderValues);
    // Windows pick up a new upscaler mode at their next swap.
    upscalerMode = upscaler;
    // The app's menu sets the second one while it is open, to show the figures itself.
    showFps = showFps || reportFps;
    if (!showFps && fpsOverlayEnabled.exchange(false)) {
        nativePresents = 0;
        generatedPresents = 0;
        displayedPresents = 0;
        lastFpsPublishNs = 0;
    } else if (showFps && !fpsOverlayEnabled.exchange(true)) {
        nativePresents = 0;
        generatedPresents = 0;
        displayedPresents = 0;
        lastFpsPublishNs = 0;
    }
    if (virtual_blur::enabled() != blur) virtual_blur::configure(blur);
    framegen::configure(frameGen ? frameGenLevel : 1);
    framegen::setPacing(displayCeilingHz(), interval.load());
    framegen::setGeneratedCap(generatedCap);
    framegen::setMode(frameGenMode);
    framegen::setHardwareMotion(hardwareMotion);
    framegen::setForceGeneration(forceGeneration);
    framegen::setGuessAhead(guessAhead);
    framegen::setGeneratedScale(frameGenScale);
    framegen::setFrameBlending(options.frameBlend);
    framegen::setColorCorrection(options.color);
    recorder.folder = recordingsFolder();
    robian::recorder::configure(recorder);
    const auto previous = virtual_blur::settings();
    if (previous.strength != options.strength || previous.exposureMs != options.exposureMs ||
        previous.scale != options.scale || previous.timeoutMs != options.timeoutMs ||
        previous.memoryMb != options.memoryMb || previous.debug != options.debug ||
        previous.blurLog != options.blurLog || previous.color != options.color ||
        previous.antiAliasing != options.antiAliasing || previous.fxaaStrength != options.fxaaStrength ||
        previous.fxaaPrecision != options.fxaaPrecision || previous.smaaQuality != options.smaaQuality ||
        previous.frameBlend != options.frameBlend || previous.displayHz != options.displayHz)
        virtual_blur::configureSettings(options);
}
// Re-reads the profile file at most four times a second. Only the virtual
// target has a readable file; the module applies text its companion sent.
void refreshLiveConfig() {
#if ENGINE_HAS_LIVE_CONFIG_FILE
    if (liveConfigPath.empty()) return;
    const int64_t now = nowNs();
    int64_t next = nextLiveConfigCheckNs.load();
    if (now < next || !nextLiveConfigCheckNs.compare_exchange_strong(next, now + 250000000LL)) return;
    std::ifstream input(liveConfigPath);
    if (!input) return;
    applyConfig(input);
#endif
}
}  // namespace robian::screen
