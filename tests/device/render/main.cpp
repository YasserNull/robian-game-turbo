// Runs every feature of the engine on every way a game can draw, one process each.
#include "live.h"
#include "render.h"
#include "../../../engine/engine.h"
#include <jni.h>
#include <android/native_window_jni.h>
#include <dirent.h>
#include <signal.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <map>
#include <thread>

using namespace render;

namespace {
constexpr int kWidth = 1280, kHeight = 720;

const char* const kDraws[] = {
    "gles1", "gles2", "gles3.0",   "gles3.1",        "gles3.2",       "vulkan",        "vulkan-own",
    "cpu",   "hwui",  "hwui-over", "gles3.0-window", "vulkan-window", "vulkan-turned", "vulkan-arguments"};
bool isGles(const std::string& draw) { return draw.rfind("gles", 0) == 0; }
bool isVulkan(const std::string& draw) { return draw.rfind("vulkan", 0) == 0; }
// A NativeActivity game that takes its size from its window; turned: made before the display rotates.
bool byWindow(const std::string& draw) {
    return draw == "gles3.0-window" || draw == "vulkan-window" || draw == "vulkan-turned";
}
// A NativeActivity game that renders at the size in its launch arguments and maps its touches itself.
bool byArguments(const std::string& draw) { return draw == "vulkan-arguments"; }
// Games whose touches are followed too, and the features that change where one could land.
const char* const kTouched[] = {"gles3.0",       "gles3.0-window", "vulkan",
                                "vulkan-window", "vulkan-turned",  "vulkan-arguments"};
const char* const kTouchFeatures[] = {"off", "resolution", "resolution-reopen", "upscale-sgsr", "generator-upscale"};
bool isGpuGame(const std::string& draw) { return isGles(draw) || isVulkan(draw); }

Color noRed(Color c) { return {0, c.g, c.b}; }

struct Feature {
    const char* name;
    std::string profile;        // as the app writes it; commas stand for new lines
    int width = 0, height = 0;  // SCREEN_RESOLUTION
    bool fullSize = false;      // shown at the display's size though drawn smaller
    bool generated = false;     // more frames shown than drawn
    bool guessed = false;       // the last of them past the game's newest one
    bool unguessed = false;     // asked for, but nothing to guess from: the camera stands still
    int cap = 0;                // frames per second allowed
    int forced = 0;             // the multiplier Force has to reach, past the display's rate too
    int mostGenerated = 0;      // generated frames per second allowed, fewer than the game draws
    bool soft = false;          // blends edges
    int samples = 0;            // MSAA the game asks for
    int most = 0;               // MSAA it may get
    bool screenPixels = false;
    bool reopen = false;  // the surface goes and comes back, as in the background
    bool counter = false;
    int display = 120;  // Hz
    bool fast = false;  // draws as fast as it can
    bool recorded = false;  // the screen recorder records it, from the first frame to the last
    Color (*expected)(Color) = nullptr;
};

const std::vector<Feature>& features() {
    static const std::string x2 = "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_FORCE=true,VIRTUAL_FRAMEGEN_LEVEL=";
    static const std::vector<Feature> all = [] {
        std::vector<Feature> f;
        auto add = [&](const char* name, std::string profile) -> Feature& {
            f.push_back({name, std::move(profile)});
            return f.back();
        };
        auto small = [&](const char* name, std::string profile) -> Feature& {
            Feature& feature = add(name, std::move(profile));
            feature.width = 640;
            feature.height = 360;
            return feature;
        };
        add("off", "");
        add("reopen", "").reopen = true;
        small("resolution", "");
        small("resolution-screen-px", "").screenPixels = true;
        small("resolution-reopen", "").reopen = true;
        small("upscale-sgsr", "VIRTUAL_UPSCALER=SGSR").fullSize = true;
        small("upscale-sgsr-hq", "VIRTUAL_UPSCALER=SGSR Quality").fullSize = true;
        small("upscale-nearest", "VIRTUAL_UPSCALER=Nearest").fullSize = true;
        {
            Feature& u = small("upscale-screen-px", "VIRTUAL_UPSCALER=SGSR");
            u.fullSize = u.screenPixels = true;
        }
        add("display-rate", "SCREEN_FPS=60");
        add("game-fps", "GAME_FPS=30").cap = 30;
        add("game-fps-unlimited", "GAME_FPS=max");
        add("low-latency", "VIRTUAL_LOW_LATENCY=true");
        add("generator-x2", x2 + "2").generated = true;
        add("generator-x4", x2 + "4").generated = true;
        add("generator-game-first", x2 + "2,VIRTUAL_FRAMEGEN_MODE=gamefirst").generated = true;
        // Without Force, which leaves the mode and the load guard out.
        add("generator-plain", "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_LEVEL=2").generated = true;
        add("generator-plain-game-first",
            "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_LEVEL=2,VIRTUAL_FRAMEGEN_MODE=gamefirst")
            .generated = true;
        add("generator-half-scale", x2 + "2,VIRTUAL_FRAMEGEN_SCALE=50").generated = true;
        add("generator-hw-motion", x2 + "2,VIRTUAL_FRAMEGEN_HW_MOTION=true").generated = true;
        add("generator-scene", x2 + "2,VIRTUAL_FRAMEGEN_SCENE=true").generated = true;
        add("generator-scene-hw-motion", x2 + "2,VIRTUAL_FRAMEGEN_SCENE=true,VIRTUAL_FRAMEGEN_HW_MOTION=true")
            .generated = true;
        add("render-log", "VIRTUAL_RENDER_LOG=true");
        // "now" becomes a fresh session id when the run starts, as the app writes one when Start is pressed.
        static const std::string recorder = "VIRTUAL_RECORDER=true,VIRTUAL_RECORDER_AUDIO=mute,VIRTUAL_RECORDER_SESSION=now";
        add("recorder", recorder).recorded = true;
        {
            Feature& r = add("recorder-generator", x2 + "2," + recorder);
            r.generated = r.recorded = true;
        }
        add("render-log-generator", x2 + "2,VIRTUAL_RENDER_LOG=true").generated = true;
        {
            Feature& g = add("generator-ahead", x2 + "4,VIRTUAL_FRAMEGEN_AHEAD=true");
            g.generated = g.guessed = true;
        }
        {
            Feature& g = add("generator-ahead-still", x2 + "4,VIRTUAL_FRAMEGEN_AHEAD=true");
            g.generated = g.unguessed = true;
        }
        {
            Feature& g = add("generator-reopen", x2 + "2");
            g.generated = g.reopen = true;
        }
        for (const auto& [name, most] : {std::pair{"generator-most-10", 10}, {"generator-most-30", 30}}) {
            Feature& g = add(name, x2 + "4,VIRTUAL_FRAMEGEN_MAX_GENERATED=" + std::to_string(most));
            g.generated = true;
            g.mostGenerated = most;
        }
        // Force goes past the display's rate, whatever that is.
        for (const auto& [name, display, level] : {std::tuple{"generator-force-60hz-x2", 60, 2},
                                                   {"generator-force-60hz-x4", 60, 4},
                                                   {"generator-force-120hz-x4", 120, 4},
                                                   {"generator-force-120hz-x8", 120, 8}}) {
            Feature& g = add(
                name,
                "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_FORCE=true,VIRTUAL_FPS_OVERLAY=true,VIRTUAL_FRAMEGEN_MAX_GENERATED=max,VIRTUAL_FRAMEGEN_LEVEL=" +
                    std::to_string(level));
            g.generated = true;
            g.display = display;
            g.forced = level;
        }
        small("generator-resolution", x2 + "2").generated = true;
        {
            Feature& g = small("generator-upscale", x2 + "2,VIRTUAL_UPSCALER=SGSR");
            g.generated = g.fullSize = true;
        }
        // Merges the frames a slower display would drop.
        {
            Feature& b = add("frame-blending", "VIRTUAL_FRAME_BLENDING=true");
            b.soft = b.fast = true;
            b.display = 30;
        }
        add("motion-blur", "VIRTUAL_MOTION_BLUR=true,VIRTUAL_MOTION_BLUR_STRENGTH=8,VIRTUAL_MOTION_BLUR_EXPOSURE_MS=50")
            .soft = true;
        add("fxaa", "VIRTUAL_ANTI_ALIASING=FXAA,VIRTUAL_FXAA_STRENGTH=100,VIRTUAL_FXAA_PRECISION=100").soft = true;
        add("smaa", "VIRTUAL_ANTI_ALIASING=SMAA,VIRTUAL_SMAA_QUALITY=Ultra").soft = true;
        add("colors", "FILTER_RED=0").expected = noRed;
        {
            Feature& c = add("generator-colors", x2 + "2,FILTER_RED=0");
            c.generated = true;
            c.expected = noRed;
        }
        {
            Feature& m = add("msaa-game", "");
            m.samples = m.most = 4;
        }
        {
            Feature& m = add("msaa-off", "VIRTUAL_MSAA=1x");
            m.samples = 4;
            m.most = 1;
        }
        add("texture-lod", "VIRTUAL_LOD_BIAS=4");
        add("texture-fast", "VIRTUAL_TEXTURE_FILTERING=Performance,VIRTUAL_ANISOTROPY=16");
        add("gpu-name", "GPU_NAME=Test GPU 900,GPU_VENDOR=Test Vendor");
        add("counter", "VIRTUAL_FPS_OVERLAY=true").counter = true;
        {
            Feature& e = small(
                "everything",
                x2 +
                    "2,VIRTUAL_UPSCALER=SGSR,VIRTUAL_ANTI_ALIASING=FXAA,VIRTUAL_FRAME_BLENDING=true,VIRTUAL_LOW_LATENCY=true,"
                    "FILTER_RED=0,VIRTUAL_LOD_BIAS=4,GPU_NAME=Test GPU 900,VIRTUAL_FPS_OVERLAY=true");
            e.generated = e.fullSize = e.counter = true;
            e.expected = noRed;
        }
        return f;
    }();
    return all;
}

// Why |draw| cannot have |feature|: nothing of the engine's then applies, and the picture must stay whole.
const char* unsupported(const std::string& draw, const Feature& feature) {
    const std::string name = feature.name;
    if (draw == "cpu" && !feature.profile.empty()) return "drawn without a graphics API";
    if (feature.recorded && draw.rfind("hwui", 0) == 0) return "the recorder only records games";
    if (draw == "hwui-over") return nullptr;
    if (draw == "hwui") {
        if (feature.generated) return "Android's own UI is never generated";
        if (feature.fullSize) return "Android's own UI is never upscaled";
    }
    if (!isGles(draw) && (feature.samples || name == "texture-lod")) return "not measured outside OpenGL ES";
    if (draw == "gles1") {
        if (name == "texture-lod") return "the OpenGL ES 1 game has no texture";
        if ((feature.soft || feature.expected) && !feature.generated) return "effects need OpenGL ES 2 or later";
    }
    if (!isGpuGame(draw) && name == "gpu-name") return "no GPU to name";
    return nullptr;
}

double seconds() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return double(t.tv_sec) + t.tv_nsec / 1e9;
}

// The report once no more frames arrive.
Screen::Report settled(Screen& screen) {
    Screen::Report last = screen.report();
    for (int still = 0, tries = 0; still < 4 && tries < 40; ++tries) {
        usleep(50000);
        const Screen::Report now = screen.report();
        still = now.frames == last.frames ? still + 1 : 0;
        last = now;
    }
    return last;
}

std::string scratch() {
    const char* folder = std::getenv("RENDER_TEST_DIR");
    return (folder ? folder : "/data/local/tmp") + std::string("/render-") + std::to_string(getpid());
}

// Every file and folder under |path|, and |path| itself.
void removeAll(const std::string& path) {
    if (DIR* dir = opendir(path.c_str())) {
        while (dirent* entry = readdir(dir)) {
            const std::string name = entry->d_name;
            if (name != "." && name != "..") removeAll(path + "/" + name);
        }
        closedir(dir);
        rmdir(path.c_str());
    } else
        std::remove(path.c_str());
}

int64_t wallMs() {
    timespec t{};
    clock_gettime(CLOCK_REALTIME, &t);
    return int64_t(t.tv_sec) * 1000 + t.tv_nsec / 1000000;
}

struct Run {
    std::string draw;
    const Feature* feature = nullptr;
    std::string profilePath = scratch();
    // A recorded run keeps its profile in config/ of a folder of its own, as the app does, and the
    // engine puts its recordings in recordings/ beside it.
    std::string recorderRoot, session;
    std::vector<std::string> bad;
    double started = 0, spent = 0;
    int drawn = 0;

    void expect(bool good, const std::string& what) {
        if (!good) bad.push_back(what);
    }

    // As the virtual environment and a patched game start the engine.
    void startEngine() {
        std::string profile = feature->profile;
        if (feature->recorded) {
            recorderRoot = scratch() + "-recorder";
            mkdir(recorderRoot.c_str(), 0700);
            mkdir((recorderRoot + "/config").c_str(), 0700);
            profilePath = recorderRoot + "/config/game";
            session = std::to_string(wallMs());
            profile.replace(profile.find("SESSION=now") + 8, 3, session);
        }
        std::replace(profile.begin(), profile.end(), ',', '\n');
        profile += "\n";
        std::ofstream(profilePath) << profile;
        namespace engine = robian::engine;
        if (std::getenv("RENDER_TEST_NO_ENGINE")) return;
        expect(engine::loadGraphicsLibraries(), "no graphics libraries");
        engine::applyLaunchText(profile);
        engine::setDisplayMaxRefreshRate(float(feature->display));
        engine::setWindowSize(kWidth, kHeight);
        engine::setNativeActivity((byWindow(draw) || byArguments(draw)) && !std::getenv("RENDER_TEST_FULL_WINDOW"));
        if (draw.rfind("hwui", 0) == 0) engine::setAndroidUiReduced(false);
        engine::setScreen(feature->width, feature->height, 0);
        engine::applyConfigText(profile);
        engine::setLiveConfigPath(profilePath);
    }

    // The counter file the engine writes beside the profile: the game's frames per second, or the generated ones.
    int counted(bool generated = false) const {
        std::ifstream file(profilePath + ".fps." + std::to_string(getpid()));
        int native = -1, made = -1;
        file >> native >> made;
        return generated ? made : native;
    }

    void check(const Screen::Report& shown, const Game* game) {
        // The UI over a game: whole, all its frames, at its own pace, whatever the game has on.
        if (draw == "hwui-over") {
            expect(shown.frames >= drawn - 6,
                   "frames lost: " + std::to_string(drawn) + " drawn, " + std::to_string(shown.frames) + " shown");
            expect(!shown.wrong, "the UI's picture: " + shown.first);
            expect(shown.soft < 40, "an effect of the game's is on the UI");
            if (feature->cap)
                expect(drawn / spent > feature->cap * 1.15,
                       "the game's cap held the UI at " + std::to_string(int(drawn / spent)) + " fps");
            return;
        }
        const bool applies = !unsupported(draw, *feature);
        expect(shown.frames > 0, "nothing reached the display");
        // The generator can show a few frames at the old size while the window turns.
        const bool turning =
            draw == "vulkan-turned" && feature->generated && shown.wrong <= 4 && shown.lastWrong < shown.frames / 3;
        if (shown.wrong && !turning)
            bad.push_back(std::to_string(shown.wrong) + " of " + std::to_string(shown.frames) +
                          " frames wrong: " + shown.first);
        const bool generatesMore = applies && feature->generated;
        if (generatesMore && feature->mostGenerated) {
            const double rate = (shown.frames - drawn) / spent;
            // A game slower than the cap has one for each of its frames; a window that turns costs some.
            const double wanted = std::min<double>(feature->mostGenerated, drawn / spent);
            expect(rate < feature->mostGenerated * 1.15 && rate > wanted * (draw == "vulkan-turned" ? .4 : .7),
                   std::to_string(int(rate)) + " generated fps under a cap of " +
                       std::to_string(feature->mostGenerated) + ", the game at " + std::to_string(int(drawn / spent)));
        } else if (generatesMore && feature->forced) {
            // The display shows no more than its rate: the counter tells what was drawn. A phone that
            // is busy or saves power reaches less than all of it, but never stops at the display's rate.
            const int made = counted(true), wanted = int((feature->forced - 1) * drawn / spent);
            expect(made > std::min(wanted / 2, feature->display),
                   std::to_string(made) + " generated fps forced on a " + std::to_string(feature->display) +
                       " Hz display instead of " + std::to_string(wanted) + ", the game at " +
                       std::to_string(int(drawn / spent)));
        } else if (generatesMore)
            expect(shown.frames > drawn * 1.3, "no generated frames: " + std::to_string(drawn) + " drawn, " +
                                                   std::to_string(shown.frames) + " shown");
        else if (!feature->fast)
            expect(shown.frames >= drawn - 6,
                   "frames lost: " + std::to_string(drawn) + " drawn, " + std::to_string(shown.frames) + " shown");
        if (applies && feature->cap) {
            const double rate = drawn / spent;
            char text[60];
            std::snprintf(text, sizeof text, "%.1f fps under a cap of %d", rate, feature->cap);
            expect(rate < feature->cap * 1.1 && rate > feature->cap * .7, text);
        }
        if (applies && feature->soft)
            expect(shown.soft > 40, "no edge was blended (" + std::to_string(shown.soft) + " pixels)");
        const bool reduced = applies && feature->width && isGpuGame(draw);
        // An OpenGL ES 1 context cannot run the upscaler; the generator can, in its own.
        const bool full = !reduced || (feature->fullSize && (draw != "gles1" || feature->generated));
        const int wantWidth = full ? kWidth : feature->width, wantHeight = full ? kHeight : feature->height;
        expect(shown.width == wantWidth && shown.height == wantHeight,
               "shown at " + std::to_string(shown.width) + "x" + std::to_string(shown.height) + " instead of " +
                   std::to_string(wantWidth) + "x" + std::to_string(wantHeight));
        if (!game) return;
        if (reduced)
            expect(game->width == feature->width && game->height == feature->height,
                   "the game was told " + std::to_string(game->width) + "x" + std::to_string(game->height));
        if (feature->width && isVulkan(draw)) {
            float touch[2] = {};
            robian::engine::touchScale(touch);
            const float want = byArguments(draw) ? 1.f : float(feature->width) / kWidth;
            expect(std::abs(touch[0] - want) < .01f && std::abs(touch[1] - want) < .01f,
                   "touches scaled " + std::to_string(touch[0]) + " x " + std::to_string(touch[1]));
        }
        if (applies && feature->samples)
            expect(feature->most == 1 ? game->gotSamples <= 1 : game->gotSamples == feature->most,
                   "MSAA " + std::to_string(game->gotSamples) + "x");
        if (applies && feature->profile.find("GPU_NAME=") != std::string::npos)
            expect(game->gpu == "Test GPU 900", "GPU name is " + game->gpu);
        if (applies && isGles(draw) && draw != "gles1") {
            const bool coarse = feature->profile.find("LOD_BIAS=4") != std::string::npos;
            expect((shown.patch.g > 128) == coarse,
                   "texture level: " + std::to_string(shown.patch.g) + " for LOD bias " + (coarse ? "4" : "0"));
        }
    }

    // Stops the recording as the app's Stop does, and looks at what the engine left for the app.
    void checkRecording() {
        std::string profile = feature->profile;
        std::replace(profile.begin(), profile.end(), ',', '\n');
        profile.replace(profile.find("SESSION=now") + 8, 3, "");
        profile += "\n";
        std::ofstream(profilePath) << profile;
        robian::engine::applyConfigText(profile);
        const std::string folder = recorderRoot + "/recordings/" + session + "/";
        bool done = false;
        for (int tries = 0; tries < 100 && !done; ++tries) {
            done = access((folder + "done").c_str(), F_OK) == 0;
            if (!done) usleep(100000);
        }
        expect(done, "the recording never ended (" + folder + "done)");
        if (!done) return;
        std::map<std::string, std::string> meta;
        std::ifstream file(folder + "meta");
        for (std::string line; std::getline(file, line);) {
            const size_t equals = line.find('=');
            if (equals != std::string::npos) meta[line.substr(0, equals)] = line.substr(equals + 1);
        }
        const int encoded = std::atoi(meta["frames_encoded"].c_str());
        // The encoder may leave out a few at the start, while it opens.
        expect(encoded > drawn / 2, "the recording has " + std::to_string(encoded) + " frames of " +
                                        std::to_string(drawn) + " drawn (" + meta["end"] + ")");
        if (feature->generated)
            expect(encoded > drawn, "no generated frames recorded: " + std::to_string(encoded) + " for " +
                                        std::to_string(drawn) + " drawn");
        std::ifstream video(folder + "video-000.mp4", std::ios::binary | std::ios::ate);
        expect(video && video.tellg() > 0, "no video in the recording");
    }

    int finish(const Screen::Report& shown, const std::string& gpu) {
        std::string note;
        if (const char* why = unsupported(draw, *feature))
            note = std::string("[ SKIP ] ") + why + "; the picture is " + (bad.empty() ? "untouched" : "WRONG");
        if (!bad.empty()) {
            note = "[ FAIL ] ";
            for (size_t i = 0; i < bad.size(); ++i) note += (i ? "; " : "") + bad[i];
        } else if (note.empty()) {
            note = "[  OK  ] " + std::to_string(drawn) + " drawn, " + std::to_string(shown.frames) + " shown at " +
                   std::to_string(shown.width) + "x" + std::to_string(shown.height);
        }
        std::printf("%-14s %-22s %s%s\n", draw.c_str(), feature->name, note.c_str(),
                    gpu.empty() ? "" : ("  [" + gpu + "]").c_str());
        std::fflush(stdout);
        std::remove(profilePath.c_str());
        std::remove((profilePath + ".fps." + std::to_string(getpid())).c_str());
        if (!recorderRoot.empty()) removeAll(recorderRoot);
        return bad.empty() ? 0 : 1;
    }
};

std::unique_ptr<Game> make(const std::string& draw) {
    if (draw == "gles1") return glesGame(1, 1);
    if (draw == "gles2") return glesGame(2, 0);
    if (draw == "gles3.0-window") return glesGame(3, 0);
    if (draw == "vulkan" || byArguments(draw) || (isVulkan(draw) && byWindow(draw))) return vulkanGame(false);
    if (draw == "vulkan-own") return vulkanGame(true);
    if (draw == "cpu") return cpuGame();
    return glesGame(3, draw.back() - '0');
}

const Feature* named(const std::string& name) {
    for (const Feature& feature : features())
        if (name == feature.name) return &feature;
    return nullptr;
}

// |touches|: fingers already on the window, read by the game after its last frame.
int runGame(const std::string& draw, const Feature& feature, AInputQueue* touches = nullptr) {
    stripes = feature.guessed ? Stripes::Moving : feature.unguessed ? Stripes::Still : Stripes::None;
    Run run;
    run.draw = draw;
    run.feature = &feature;
    run.startEngine();
    if (touches && feature.width) useDensity(feature.width, kWidth);
    Screen screen(kWidth, kHeight);
    if (!unsupported(draw, feature)) screen.expected = feature.expected;
    std::unique_ptr<Game> game = make(draw);
    auto start = [&] {
        game->samples = isGles(draw) ? feature.samples : 0;
        game->screenPixels = isGles(draw) && feature.screenPixels;
        game->displayWidth = kWidth;
        game->displayHeight = kHeight;
        if (byWindow(draw)) {
            game->byWindow = true;
            game->screenPixels = isGles(draw);
            game->displayWidth = ANativeWindow_getWidth(screen.window());
            game->displayHeight = ANativeWindow_getHeight(screen.window());
        }
        if (byArguments(draw)) {
            // Its launcher saw the real display, and its controls are laid out in the window.
            setenv("RENDER_TEST_ARGUMENTS",
                   ("-width=" + std::to_string(kWidth) + " -height=" + std::to_string(kHeight)).c_str(), 1);
            game->byArguments = true;
            std::sscanf(std::getenv("RENDER_TEST_ARGUMENTS"), "-width=%d -height=%d", &game->displayWidth,
                        &game->displayHeight);
            const int width = ANativeWindow_getWidth(screen.window()),
                      height = ANativeWindow_getHeight(screen.window());
            run.expect(width == kWidth && height == kHeight,
                       "its window says " + std::to_string(width) + "x" + std::to_string(height));
        }
        return game->start(screen.window());
    };
    const bool turns = draw == "vulkan-turned";
    if (turns) screen.turn(true);
    bool good = start();
    const int frames = feature.forced ? 260 : feature.counter ? 140 : feature.generated ? 60 : 40;
    run.started = seconds();
    for (int frame = 0; good && frame < frames; ++frame) {
        if (feature.reopen && frame == frames / 2) {
            game->stop();
            game = make(draw);
            good = start();
            if (!good) break;
        }
        if (turns && frame == 6) screen.turn(false);
        good = game->draw(frame);
        run.drawn += good;
        // A capped game draws as fast as it may; others at their own steady pace.
        if (!feature.cap && !feature.fast) usleep(feature.generated && !feature.forced ? 24000 : 14000);
    }
    run.spent = seconds() - run.started;
    run.expect(good, "the game stopped: " + game->error);
    if (feature.counter && !unsupported(draw, feature)) {
        const int counted = run.counted();
        const double rate = run.drawn / run.spent;
        run.expect(counted > rate * .7 && counted < rate * 1.3,
                   "the counter says " + std::to_string(counted) + " fps for " + std::to_string(int(rate)));
    }
    const Screen::Report shown = settled(screen);
    run.check(shown, game.get());
    if (feature.recorded && good && !unsupported(draw, feature)) run.checkRecording();
    if (feature.guessed && !unsupported(draw, feature)) {
        // Once the game stands still its last frame takes the place of a guess.
        // Now and then the last picture is no guess: a few more frames then.
        bool followed = false;
        for (int round = 0, frame = frames; round < 8 && good && !followed; ++round) {
            const int before = settled(screen).frames;
            usleep(300000);
            followed = screen.report().frames == before + 1;
            for (int more = 0; !followed && good && more < 10; ++more, usleep(24000)) good = game->draw(frame++);
        }
        run.expect(followed, "a guess stayed on the display after the game stopped");
    }
    if (feature.unguessed && !unsupported(draw, feature)) {
        // No guess was shown, so no real frame has to take its place.
        int followed = 0;
        for (int round = 0, frame = frames; round < 4 && good; ++round) {
            const int before = settled(screen).frames;
            usleep(300000);
            followed += screen.report().frames != before;
            for (int more = 0; good && more < 10; ++more, usleep(24000)) good = game->draw(frame++);
        }
        run.expect(!followed, "guessed with a still camera in " + std::to_string(followed) + " of 4 rounds");
    }
    if (touches && good) {
        // The size this game was told, whichever way it asked.
        const bool native = byWindow(draw) || byArguments(draw);
        const int width = native ? ANativeWindow_getWidth(screen.window()) : game->width;
        const int height = native ? ANativeWindow_getHeight(screen.window()) : game->height;
        for (const std::string& wrong :
             {misplaced(touches, width, height), native ? wrongDensity(width, kWidth) : std::string()})
            run.expect(wrong.empty(), wrong);
    }
    const int code = run.finish(shown, std::string(feature.name) == "off" ? game->gpu + ", " + game->version : "");
    if (good) game->stop();
    return code;
}

// Each case in a process of its own: the hooks are the process's, and a crash is one case's.
int runAll(const char* self, const std::string& only, int jobs) {
    struct Case {
        std::string draw, feature;
    };
    std::vector<Case> cases;
    for (const char* draw : kDraws)
        for (const Feature& feature : features()) {
            const std::string name = std::string(draw) + "/" + feature.name;
            if (std::string(draw).rfind("hwui", 0) && (only.empty() || name.find(only) != std::string::npos))
                cases.push_back({draw, feature.name});
        }
    for (const std::string& draw : liveDraws())
        for (const std::string& live : liveNames())
            if (only.empty() || (draw + "/" + live).find(only) != std::string::npos) cases.push_back({draw, live});
    std::map<pid_t, size_t> running;
    std::vector<std::string> failed;
    for (size_t next = 0; next < cases.size() || !running.empty();) {
        while (next < cases.size() && int(running.size()) < jobs) {
            const pid_t child = fork();
            if (child == 0) {
                alarm(40);
                execl(self, self, "--case", cases[next].draw.c_str(), cases[next].feature.c_str(), nullptr);
                _exit(127);
            }
            running[child] = next++;
        }
        int status = 0;
        const pid_t done = wait(&status);
        const Case& finished = cases[running[done]];
        running.erase(done);
        if (WIFSIGNALED(status))
            std::printf("%-14s %-22s [ FAIL ] killed by signal %d (%s)\n", finished.draw.c_str(),
                        finished.feature.c_str(), WTERMSIG(status), strsignal(WTERMSIG(status)));
        if (status) failed.push_back(finished.draw + "/" + finished.feature);
    }
    std::printf("%zu cases, %zu failed\n", cases.size(), failed.size());
    for (const std::string& name : failed) std::printf("  %s\n", name.c_str());
    return failed.empty() ? 0 : 1;
}

// Android's own UI: Java draws, this side starts the engine and checks.
Run* hwuiRun = nullptr;
Screen* hwuiScreen = nullptr;
// A game of its own surface under the Android UI, as a SurfaceView under its activity's views.
struct Below {
    Screen screen{kWidth, kHeight};
    std::atomic<bool> running{true};
    std::atomic<int> drawn{0};
    std::string error;
    std::thread thread{[this] {
        std::unique_ptr<Game> game = make("gles3.0");
        bool good = game->start(screen.window());
        for (int frame = 0; good && running; ++frame) {
            good = game->draw(frame);
            drawn += good;
            usleep(24000);
        }
        error = game->error;
        game->stop();
    }};
};
Below* below = nullptr;
}  // namespace

extern "C" {
JNIEXPORT jfloatArray JNICALL Java_TouchTest_fingers(JNIEnv* env, jclass) {
    const auto& all = fingers();
    jfloatArray out = env->NewFloatArray(jsize(all.size() * 4));
    env->SetFloatArrayRegion(out, 0, jsize(all.size() * 4), &all[0].x);
    return out;
}
JNIEXPORT jint JNICALL Java_TouchTest_run(JNIEnv* env, jclass, jobject queue, jstring game, jstring name) {
    const char* draw = env->GetStringUTFChars(game, nullptr);
    const char* chars = env->GetStringUTFChars(name, nullptr);
    const Feature* feature = named(chars);
    AInputQueue* touches = inputQueue(env, queue);
    int code = 2;
    if (feature && touches) code = runGame(draw, *feature, touches);
    env->ReleaseStringUTFChars(name, chars);
    env->ReleaseStringUTFChars(game, draw);
    return code;
}
JNIEXPORT jstring JNICALL Java_RenderTest_features(JNIEnv* env, jclass) {
    std::string all;
    for (const Feature& feature : features()) all += std::string(feature.name) + "\n";
    return env->NewStringUTF(all.c_str());
}
JNIEXPORT jobject JNICALL Java_RenderTest_start(JNIEnv* env, jclass, jstring name, jboolean overGame) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    hwuiRun = new Run;
    hwuiRun->draw = overGame ? "hwui-over" : "hwui";
    hwuiRun->feature = named(chars);
    env->ReleaseStringUTFChars(name, chars);
    hwuiRun->startEngine();
    hwuiScreen = new Screen(kWidth, kHeight);
    // Over a game the UI is no picture of the game's: it keeps its own colors and frames.
    if (!overGame) hwuiScreen->expected = hwuiRun->feature->expected;
    if (overGame) {
        below = new Below;
        below->screen.expected = hwuiRun->feature->expected;
        while (!below->drawn && below->error.empty()) usleep(10000);
    }
    return ANativeWindow_toSurface(env, hwuiScreen->window());
}
JNIEXPORT jfloatArray JNICALL Java_RenderTest_scene(JNIEnv* env, jclass, jint frame) {
    std::vector<float> flat;
    for (const Rect& r : scene(frame))
        flat.insert(flat.end(), {r.x0, r.y0, r.x1, r.y1, float(r.color.r), float(r.color.g), float(r.color.b)});
    jfloatArray out = env->NewFloatArray(jsize(flat.size()));
    env->SetFloatArrayRegion(out, 0, jsize(flat.size()), flat.data());
    return out;
}
JNIEXPORT jint JNICALL Java_RenderTest_finish(JNIEnv*, jclass, jint drawn, jdouble spent) {
    hwuiRun->drawn = drawn;
    hwuiRun->spent = spent;
    if (below) {
        const int counted = hwuiRun->counted();
        const double rate = below->drawn / spent;
        below->running = false;
        below->thread.join();
        const Screen::Report under = settled(below->screen);
        hwuiRun->expect(below->error.empty(), "the game stopped: " + below->error);
        hwuiRun->expect(under.frames > 0 && !under.wrong, "the game's picture under the UI: " + under.first);
        if (hwuiRun->feature->generated)
            hwuiRun->expect(under.frames > below->drawn * 1.3,
                            "no generated frames under the UI: " + std::to_string(below->drawn) + " drawn, " +
                                std::to_string(under.frames) + " shown");
        if (hwuiRun->feature->counter)
            hwuiRun->expect(
                counted > rate * .7 && counted < rate * 1.3,
                "the counter says " + std::to_string(counted) + " fps for a game at " + std::to_string(int(rate)));
    }
    const Screen::Report shown = settled(*hwuiScreen);
    hwuiRun->check(shown, nullptr);
    float touch[2] = {};
    robian::engine::touchScale(touch);
    if (!below) hwuiRun->expect(touch[0] == 1 && touch[1] == 1, "touches are scaled over Android's own UI");
    return hwuiRun->finish(shown, "");
}
}

int renderTests(int count, char** arguments) {
    if (count == 4 && !std::strcmp(arguments[1], "--case")) {
        if (!std::strncmp(arguments[3], "live-", 5)) _exit(runLive(arguments[2], arguments[3]));
        const Feature* feature = named(arguments[3]);
        if (!feature) return 2;
        const int code = runGame(arguments[2], *feature);
        // The hooks stay in the libraries: leave without running their destructors.
        _exit(code);
    }
    std::string only;
    int jobs = 4;
    for (int i = 1; i < count; ++i) {
        if (!std::strncmp(arguments[i], "--only=", 7))
            only = arguments[i] + 7;
        else if (!std::strncmp(arguments[i], "--jobs=", 7))
            jobs = std::max(1, std::atoi(arguments[i] + 7));
        else if (!std::strcmp(arguments[i], "--list")) {
            for (const char* draw : kDraws)
                for (const Feature& feature : features()) std::printf("%s/%s\n", draw, feature.name);
            for (const std::string& draw : liveDraws())
                for (const std::string& live : liveNames()) std::printf("%s/%s\n", draw.c_str(), live.c_str());
            for (const char* draw : kTouched)
                for (const char* feature : kTouchFeatures) std::printf("touch/%s/%s\n", draw, feature);
            return 0;
        } else {
            std::fprintf(stderr, "usage: %s [--only=text] [--jobs=4] [--list]\n", arguments[0]);
            return 2;
        }
    }
    return runAll("/proc/self/exe", only, jobs);
}
