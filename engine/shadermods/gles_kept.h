#pragma once
// What a changed GLES call hands the driver, kept until the call is over. The generated wrappers have one.
#include <string>

namespace robian::shader_mods {

struct GlesKept {
    std::string text;
    const char* pointer = nullptr;
    // glCreateShaderProgramv: what the game gave, null when nothing was changed
    const char* const* given = nullptr;
    int count = 0;
};

}  // namespace robian::shader_mods
