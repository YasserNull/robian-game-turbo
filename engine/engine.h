#pragma once
#include "target.h"
#include <string>
#include <utility>
#include <vector>

// Control surface of the shared graphics engine (resolution/FPS/upscaler hooks,
// motion blur, frame generation, GPU identity). Each target calls this from
// its own host glue: JNI in the virtual environment, Zygisk in the module.
namespace robian::engine {

// What the environment running the game knows when it starts the engine.
struct Host {
    // The real display, so reduced windows can be shown at its size; 0 when not known yet.
    int displayWidth = 0, displayHeight = 0;
    float displayMaxRefreshRate = 0.f;
    // False for a host that does not scale Android's own drawing (WindowRaster).
    bool scalesAndroidUi = true;
    // The CPU chosen in the app (cpuinfo_<package>), served as /proc/cpuinfo when the
    // profile names a SoC model; empty to leave it. startFromFile reads it itself.
    std::string cpuInfo;
    // The folder the game's own shaders are saved in while VIRTUAL_SHADER_CAPTURE is on
    // (engine/shaderdump). startFromFile has a place for it beside the profile.
    std::string shaderCapture;
    // Where the files of the turned-on shader mods are (engine/shadermods): the path of one is this with
    // the mod's id at the end. startFromFile knows the place beside the profile.
    std::string shaderMods;
    // The file of the shader mods' details log while VIRTUAL_SHADER_LOG is on (engine/shadermods/journal.h).
    // startFromFile has a place for it beside the profile.
    std::string shaderLog;
};
// Starts the engine for a game from its profile text (key=value lines as the
// app writes them) and installs its hooks. Every environment starts it this
// way, so a profile means the same in each, the device it reports included
// (engine/device). Call after loadGraphicsLibraries where the host needs it,
// and before the game draws; then device::applyBuildFields where there is JNI.
void start(const std::string& profile, const Host& host);
#if ENGINE_HAS_LIVE_CONFIG_FILE
// The same from the profile file, then follows the file's changes.
void startFromFile(const std::string& path, const Host& host);
#endif

// Receives native, generated and displayed frames per second once a second
// (displayed is -1 when unknown). Without one the engine writes the counter
// file beside the profile, which only the virtual target can do.
// frameTenths: average time between the game's frames, in tenths of a millisecond (0 = unknown).
using FpsPublisher = void (*)(int nativeFps, int generatedFps, int displayedFps, int frameTenths);
void setFpsPublisher(FpsPublisher publisher);

void setDisplayMaxRefreshRate(float fps);
// Reduced render size and the game's frame cap; 0 leaves each unchanged.
void setScreen(int width, int height, float fps);
// The real display size, so reduced windows can be shown at that size.
void setWindowSize(int width, int height);
// False for a host that does not scale Android's own drawing (WindowRaster):
// its windows then keep their size, and only the game's are reduced. Call
// before any window is made.
void setAndroidUiReduced(bool reduced);
// True while the game's activity is a NativeActivity: its window then answers
// with the reduced size too (ANativeWindow_getWidth), as its display does.
void setNativeActivity(bool value);
// The density a game's native code reads from its configuration; 0: the display's own.
// |follows|: it is the display's, reduced as the resolution is, and not one the player chose.
void setDisplayDensity(int dpi, bool follows);
// Whether the game maps its touches from window pixels itself: it keeps the display's density then.
bool mapsWindowTouches();
long long presentedFrames();
// {scaleX, scaleY} from window pixels into the game's drawing size.
void touchScale(float out[2]);
// Nanoseconds between the game's frames under its cap (GAME_FPS), as it is set now; 0 without one.
long long gameFrameInterval();
// VIRTUAL_LOW_LATENCY as it is now. A host that can then asks Android for each touch as it comes.
bool lowLatencyWanted();
// VIRTUAL_TOUCH_SENSITIVITY as it is now: -5 to 10, 0 keeps the touch speed (TouchSensitivity).
int touchSensitivityWanted();
void setUpscaler(int mode);

// Profile text (key=value lines) as written by the app. The virtual target also
// re-reads a file; the module applies text it received from its companion.
void applyConfigText(const std::string& text);
// The keys of the same text that are read once at launch: GPU identity, MSAA,
// texture quality. Call before the hooks are installed.
void applyLaunchText(const std::string& text);
// Each key=value line of such a text, its value unescaped as java.util.Properties wrote it.
std::vector<std::pair<std::string, std::string>> profileEntries(const std::string& text);
// A key's value in such a text, or an empty string.
std::string profileValue(const std::string& text, const std::string& key);
#if ENGINE_HAS_LIVE_CONFIG_FILE
void setLiveConfigPath(const std::string& path);
#endif

void setMotionBlur(bool enabled);
void setMotionBlurSettings(float strength, float exposureMs, int scale, int timeoutMs, int memoryMb, bool debug,
                           bool blurLog);

// GPU identity keys (GPU_NAME, GPU_VENDOR, ...). Applies once.
void setGpuConfig(const std::vector<std::pair<std::string, std::string>>& options);

// Installs the EGL/Vulkan/native-window hooks. Safe to call repeatedly.
// Makes EGL/GLES callable. Call before anything else that may draw; returns
// false when the graphics libraries cannot be used (then do not install hooks).
bool loadGraphicsLibraries();

// MSAA limit (VIRTUAL_MSAA): 1, 2 or 4 samples at most; anything else is no limit.
// Read once at launch, before the game creates its surfaces.
void setMsaa(int samples);
// Texture quality (VIRTUAL_LOD_BIAS, VIRTUAL_TEXTURE_FILTERING, VIRTUAL_ANISOTROPY).
// Read once at launch, before the game sets up its textures.
void setTextureSettings(float lodBias, int filtering, int anisotropy);
void installHooks();

// Frame generation without the hooks, for a surface the app renders itself
// (the test screen): frame blending and the generated-frame counter go
// through the same output path as a game's. recordNativeFrame counts one
// frame the app queued.
void startFrameGenerationOutput();
void recordNativeFrame();

}  // namespace robian::engine
