#pragma once
// The sun's own picture of the scene, for true shadows: the draws of the game that a mod marks are drawn a
// second time, seen from the sun. See "Shadows" in README.md.
#include "drawing.h"
#include <optional>
#include <vector>

namespace robian::shader_mods::shadows {

// What a program's mark says: where its matrix of the camera is (whole or in four columns), and how far from
// the camera shadows are wanted, in metres. No places: the program casts none.
struct Caster {
    std::vector<GLint> matrix;
    float reach = 0;
};

// One context's. Its textures live and die with the context.
struct State {
    GLuint map = 0, framebuffer = 0, none = 0;  // |none|: what the unit has while there is no map
    unsigned frame = ~0u;                       // that the map was drawn in
    bool failed = false, told = false;
    float light[16] = {};   // the world to the map, -1 to 1
    float matrix[16] = {};  // the same, 0 to 1: for the shaders
};

// The camera of the world and the way to the sun or the moon.
struct View {
    double eye[3], ahead[3], sun[3];
};

// Lays the map out for a frame and empties it. False when the driver refuses it.
bool begin(State& state, int unit, const View& view, float reach, unsigned frame);
// The texture for |unit|: the map of this frame, or one that shades nothing.
GLuint texture(State& state, int unit, unsigned frame);

// While it lives, what |caster|'s program in use draws goes into the map. False when this draw casts nothing:
// only what writes depth and is seen with perspective does.
class Onto {
public:
    Onto(State& state, const Caster& caster);
    ~Onto();
    Onto(const Onto&) = delete;
    Onto& operator=(const Onto&) = delete;
    explicit operator bool() const { return on_; }

private:
    void put(const float* matrix);
    const Caster& caster_;
    float camera_[16] = {};
    GLint framebuffer_ = 0, viewport_[4] = {}, function_ = 0, mask_[4] = {};
    float factor_ = 0, units_ = 0;
    std::optional<Switched> stencil_, scissor_, cull_, offset_;
    bool on_ = false;
};

}  // namespace robian::shader_mods::shadows
