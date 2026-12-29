#pragma once
// The game's last frame for the shaders of mods: its picture, its depth, the values its uniforms had, and a
// map of what stands between the sun and the ground. See "The last frame" in README.md.
#include <string>

namespace robian::shader_mods::scene {

using Program = unsigned int;

// Whether a mod's shader asks for any of it. Without one nothing here is called.
bool wanted();
void want();

// |program| was linked with changed shaders, whose text is |source|, or without any.
void linked(Program program, const std::string& source);
void forget(Program program);
// Around the game's glUseProgram.
void beforeUse(Program program);
void used(Program program);
// The game leaves or clears the framebuffer it draws to.
void leaving();
void binding(unsigned framebuffer);
void frameEnd();

}  // namespace robian::shader_mods::scene
