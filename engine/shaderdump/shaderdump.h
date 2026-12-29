#pragma once
// ShaderDump: a copy of every shader the game gives the driver, and of every compiled one the
// driver gives back, in files under /sdcard/shader/<package>/. It only reads: the driver gets the
// game's own arguments, and the game gets the driver's own answers.
//
// The calls are seen in RenderLog's wrappers, whether RenderLog logs or not: they already stand in
// front of every export and every proc address, and an address takes one hook.
//
// See README.md for the files and the log (tag ShaderDump).
#include <cstddef>
#include <string>

namespace robian::shader_dump {

struct Options {
    // The game's folder name under |root|. Without a valid one nothing is dumped.
    std::string package;
    std::string root = "/sdcard/shader";
    // The most bytes waiting for the writer thread. What does not fit is dropped and counted.
    size_t queueBytes = size_t(64) << 20;
    int summaryMs = 10000;
    // Tests: every log line also goes here.
    void (*sink)(const char* line) = nullptr;
};

// Call before the engine's hooks go in. Only the first call with a valid package counts.
void start(const Options& options);
// False before start, and once the game's folder turned out not to be writable.
bool active();
// Waits until everything taken so far is written (tests).
void flush();

// Tests: where the observers find the driver functions they call themselves (glGetProgramiv, ...).
void setDriverLookup(void* (*lookup)(const char* name));

}  // namespace robian::shader_dump
