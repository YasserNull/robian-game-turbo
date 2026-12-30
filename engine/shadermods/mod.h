#pragma once
// A shader mod as the engine has it: what it changes and the settings its author gave it. No driver
// calls here. The app makes the file from the mod's zip (core/shaders/ShaderPlan.kt), so the
// engine reads no zip and no JSON inside a game.
#include "edit.h"
#include <cstddef>
#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <utility>
#include <vector>

namespace robian::shader_mods {

struct Setting {
    enum class Kind { Toggle, Float, Int, Choice, Color, Vector, Flags };
    std::string id;
    Kind kind = Kind::Toggle;
    std::string initial;
    double low = 0, high = 0;  // Float, Int and each number of a Vector
    // Id and GLSL text. Of Flags, any number of them are chosen, and the text is a macro of their own or nothing.
    std::vector<std::pair<std::string, std::string>> choices;
    // Where the value goes. Any of them, or none.
    std::string uniform;    // a uniform's name: changes as the game runs
    std::string define;     // a macro's name, with its parameters if it has any
    int64_t constant = -1;  // a SPIR-V specialization constant
};

// Changes a part of the GLSL shaders it fits, by their text: a hash is another one wherever the game
// writes something of the phone's into its shaders.
struct Patch {
    std::string stage;                  // "vertex", ..., or "any"
    std::vector<std::string> contains;  // all of them, or it does not fit
    std::vector<std::pair<std::string, std::string>> replace;
};

// A shader of the mod's own that draws the whole picture anew.
struct Pass {
    std::string name;    // its file, for the log
    bool world = false;  // before the game's interface is drawn, or else at the end of the frame
    std::string output;  // the name of what it draws, or "" when it changes the picture
    // Up to 4 it is that part of the picture's, above that pixels.
    double width = 1, height = 1;
    std::string format = "rgba8";
    bool mipmaps = false;
    std::string setting;              // it draws only while this one is on, "" for always,
    std::vector<std::string> values;  // or is at one of these
    std::string text;
};
struct Texture {
    std::string name;
    int width = 0, height = 0;
    bool clamp = false, nearest = false, mipmaps = false;
    std::string pixels;  // RGBA, the lowest row first
};

struct Mod {
    std::string id;
    std::vector<Setting> settings;
    std::map<uint64_t, std::string> gles;             // by the hash of the game's own shader
    std::map<uint64_t, std::vector<uint32_t>> spirv;  // the same
    std::vector<Patch> patches;
    std::vector<EditFile> files;  // after the patches, in the order the app gives them
    std::vector<Pass> passes;
    std::vector<Texture> textures;
};

// Reads the app's file. On a false |error| says what is wrong with it.
bool parse(const std::string& file, Mod& mod, std::string& error);

// The chosen values of every mod's settings, "mod/setting value;mod/setting value".
using Values = std::map<std::string, std::string>;
Values parseValues(const std::string& text);
// The value |setting| has: the chosen one when it is one of its own, otherwise the author's default.
std::string valueOf(const Mod& mod, const Setting& setting, const Values& values);

// The value as numbers, for a uniform or a constant. Returns how many of |out| it is, 0 for text.
int numbers(const Setting& setting, const std::string& value, float out[4]);
// The text of its #define, or false when there is to be none (a toggle that is off).
bool literal(const Setting& setting, const std::string& value, std::string& text);

// Every GLSL text of |mod|.
void eachText(const Mod& mod, const std::function<void(const std::string& text)>& visit);
// The whole fragment shader of |pass|.
std::string passSource(const Mod& mod, const Pass& pass, const Values& values);
// Whether the settings have |pass| on.
bool wantsPass(const Mod& mod, const Pass& pass, const Values& values);

// How near each patch of the mods is to a shader of its stage, for the details log: |have| of the |of| texts it asks
// for, and |missing| says which it has not, or what rules it out.
struct Nearness {
    std::string patch;  // "mod/file"
    int have = 0, of = 0;
    std::string missing;
    bool fits = false;
};
std::vector<Nearness> nearness(const std::vector<Mod>& mods, const std::string& stage, const std::string& source);

// What the mods make of a game's GLSL, applied one after the other. |note| gets a line for each thing
// worth the author's notice. Returns the ids of the mods that changed it, "" for none.
std::string changeSource(const std::vector<Mod>& mods, const Values& values, uint64_t hash, const std::string& stage,
                         std::string& source, void (*note)(const std::string& line));
// The same for SPIR-V: the first mod with a file for it.
std::string changeSpirv(const std::vector<Mod>& mods, const Values& values, uint64_t hash, const uint32_t* code,
                        size_t words, std::vector<uint32_t>& out, void (*note)(const std::string& line));

}  // namespace robian::shader_mods
