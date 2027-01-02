#pragma once
// The game's last frame for the shaders of mods: its picture, its depth, the values its uniforms had, and a
// map of what stands between the sun and the ground. See "The last frame" in README.md.
#include <string>

namespace robian::shader_mods::scene {

using Program = unsigned int;

constexpr int kUnits = 4;  // the last texture units: the picture, its depth, the map of the sun and the shadows
// Where a program has the uniforms that are filled in for it, -1 without.
struct Ready {
    int samplers[kUnits] = {-1, -1, -1, -1};
    int shadowMatrix = -1;
    int size = -1, sunMatrix = -1, sun = -1, light = -1;
    int camera = -1, inverse = -1, lastCamera = -1, place = -1;
    int time = -1;
    // Whether one of them is of the scene.
    bool scene() const {
        for (const int sampler : samplers)
            if (sampler >= 0) return true;
        return size >= 0 || shadowMatrix >= 0 || sunMatrix >= 0 || sun >= 0 || light >= 0 || camera >= 0 ||
               inverse >= 0 || lastCamera >= 0 || place >= 0;
    }
};
Ready readyIn(Program program);
// Fills them in, for the program in use.
void give(const Ready& to);

// Whether a mod's shader asks for any of it. Without one nothing here is called.
bool wanted();
// The details log: where this thread's picture, sun and shadows stand.
void report();
void want();

// |program| was linked with changed shaders, whose text is |source|, or without any.
void linked(Program program, const std::string& source);
void forget(Program program);
// Around the game's glUseProgram.
void beforeUse(Program program);
void used(Program program);
// Around a draw of the game's: while a marked program is in use, true and the draw is to be made once more,
// into the map of the shadows, before endCast.
bool beginCast();
void endCast();
// The game leaves or clears the framebuffer it draws to.
void leaving();
void binding(unsigned framebuffer);
void frameEnd();
// Counts the ends of this thread's frames.
unsigned frames();
// The units of the game's shaders for the mods' own textures were used for something else.
void bindPicturesAgain();

}  // namespace robian::shader_mods::scene
