// Puts RenderLog's wrappers on the exports of libEGL, libGLESv2/v3 and
// libvulkan. Engine builds only (needs Dobby through hook.h).
#include "internal.h"
#include "../hook.h"
#include "../shaderdump/shaderdump.h"
#include <android/log.h>
#include <dlfcn.h>
#include <mutex>
#include <string>

namespace robian::render_log {
namespace {
struct Result {
    int hooked = 0, engine = 0, missing = 0, failed = 0;
    std::string engineNames;
    int shaderHooks = 0, shaderMissing = 0;  // of the functions that carry shaders
};

// Hooks |symbol| with the wrapper of |table|'s entry |index| for export |number|.
void hookExport(const Table& table, int index, int number, void* symbol, Result& result) {
    const Entry& entry = table.entries[index];
    // The engine's own hooks come first; their functions are not wrapped
    // here (see engineOriginal; frame ends come from the engine's swap and
    // present hooks).
    if (engine::isHooked(symbol)) {
        ++result.engine;
        if (result.engineNames.size() < 900) result.engineNames += std::string(" ") + entry.name;
        return;
    }
    // Straight into the table: another thread may call the function as soon as it is hooked.
    const int slot = kExportSlots[number];
    void*& original = table.originals[index][slot];
    table.targets[index][number] = symbol;
    if (engine::hookFunction(symbol, entry.at(slot), &original, enabled() ? "render_log" : "shader_dump") != 0 ||
        !original) {
        ++result.failed;
        original = table.targets[index][number] = nullptr;
        __android_log_print(ANDROID_LOG_WARN, entry.more && shader_dump::active() ? "ShaderDump" : "RenderLog",
                            "hook %s at %p failed", entry.name, symbol);
        return;
    }
    ++result.hooked;
    if (entry.more) ++result.shaderHooks;
}

void hookTable(const Table& table, void* const* libraries, int libraryCount, Result& result) {
    for (int i = 0; i < table.count; ++i) {
        const Entry& entry = table.entries[i];
        if (!wanted(entry)) continue;
        int found = 0;
        void* last = nullptr;
        for (int l = 0; l < libraryCount && found < (entry.more ? kExports : 1); ++l) {
            void* symbol = libraries[l] ? dlsym(libraries[l], entry.name) : nullptr;
            if (!symbol || symbol == last) continue;
            hookExport(table, i, found++, symbol, result);
            last = symbol;
        }
        if (found) continue;
        ++result.missing;
        if (entry.more) ++result.shaderMissing;
    }
}
}  // namespace

void install() {
    if (!enabled() && !shader_dump::active()) return;
    static std::once_flag once;
    std::call_once(once, [] {
        void* egl[] = {dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL)};
        // libGLESv3 is usually the same library as libGLESv2; where it is a
        // copy with its own addresses, only v2's functions are wrapped, the
        // ones that carry shaders aside, and v3's go through eglGetProcAddress
        // routing.
        void* gles[] = {dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL), dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL)};
        void* vulkan[] = {dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL)};
        Result result;
        hookTable(eglTable(), egl, 1, result);
        hookTable(glesTable(), gles, 2, result);
        hookTable(vulkanTable(), vulkan, 1, result);
        if (shader_dump::active())
            __android_log_print(ANDROID_LOG_INFO, "ShaderDump",
                                "hooks: %d exports that carry shaders, %d functions not exported (reached through "
                                "proc-address routing)",
                                result.shaderHooks, result.shaderMissing);
        if (!enabled()) return;
        emitf(
            "installed: %d functions wrapped, %d left to the engine's hooks, %d not exported (reached through proc-address routing), %d failed",
            result.hooked, result.engine, result.missing, result.failed);
        if (!result.engineNames.empty()) emitf("engine hooks:%s", result.engineNames.c_str());
    });
}

}  // namespace robian::render_log
