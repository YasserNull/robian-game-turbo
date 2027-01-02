#pragma once
// What the GLES and Vulkan parts of ShaderMods share: the mods of the running game and their values.
#include "mod.h"
#include "shadermods.h"
#include <atomic>
#include <mutex>

namespace robian::shader_mods {

// A uniform the mods set, with its value now.
struct Uniform {
    std::string name;
    float value[4] = {};
    int count = 0;
};

struct State {
    std::vector<Mod> mods;
    Values values;     // as the game started: a shader loaded later gets the same ones
    std::mutex mutex;  // |now|, and |uniforms|, whose number and names never change
    Values now;
    std::vector<Uniform> uniforms;
    std::atomic<unsigned> generation{0};  // counts their changes
};
// Null before start(), and without a mod.
State* state();

// Gives |program|, one of the engine's own, the values of the settings, and follows them.
void ownProgram(unsigned program);

void log(int priority, const char* format, ...) __attribute__((format(printf, 2, 3)));
void note(const std::string& line);

}  // namespace robian::shader_mods
