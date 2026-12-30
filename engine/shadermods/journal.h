#pragma once
// The details log of ShaderMods (VIRTUAL_SHADER_LOG): a file of the game's own with every step of its shader mods
// and why one did not happen. It does not go through logcat, which drops lines of a busy game. While it is off,
// nothing here does anything but write().
#include <string>

namespace robian::shader_mods::journal {

// Turns it on. |path| is made with its folders; a long one of earlier starts is emptied.
void open(const std::string& path);
bool on();
// A line that is in logcat already.
void write(int priority, const char* text);
// A line only for who asked for details: in logcat and in the file.
void detail(const char* format, ...) __attribute__((format(printf, 1, 2)));
// The same, once for each text.
void once(const char* format, ...) __attribute__((format(printf, 1, 2)));

// What happens many times a frame is counted, and told every few seconds.
enum class Count {
    Frames,
    Pictures,       // of the world, taken
    NotWhole,       // not taken: only a part of a framebuffer was drawn in
    SmallerCamera,  // not taken: a smaller framebuffer than the world's
    SmallPicture,   // not taken: the interface drawn as the world is
    Draws,          // the game's, seen
    CasterDraws,    // of a program that says //robian-caster
    Cast,           // drawn into the map of the shadows
    NoPicture,      // the rest are why a caster was not drawn there
    NobodyReads,
    NoCamera,
    NoSun,
    NoDepth,
    FlatCamera,
    kCounts
};
void count(Count what);
// Counts by name, for what there is little of.
void tally(const std::string& what);

// How near a patch of a mod is to a shader of the game: it has |have| of the |of| texts it asks for. |missing| says
// which it has not, or what rules it out.
void near(const std::string& patch, int have, int of, const std::string& missing, bool fits);

// The end of a frame. True when the counts of the last seconds were just told.
bool frame();
// Tells them now.
void summary();

}  // namespace robian::shader_mods::journal
