#pragma once
#include "settings.h"
#include "engine/device/overrides.h"
#include <string>
namespace game_module {
bool validPackage(const std::string& package);
// More than a profile takes: the values of a game's shader mods are in it (VIRTUAL_SHADER_VALUES).
constexpr size_t kMaxProfileBytes = 64 * 1024;
bool readProperties(const std::string& path, std::string& text, int* error = nullptr);
void parseProperties(const std::string& text, Settings& target, robian::device::Config* rules = nullptr);
}  // namespace game_module
