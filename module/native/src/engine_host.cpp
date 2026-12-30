#include "engine_host.h"
#include "settings.h"
#include "log.h"
#include "engine/engine.h"
#include <string>

namespace game_module::host {
void startEngine(const std::string& dataFolder) {
    if (!robian::engine::loadGraphicsLibraries()) {
        MODULE_WARN("[Engine] EGL/GLES unavailable in %s; graphics features off", packageName());
        return;
    }
    const std::string& profile = profileText();
    robian::engine::setFpsPublisher(publishFps);
    robian::engine::Host host;
    // In the game's own files, beside its logs: it cannot reach the app's. The app reads them as root.
    if (!dataFolder.empty()) host.shaderCapture = dataFolder + "/files/robian/shaders";
    if (!dataFolder.empty()) host.shaderMods = dataFolder + "/" + shaderModFile;
    if (!dataFolder.empty()) host.shaderLog = dataFolder + "/files/robian/shaders.log";
    robian::engine::start(profile, host);
    watchLiveProfile([](const std::string& text) { robian::engine::applyConfigText(text); });
    MODULE_INFO("[Engine] target=%s profileBytes=%zu", ENGINE_TARGET_NAME, profile.size());
}
}  // namespace game_module::host
