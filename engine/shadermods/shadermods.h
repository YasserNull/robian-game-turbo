#pragma once
// ShaderMods: the shaders players change for a game. A game's shader goes to the driver as the
// turned-on mods make it, matched by its hash (whole files) or by its text (patches), and what the
// mod's own settings say goes with it: macros and SPIR-V constants as the game loads the shader,
// uniforms at any time. A changed shader the driver refuses is given back as the game's own.
//
// The calls are changed in RenderLog's wrappers, as ShaderDump sees them. See README.md.
#include <string>

namespace robian::shader_mods {

struct Options {
    // A mod's file is this with its id at the end.
    std::string files;
    std::string mods;     // VIRTUAL_SHADER_MODS: ids, in the order they change a shader
    std::string values;   // VIRTUAL_SHADER_VALUES
    std::string journal;  // the file of the details log (journal.h), "" for none
    // Tests: every log line also goes here.
    void (*sink)(const char* line) = nullptr;
};

// Call before the engine's hooks go in. Only the first call that finds a mod counts.
void start(const Options& options);

enum class Api { Gles, Vulkan };
// Whether a mod has something for this API, or for any.
bool active(Api api);
bool active();

// VIRTUAL_SHADER_VALUES as it is now. Uniforms follow; the rest keeps the values the game started with.
void applyValues(const std::string& values);
// The end of a GLES frame, on the game's thread with its context: changed uniforms go in.
void frame();

// The last frame for the shaders of mods (scene.h). Whether one asks for it, from start() on.
bool wantsScene();
// From the engine's hooks: the game leaves or gives up the framebuffer it draws to, or binds another one.
// |name| is the driver's.
void leavingFramebuffer();
void bindingFramebuffer(unsigned target, unsigned name);
// Whether a mod draws over the whole frame (passes.h), and the end of a frame of the game: |framebuffer| is the
// driver's name of what the game drew its window in.
bool wantsFrame();
void finish(unsigned framebuffer, int width, int height);
// Called with true before ShaderMods draws in the game's context, and with false after it.
void setOwnDrawing(void (*around)(bool on));

}  // namespace robian::shader_mods
