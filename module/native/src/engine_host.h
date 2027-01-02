#pragma once
#include <string>

namespace game_module::host {
// Starts the shared graphics engine for this process from its profile: GPU
// identity, reduced resolution, frame caps, upscaler, motion blur and Frame
// Generation. Does nothing the engine would not do in the virtual environment.
// |dataFolder| is the game's own data folder, or empty when it is not known.
void startEngine(const std::string& dataFolder);
}  // namespace game_module::host
