#pragma once
// What a mod draws over the whole picture (its passes/), and its own textures. See "Passes" in README.md.
#include "mod.h"
#include <string>

namespace robian::shader_mods::passes {

// Once, before any other call.
void start(const std::vector<Mod>& mods);
// Whether a mod has one for the world without the interface, or for the whole frame.
bool wantsWorld();
bool wantsFrame();

// What to draw on. |texture| is a copy of what |framebuffer| shows, 0 while there is none.
struct Picture {
    bool world = false;
    unsigned texture = 0, format = 0;
    int width = 0, height = 0;
    unsigned framebuffer = 0;
    int firstUnit = 0;  // of the scene: those below are free
    unsigned frame = 0;
};
// Each at most once a frame. The game's state is as before, but for the units and the bound framebuffers.
void draw(const Picture& picture);

// Whether a sampler of this name is a texture of a mod's or the picture of a pass.
bool known(const std::string& sampler);
// What it is now in this context, 0 for nothing. May use |unit| to make it.
unsigned texture(const std::string& sampler, int unit);

}  // namespace robian::shader_mods::passes
