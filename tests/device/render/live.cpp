// Settings changed while the game runs, as the menu changes them: each phase of a case rewrites the profile, and the
// frames shown in it must follow.
#include "live.h"
#include "render.h"
#include "../../../engine/engine.h"
#include "../../../engine/shadermods/shadermods.h"
#include <time.h>
#include <unistd.h>
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <tuple>

namespace render {
namespace {
constexpr int kWidth = 1280, kHeight = 720, kSmallWidth = 640, kSmallHeight = 360;
// The engine reads the profile four times a second; a new surface needs some frames too.
// Slower than this the phone is busy, hot or saving power, and the generator's load guard rightly steps back.
constexpr double kSlowGame = 25;
constexpr double kSettle = .7, kMeasure = 1.0;
// The counter is written once a second: its last figures are then all from this time.
constexpr double kMeasureForced = 2.3;

Color noRed(Color c) { return {0, c.g, c.b}; }

// Forced: past the display's rate, so the counter tells what was drawn and not the frames shown.
enum class Made { No, Yes, Forced };
struct Phase {
    const char* name;
    std::string profile;  // commas stand for new lines
    Made made = Made::No;
    bool reopen = false;        // the game's surface is made again after the change
    bool reopenVulkan = false;  // the same, for Vulkan only
    bool full = true;           // shown at the display's size
    int cap = 0;                // the game's frames per second
    Color (*expected)(Color) = nullptr;
};
struct Case {
    std::string name;
    bool reduced = false;  // SCREEN_RESOLUTION is a quarter of the display
    std::vector<Phase> phases;
    bool shaderMod = false;  // with the mod of startShaderMod, which changes GLES games only
};

const std::vector<Case>& cases() {
    static const std::vector<Case> all = [] {
        const std::string on = "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_LEVEL=2";
        const std::string off = "VIRTUAL_FRAMEGEN_X2=false,VIRTUAL_FRAMEGEN_LEVEL=2";
        const std::string forced =
            "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_LEVEL=16,VIRTUAL_FRAMEGEN_FORCE=true,VIRTUAL_FRAMEGEN_MAX_GENERATED=max,VIRTUAL_FPS_OVERLAY=true";
        std::vector<Case> list;
        list.push_back({"live-generator", false, {{"on", on, Made::Yes}, {"off", off}, {"on again", on, Made::Yes}}});
        // A surface made while it is off must still be one the generator can be switched on for.
        list.push_back(
            {"live-generator-reopen",
             false,
             {{"on", on, Made::Yes}, {"off", off}, {"new surface", off, Made::No, true}, {"on again", on, Made::Yes}}});
        for (const auto& [name, base, made] :
             {std::tuple{"live-generator-mode", on, Made::Yes}, {"live-generator-mode-force", forced, Made::Forced}})
            list.push_back({name,
                            false,
                            {{"quality", base + ",VIRTUAL_FRAMEGEN_MODE=quality", made},
                             {"game first", base + ",VIRTUAL_FRAMEGEN_MODE=gamefirst", made},
                             {"quality again", base + ",VIRTUAL_FRAMEGEN_MODE=quality", made}}});
        list.push_back({"live-generator-options",
                        false,
                        {{"x2", on, Made::Yes},
                         {"x16", "VIRTUAL_FRAMEGEN_X2=true,VIRTUAL_FRAMEGEN_LEVEL=16", Made::Yes},
                         {"force", forced, Made::Forced},
                         {"hardware motion", on + ",VIRTUAL_FRAMEGEN_HW_MOTION=true", Made::Yes},
                         {"half scale", on + ",VIRTUAL_FRAMEGEN_SCALE=50", Made::Yes},
                         {"ahead", on + ",VIRTUAL_FRAMEGEN_AHEAD=true", Made::Yes},
                         {"plain", on, Made::Yes}}});
        list.push_back({"live-upscaler",
                        true,
                        {{"off", "VIRTUAL_UPSCALER=Off", Made::No, false, false, false},
                         // A Vulkan game's images have their size from its swapchain.
                         {"SGSR", "VIRTUAL_UPSCALER=SGSR", Made::No, false, true},
                         {"SGSR Quality", "VIRTUAL_UPSCALER=SGSR Quality"},
                         {"Nearest", "VIRTUAL_UPSCALER=Nearest"},
                         {"off again", "VIRTUAL_UPSCALER=Off", Made::No, false, true, false}}});
        list.push_back({"live-upscaler-generator",
                        true,
                        {{"off", on, Made::Yes, false, false, false},
                         {"SGSR", on + ",VIRTUAL_UPSCALER=SGSR", Made::Yes},
                         {"Nearest", on + ",VIRTUAL_UPSCALER=Nearest", Made::Yes},
                         {"off again", on, Made::Yes, false, false, false}}});
        // A key that is gone means its default, not the last value.
        list.push_back({"live-defaults",
                        false,
                        {{"set", on + ",FILTER_RED=0", Made::Yes, false, false, true, 0, noRed},
                         {"empty profile", ""},
                         {"colors only", "FILTER_RED=0", Made::No, false, false, true, 0, noRed},
                         {"empty again", ""}}});
        list.push_back({"live-game-fps",
                        false,
                        {{"no cap", ""},
                         {"25", "GAME_FPS=25", Made::No, false, false, true, 25},
                         {"no cap again", ""},
                         {"20", "GAME_FPS=20", Made::No, false, false, true, 20}}});
        list.push_back({"live-shader-mod",
                        false,
                        {{"its default", ""},
                         {"no red", "VIRTUAL_SHADER_VALUES=live/red 0", Made::No, false, false, true, 0, noRed},
                         {"its default again", ""}},
                        true});
        return list;
    }();
    return all;
}

// A mod with a slider for the red of what glesGame draws. Before the hooks, as in a game's start.
void startShaderMod(const std::string& path) {
    const std::string texts[] = {"=vec4(c,1.);", "void main(){", "uniform float u_red;\nvoid main(){", "=vec4(c,1.);",
                                 "=vec4(c*vec3(u_red,1.,1.),1.);"};
    std::ofstream file(path + "live");
    file << "robian-shader-mod 1\nid live\nsetting red float 1 0 1\nuniform red u_red\npatch fragment 1 2\n";
    for (const std::string& text : texts) file << "text " << text.size() << "\n" << text << "\n";
    file << "end\n";
    file.close();
    robian::shader_mods::Options options;
    options.files = path;
    options.mods = "live";
    robian::shader_mods::start(options);
    std::remove((path + "live").c_str());
}

double seconds() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return double(t.tv_sec) + t.tv_nsec / 1e9;
}

std::string lines(std::string profile) {
    std::replace(profile.begin(), profile.end(), ',', '\n');
    return profile + "\n";
}
}  // namespace

const std::vector<std::string>& liveDraws() {
    static const std::vector<std::string> all{"gles2", "gles3.0", "vulkan", "vulkan-own"};
    return all;
}
std::vector<std::string> liveNames() {
    std::vector<std::string> names;
    for (const Case& one : cases()) names.push_back(one.name);
    return names;
}

int runLive(const std::string& draw, const std::string& name) {
    const auto found = std::find_if(cases().begin(), cases().end(), [&](const Case& one) { return one.name == name; });
    if (found == cases().end()) return 2;
    const bool vulkan = draw.rfind("vulkan", 0) == 0;
    auto make = [&] {
        return vulkan ? vulkanGame(draw == "vulkan-own") : draw == "gles2" ? glesGame(2, 0) : glesGame(3, 0);
    };
    const char* folder = std::getenv("RENDER_TEST_DIR");
    const std::string path = (folder ? folder : "/data/local/tmp") + std::string("/live-") + std::to_string(getpid());
    // Whole at every moment, as the app saves it.
    auto save = [&](const std::string& profile) {
        std::ofstream(path + ".new") << lines(profile);
        std::rename((path + ".new").c_str(), path.c_str());
    };
    std::vector<std::string> bad, slow;
    double freeRate = 0;  // of the game with no cap
    std::string rates;

    namespace engine = robian::engine;
    const std::string first = lines(found->phases[0].profile);
    save(found->phases[0].profile);
    if (found->shaderMod) startShaderMod(path + ".mod-");
    if (!engine::loadGraphicsLibraries()) bad.push_back("no graphics libraries");
    engine::applyLaunchText(first);
    engine::setDisplayMaxRefreshRate(120.f);
    engine::setWindowSize(kWidth, kHeight);
    if (found->reduced) engine::setScreen(kSmallWidth, kSmallHeight, 0);
    engine::applyConfigText(first);
    engine::setLiveConfigPath(path);

    Screen screen(kWidth, kHeight);
    std::unique_ptr<Game> game = make();
    auto start = [&] {
        game->displayWidth = kWidth;
        game->displayHeight = kHeight;
        return game->start(screen.window());
    };
    bool good = start();
    int frame = 0, lastCap = 0;
    bool wasFull = found->phases[0].full;
    auto play = [&](const Phase& phase, double time) {
        const int before = frame;
        for (const double end = seconds() + time; good && seconds() < end; ++frame) {
            good = game->draw(frame);
            usleep(phase.made != Made::No ? 24000 : phase.cap ? 4000 : 14000);
        }
        return frame - before;
    };
    for (const Phase& phase : found->phases) {
        save(phase.profile);
        const auto expected = found->shaderMod && vulkan ? nullptr : phase.expected;
        const bool recolored = screen.expected != expected;
        const Screen::Report old = screen.report();
        play(phase, kSettle);
        if (good && (phase.reopen || (vulkan && phase.reopenVulkan))) {
            game->stop();
            game = make();
            good = start();
            play(phase, kSettle);
        }
        screen.expected = expected;
        // The last frames of the old color may still be on their way.
        if (recolored) play(phase, .2);
        const Screen::Report from = screen.report();
        Screen::Report to;
        int drawn = 0, shown = 0;
        double spent = 0;
        // What the phone does beside it can spoil one measure, not three.
        for (int tries = 0; tries < 3; ++tries) {
            const int before = screen.report().frames;
            const double began = seconds();
            drawn = play(phase, phase.made == Made::Forced ? kMeasureForced : kMeasure);
            spent = seconds() - began;
            to = screen.report();
            shown = to.frames - before;
            const bool made = phase.made != Made::Yes || shown > drawn * 1.3;
            const bool freed = phase.cap || !lastCap || drawn / spent > lastCap * 1.2;
            if (!good || (made && freed)) break;
        }
        const double rate = drawn / spent;
        if (!freeRate && !phase.cap) freeRate = rate;
        auto expect = [&](bool right, const std::string& what) {
            if (!right) bad.push_back(std::string(phase.name) + ": " + what);
        };
        const std::string figures = std::to_string(drawn) + " drawn, " + std::to_string(shown) + " shown";
        rates += (rates.empty() ? "" : ", ") + std::string(phase.name) + " " + std::to_string(drawn) + ">" +
                 std::to_string(shown);
        expect(good, "the game stopped: " + game->error);
        if (!good) break;
        if (phase.made == Made::Forced) {
            int native = -1, generated = -1;
            std::ifstream(path + ".fps." + std::to_string(getpid())) >> native >> generated;
            rates += "+" + std::to_string(generated) + " fps";
            expect(generated > drawn / spent * .5,
                   std::to_string(generated) + " generated fps, the game at " + std::to_string(int(drawn / spent)));
        } else if (phase.made == Made::Yes && shown <= drawn * 1.3 && rate < kSlowGame)
            slow.push_back(std::string(phase.name) + " " + std::to_string(int(rate)) + " fps");
        else if (phase.made == Made::Yes)
            expect(shown > drawn * 1.3, "no generated frames: " + figures);
        else
            expect(shown >= drawn * .85 - 3 && shown <= drawn * 1.1 + 3, "not the game's own frames: " + figures);
        const int wrong = to.wrong - (recolored ? from.wrong : old.wrong);
        // The window changes its size with one buffer of the old size already taken (Session::sizeWindow).
        const bool resizing = phase.made != Made::No && phase.full != wasFull;
        wasFull = phase.full;
        if (resizing && wrong == 1 && to.wrong == from.wrong)
            rates += " (1 frame of the wrong size at the switch)";
        else
            expect(!wrong, std::to_string(wrong) + " frames wrong, first ever: " + to.first);
        const int width = phase.full ? kWidth : kSmallWidth, height = phase.full ? kHeight : kSmallHeight;
        expect(to.width == width && to.height == height, "shown at " + std::to_string(to.width) + "x" +
                                                             std::to_string(to.height) + " instead of " +
                                                             std::to_string(width) + "x" + std::to_string(height));
        if (phase.cap)
            expect(rate > phase.cap * .7 && rate < phase.cap * 1.15,
                   std::to_string(int(rate)) + " fps under a cap of " + std::to_string(phase.cap));
        else if (lastCap && freeRate < lastCap * 1.4)
            slow.push_back(std::string(phase.name) + " " + std::to_string(int(rate)) + " fps");
        else if (lastCap)
            expect(rate > lastCap * 1.2, "still held at " + std::to_string(int(rate)) + " fps");
        lastCap = phase.cap;
    }
    std::string note = !bad.empty()    ? "[ FAIL ] "
                       : !slow.empty() ? "[ SKIP ] the phone is too slow now to tell: "
                                       : "[  OK  ] " + rates;
    for (size_t i = 0; bad.empty() && i < slow.size(); ++i) note += (i ? ", " : "") + slow[i];
    for (size_t i = 0; i < bad.size(); ++i) note += (i ? "; " : "") + bad[i];
    std::printf("%-14s %-22s %s\n", draw.c_str(), name.c_str(), note.c_str());
    std::fflush(stdout);
    if (good) game->stop();
    std::remove(path.c_str());
    std::remove((path + ".fps." + std::to_string(getpid())).c_str());
    return bad.empty() ? 0 : 1;
}
}  // namespace render
