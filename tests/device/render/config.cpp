// Every setting the engine reads live from the profile: its values, its limits, and its default once it is gone.
#include "../../../engine/engine.h"
#include "../../../engine/framegen/internal.h"
#include "../../../engine/screen/internal.h"
#include "../../../engine/shadermods/state.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <functional>
#include <string>
#include <vector>

namespace {
using Read = std::function<double()>;
struct Value {
    const char* text;
    double want;
};
struct Setting {
    const char* key;
    double initial;  // without the key
    Read read;
    std::vector<Value> values;
    const char* with = "";  // settings it needs
};

const std::vector<Setting>& settings() {
    namespace screen = robian::screen;
    using virtual_blur::settings;
    static const Read color[] = {
        [] { return settings().color.correction[0]; }, [] { return settings().color.correction[1]; },
        [] { return settings().color.correction[2]; }, [] { return settings().color.correction[3]; },
        [] { return settings().color.tone[0]; },       [] { return settings().color.tone[1]; },
        [] { return settings().color.tone[2]; },       [] { return settings().color.tone[3]; },
        [] { return settings().color.bands[18]; },     [] { return settings().color.bands[17]; }};
    static const Read multiplier = [] { return framegen::multiplier(); };
    static const Read fps = [] { return screen::interval.load() ? 1e9 / double(screen::interval.load()) : 0.; };
    static const Read counter = [] { return screen::fpsOverlayEnabled.load(); };
    static const std::vector<Setting> all{
        {"VIRTUAL_FRAMEGEN_X2", 1, multiplier, {{"true", 2}, {"false", 1}, {"1", 1}}},
        {"VIRTUAL_FRAMEGEN_LEVEL",
         2,
         multiplier,
         {{"1", 1}, {"3", 3}, {"16", 16}, {"99", 16}, {"0", 2}, {"-4", 2}, {"x", 2}},
         "VIRTUAL_FRAMEGEN_X2=true"},
        {"VIRTUAL_FRAMEGEN_MODE",
         0,
         [] { return framegen::pacing().mode; },
         {{"gamefirst", 1}, {"quality", 0}, {"balanced", 0}}},
        {"VIRTUAL_FRAMEGEN_HW_MOTION",
         0,
         [] { return framegen::pacing().hardwareMotion; },
         {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_FRAMEGEN_FORCE", 0, [] { return framegen::pacing().force; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_FRAMEGEN_AHEAD", 0, [] { return framegen::pacing().ahead; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_FRAMEGEN_SCALE",
         100,
         [] { return framegen::pacing().scale; },
         {{"50", 50}, {"70", 70}, {"10", 50}, {"200", 100}, {"0", 100}, {"x", 100}}},
        {"VIRTUAL_FRAMEGEN_MAX_GENERATED",
         120,
         [] { return framegen::pacing().generatedCapFps; },
         {{"max", 0}, {"Max", 0}, {"60", 60}, {"5", 10}, {"5000", 1000}, {"0", 120}, {"x", 120}}},
        {"GAME_FPS", 0, fps, {{"30", 30}, {"90.5", 90.5}, {"max", 0}, {"Default", 0}, {"-5", 0}, {"9999", 0}}},
        {"SCREEN_FPS",
         0,
         [] { return screen::configuredDisplayRate.load(); },
         {{"60", 60}, {"144", 144}, {"Max", 0}, {"60x", 0}}},
        {"SCREEN_FPS", 0, [] { return screen::bypassVsync.load(); }, {{"max", 1}, {"Max", 1}, {"60", 0}}},
        {"GAME_FPS", 0, [] { return screen::bypassVsync.load(); }, {{"max", 1}, {"30", 0}}},
        {"VIRTUAL_UPSCALER",
         0,
         [] { return screen::upscalerMode.load(); },
         {{"SGSR", 1}, {"SGSR Quality", 2}, {"Nearest", 3}, {"Off", 0}, {"FSR", 0}}},
        {"VIRTUAL_LOW_LATENCY", 0, [] { return screen::lowLatency.load(); }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_TOUCH_SENSITIVITY",
         0,
         [] { return robian::engine::touchSensitivityWanted(); },
         {{"4", 4}, {"-5", -5}, {"-9", -5}, {"50", 10}, {"x", 0}}},
        {"VIRTUAL_FPS_OVERLAY", 0, counter, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_FPS_REPORT", 0, counter, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_MOTION_BLUR", 0, [] { return virtual_blur::enabled(); }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_ANTI_ALIASING",
         0,
         [] { return settings().antiAliasing; },
         {{"FXAA", 1}, {"SMAA", 2}, {"Off", 0}, {"TAA", 0}}},
        {"VIRTUAL_SMAA_QUALITY",
         2,
         [] { return settings().smaaQuality; },
         {{"Low", 0}, {"Medium", 1}, {"High", 2}, {"Ultra", 3}, {"x", 2}}},
        {"VIRTUAL_FXAA_STRENGTH", .75, [] { return settings().fxaaStrength; }, {{"0", 0}, {"40", .4}, {"300", 1}}},
        {"VIRTUAL_FXAA_PRECISION", .5, [] { return settings().fxaaPrecision; }, {{"0", 0}, {"90", .9}, {"-3", 0}}},
        {"VIRTUAL_FRAME_BLENDING", 0, [] { return settings().frameBlend; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_FRAME_BLENDING_SHUTTER",
         1,
         [] { return settings().frameBlend; },
         {{"50", .5}, {"1", .1}, {"400", 1}},
         "VIRTUAL_FRAME_BLENDING=true"},
        // Of the mod startMod starts.
        {"VIRTUAL_SHADER_VALUES",
         .5,
         [] { return robian::shader_mods::state() ? robian::shader_mods::state()->uniforms[0].value[0] : NAN; },
         {{"mod/size 1.5", 1.5}, {"other/size 1;mod/size 0", 0}, {"mod/size 9", .5}, {"mod/size", .5}, {"x", .5}}},
        {"FILTER_RED", 1, color[0], {{"0", 0}, {"51", .2}, {"999", 1}}},
        {"FILTER_GREEN", 1, color[1], {{"0", 0}, {"-1", 0}}},
        {"FILTER_BLUE", 1, color[2], {{"0", 0}, {"255", 1}}},
        {"FILTER_SATURATION", 1, color[3], {{"0", 0}, {"200", 2}, {"900", 2}}},
        {"FILTER_EXPOSURE", 1, color[0], {{"100", 2}, {"-100", .5}}},
        {"FILTER_TEMPERATURE", 1, color[0], {{"100", 1.2}, {"-100", .8}}},
        {"FILTER_TINT", 1, color[1], {{"100", .8}, {"-100", 1.2}}},
        {"FILTER_CONTRAST", 0, color[4], {{"50", .5}, {"-400", -1}}},
        {"FILTER_SHADOWS", 0, color[5], {{"50", .5}}},
        {"FILTER_HIGHLIGHTS", 0, color[6], {{"50", .5}}},
        {"FILTER_VIBRANCE", 0, color[7], {{"50", .5}}},
        {"FILTER_HUE", 0, color[8], {{"90", .5}, {"-180", -1}}},
        {"FILTER_HSL", 0, color[9], {{"0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,40", .4}, {"9,9", 0}, {"", 0}}},
        // The screen recorder (the session id starts a recording: the "recorder" features in main.cpp).
        {"VIRTUAL_RECORDER", 0, [] { return robian::recorder::settings().enabled; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_RECORDER_CAPTURE_FPS",
         0,
         [] { return robian::recorder::settings().captureFps; },
         {{"240", 240}, {"all", 0}, {"5000", 1000}, {"-3", 0}}},
        {"VIRTUAL_RECORDER_RESOLUTION",
         0,
         [] { return robian::recorder::settings().resolution; },
         {{"1080", 1080}, {"70%", -70}, {"5%", -10}, {"game", 0}, {"20", 0}}},
        {"VIRTUAL_RECORDER_CODEC",
         0,
         [] { return robian::recorder::settings().codec; },
         {{"avc", 1}, {"av1", 2}, {"hevc", 0}, {"vp9", 0}}},
        {"VIRTUAL_RECORDER_KEYFRAME", 1, [] { return robian::recorder::settings().keyframeSeconds; }, {{"5", 5}, {"0", 1}, {"99", 10}}},
        {"VIRTUAL_RECORDER_QUALITY",
         1.6,
         [] { return robian::recorder::settings().quality; },
         {{"Low", .5}, {"Medium", 1}, {"Ultra", 2.5}, {"Custom", 0}, {"High", 1.6}, {"best", 1.6}}},
        {"VIRTUAL_RECORDER_BITRATE", 0, [] { return robian::recorder::settings().bitrateMbps; }, {{"50", 50}, {"auto", 0}}},
        {"VIRTUAL_RECORDER_BITRATE_MODE",
         0,
         [] { return robian::recorder::settings().constantBitrate; },
         {{"cbr", 1}, {"vbr", 0}}},
        {"VIRTUAL_RECORDER_ENCODE_LIMIT",
         0,
         [] { return robian::recorder::settings().encodeLimit; },
         {{"240", 240}, {"0", 0}, {"x", 0}}},
        {"VIRTUAL_RECORDER_AUDIO",
         1,
         [] { return robian::recorder::settings().internalAudio; },
         {{"mic", 0}, {"mute", 0}, {"both", 1}, {"internal", 1}}},
        {"VIRTUAL_RECORDER_LIMIT_MINUTES",
         0,
         [] { return robian::recorder::settings().limitMinutes; },
         {{"10", 10}, {"0", 0}}},
        {"VIRTUAL_RECORDER_PAUSED", 0, [] { return robian::recorder::settings().paused; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_RECORDER_MUTE_GAME", 0, [] { return robian::recorder::settings().muteGame; }, {{"true", 1}, {"no", 0}}},
        {"VIRTUAL_RECORDER_LIMIT_MB", 0, [] { return robian::recorder::settings().limitMb; }, {{"500", 500}, {"-1", 0}}},
        // Kept as they were when the key is gone: the blur's own tuning.
        {"VIRTUAL_MOTION_BLUR_DEBUG", NAN, [] { return settings().debug; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_BLUR_LOG", NAN, [] { return settings().blurLog; }, {{"true", 1}, {"false", 0}}},
        {"VIRTUAL_MOTION_BLUR_STRENGTH", NAN, [] { return settings().strength; }, {{"2.5", 2.5}, {"99", 8}}},
        {"VIRTUAL_MOTION_BLUR_EXPOSURE_MS", NAN, [] { return settings().exposureMs; }, {{"20", 20}, {"0", 1}}},
        {"VIRTUAL_MOTION_BLUR_HISTORY_SCALE", NAN, [] { return settings().scale; }, {{"2", 2}, {"9", 4}}},
        {"VIRTUAL_MOTION_BLUR_TIMEOUT_MS", NAN, [] { return settings().timeoutMs; }, {{"100", 100}, {"1", 16}}},
        {"VIRTUAL_MOTION_BLUR_MEMORY_MB", NAN, [] { return settings().memoryMb; }, {{"64", 64}, {"999", 128}}},
    };
    return all;
}

// A shader mod with one setting, for VIRTUAL_SHADER_VALUES.
void startMod() {
    const char* folder = std::getenv("TMPDIR");
    const std::string path = std::string(folder ? folder : "/data/local/tmp") + "/config-" + std::to_string(getpid());
    std::ofstream(path + "mod") << "robian-shader-mod 1\nid mod\nsetting size float 0.5 0 2\nuniform size u_size\n"
                                   "gles 1 4\nvoid\nend\n";
    robian::shader_mods::Options options;
    options.files = path;
    options.mods = "mod";
    robian::shader_mods::start(options);
    std::remove((path + "mod").c_str());
}

int failed = 0, checked = 0;
void expect(const std::string& profile, double got, double want) {
    ++checked;
    if (std::abs(got - want) < .002 * std::max(1., std::abs(want))) return;
    ++failed;
    std::string shown = profile;
    for (char& c : shown)
        if (c == '\n') c = ' ';
    std::printf("[ FAIL ] %s: %g instead of %g\n", shown.c_str(), got, want);
}
}  // namespace

int main(int count, char** arguments) {
    // The keys tested, for the app's side of the same contract.
    if (count > 1 && std::string(arguments[1]) == "--keys") {
        for (const Setting& setting : settings()) std::printf("%s\n", setting.key);
        return 0;
    }
    namespace engine = robian::engine;
    startMod();
    for (const Setting& setting : settings()) {
        const std::string with = std::string(setting.with) + "\n";
        for (const Value& value : setting.values) {
            const std::string line = std::string(setting.key) + "=" + value.text;
            engine::applyConfigText(with + line + "\n");
            expect(with + line, setting.read(), value.want);
            if (std::isnan(setting.initial)) continue;
            engine::applyConfigText(with);
            expect(with + "(" + line + " taken out)", setting.read(), setting.initial);
        }
    }
    // Lines that are no settings change nothing.
    engine::applyConfigText("#VIRTUAL_UPSCALER=SGSR\nVIRTUAL_UPSCALER\n=\n\nUNKNOWN=1\nGAME_FPS=30\n");
    expect("broken lines", robian::screen::upscalerMode, 0);
    expect("the line after them", robian::screen::interval ? 1 : 0, 1);
    // As java.util.Properties writes them.
    const std::string saved = "GPU_NAME=Adreno\\: 750 \\=\\u0041\nSCREEN_RESOLUTION= 792x360 \nGPU_NAME=\\#2\\\\\n";
    const auto entries = engine::profileEntries(saved);
    expect("escaped value", entries.size() == 3 && entries[0].second == "Adreno: 750 =A", 1);
    expect("the last of a key twice", engine::profileValue(saved, "GPU_NAME") == "#2\\", 1);
    expect("spaces around a value", engine::profileValue(saved, "SCREEN_RESOLUTION") == "792x360", 1);
    std::printf("%s settings: %d checks, %d failed\n", failed ? "[ FAIL ]" : "[  OK  ]", checked, failed);
    std::fflush(stdout);
    _exit(failed ? 1 : 0);
}
