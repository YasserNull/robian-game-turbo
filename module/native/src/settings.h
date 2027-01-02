#pragma once
#include <cstdint>
#include <string>
namespace zygisk {
struct Api;
}
namespace game_module {
// What the module itself needs from a profile. Everything the shared graphics
// engine reads (GPU identity, VIRTUAL_* effects, frame caps) travels as the raw
// profile text, see profileText().
struct Settings {
    // Without it only a game the app opened gets the module.
    uint32_t autoStart = 0;
    // The app chose a CPU and its cpuinfo_<package> was read.
    uint32_t cpuFile = 0;
};
const Settings& settings();
// The app's profile for this process, as written by the app (key=value lines).
const std::string& profileText();
bool loadSettings(zygisk::Api* api, const char* package, uint32_t uid);
// The last loadSettings got a proper answer from the companion, settings or not.
bool companionAnswered();
// Robian Game Turbo itself, whose config folder holds the profiles.
extern const char appPackage[];
const char* packageName();
// Sends the engine's frame counters to the companion, which publishes them for
// the app's floating counter. A no-op unless the profile asked for the counter.
void publishFps(int nativeFps, int generatedFps, int displayedFps, int frameTenths);
// Applies profile text the companion pushes while the game runs (settings changed
// in the app). `apply` is called from a background thread.
void watchLiveProfile(void (*apply)(const std::string& text));
// The picture of the game for the app's menu, in the game's data directory (GamePicture.java).
constexpr char pictureName[] = ".robian_picture";
// A shader mod's file in the game's data directory: this and the mod's id. The companion writes it before the
// game's engine starts and takes it away after the game.
constexpr char shaderModFile[] = ".robian_shader.";
void settingsCompanion(int socket);
}  // namespace game_module
