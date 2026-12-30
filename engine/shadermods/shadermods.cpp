#include "shadermods.h"
#include "journal.h"
#include "passes.h"
#include "scene.h"
#include "state.h"
#include <android/log.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <set>
#include <unistd.h>

namespace robian::shader_mods {
namespace {
std::mutex gStartMutex;
// Never deleted: the game's threads may still be here while the process exits.
std::atomic<State*> gState{nullptr};
std::atomic<bool> gGles{false}, gVulkan{false};
void (*gSink)(const char*) = nullptr;

// The ids become file names, so nothing else is taken for one.
bool validId(const std::string& id) {
    if (id.empty() || id.size() > 64 || id.front() == '.') return false;
    for (const char c : id)
        if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-')) return false;
    return true;
}

bool load(const std::string& path, const std::string& id, Mod& mod) {
    std::ifstream input(path, std::ios::binary);
    if (!input) {
        log(ANDROID_LOG_WARN, "%s is turned on, but %s cannot be read: %s", id.c_str(), path.c_str(),
            std::strerror(errno));
        return false;
    }
    const std::string file((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
    std::string error;
    if (!parse(file, mod, error)) {
        log(ANDROID_LOG_ERROR, "%s is left out: its file is broken: %s", id.c_str(), error.c_str());
        return false;
    }
    if (mod.id != id) {
        log(ANDROID_LOG_ERROR, "%s is left out: its file is %s's", id.c_str(), mod.id.c_str());
        return false;
    }
    log(ANDROID_LOG_INFO,
        "%s: %zu GLES shaders, %zu Vulkan shaders, %zu patches, %zu passes, %zu textures, "
        "%zu settings",
        id.c_str(), mod.gles.size(), mod.spirv.size(), mod.patches.size() + mod.files.size(), mod.passes.size(),
        mod.textures.size(), mod.settings.size());
    return true;
}

// Whether a shader of |mod| names something scene.h gives.
bool asksForScene(const Mod& mod) {
    const auto has = [](const std::string& text, const char* part) { return text.find(part) != std::string::npos; };
    std::set<const std::string*> own;
    for (const Pass& pass : mod.passes) {
        if (pass.world) return true;
        own.insert(&pass.text);
    }
    bool asks = false;
    eachText(mod, [&](const std::string& text) {
        if (own.count(&text))
            for (const char* part :
                 {"robian_Scene", "robian_Sun", "robian_Light", "robian_Camera", "robian_LastCamera", "robian_Shadow"})
                asks |= has(text, part);
        else
            asks |= has(text, "robian_") || has(text, "//robian-scene-end") || has(text, "//robian-camera") ||
                    has(text, "//robian-world") || has(text, "//robian-caster");
    });
    return asks;
}

// What the details log says of a mod as it is turned on.
void describe(const Mod& mod, const Values& values) {
    if (!journal::on()) return;
    for (const Setting& setting : mod.settings)
        journal::detail("%s: setting %s = %s", mod.id.c_str(), setting.id.c_str(),
                        valueOf(mod, setting, values).c_str());
    for (const Pass& pass : mod.passes)
        journal::detail("%s: %s draws on the %s%s%s; now %s", mod.id.c_str(), pass.name.c_str(),
                        pass.world ? "world" : "frame", pass.setting.empty() ? "" : " with ", pass.setting.c_str(),
                        wantsPass(mod, pass, values) ? "on" : "off");
    journal::detail("%s: %s the picture of the world", mod.id.c_str(),
                    asksForScene(mod) ? "asks for" : "does not ask for");
}

// Fills in the values of |uniforms|, in the order the mods and their settings name them. True when one changed.
bool setUniforms(const std::vector<Mod>& mods, const Values& values, std::vector<Uniform>& uniforms) {
    bool changed = false;
    size_t at = 0;
    for (const Mod& mod : mods)
        for (const Setting& setting : mod.settings) {
            if (setting.uniform.empty()) continue;
            if (at == uniforms.size()) uniforms.push_back({setting.uniform, {}, 0});
            Uniform& uniform = uniforms[at++];
            float value[4] = {};
            const int count = numbers(setting, valueOf(mod, setting, values), value);
            changed |= count != uniform.count || std::memcmp(value, uniform.value, sizeof(value)) != 0;
            uniform.count = count;
            std::memcpy(uniform.value, value, sizeof(value));
        }
    return changed;
}
}  // namespace

void log(int priority, const char* format, ...) {
    char line[1024];
    va_list args;
    va_start(args, format);
    std::vsnprintf(line, sizeof(line), format, args);
    va_end(args);
    __android_log_print(priority, "ShaderMods", "%s", line);
    journal::write(priority, line);
    if (gSink) gSink(line);
}
void note(const std::string& line) { log(ANDROID_LOG_INFO, "%s", line.c_str()); }

void start(const Options& options) {
    std::lock_guard<std::mutex> lock(gStartMutex);
    if (gState.load(std::memory_order_relaxed)) return;
    gSink = options.sink;
    journal::open(options.journal);
    journal::detail("---- a game starts, process %d ----", int(getpid()));
    journal::detail("mods turned on: \"%s\"; chosen settings: \"%s\"", options.mods.c_str(), options.values.c_str());
    journal::detail("their files: %s<id>", options.files.c_str());
    if (options.mods.empty()) return;
    auto* made = new State;
    made->values = parseValues(options.values);
    bool gles = false, vulkan = false;
    for (size_t at = 0; at < options.mods.size();) {
        const size_t end = std::min(options.mods.find(';', at), options.mods.size());
        const std::string id = options.mods.substr(at, end - at);
        at = end + 1;
        if (id.empty()) continue;
        Mod mod;
        if (!validId(id)) {
            log(ANDROID_LOG_WARN, "\"%s\" is no mod's id", id.c_str());
        } else if (load(options.files + id, id, mod)) {
            gles |= !mod.gles.empty() || !mod.patches.empty() || !mod.files.empty() || !mod.passes.empty();
            vulkan |= !mod.spirv.empty();
            if (asksForScene(mod)) scene::want();
            describe(mod, made->values);
            made->mods.push_back(std::move(mod));
        }
    }
    if (!gles && !vulkan) {
        journal::detail("no mod that is turned on changes anything: nothing more happens");
        delete made;
        return;
    }
    made->now = made->values;
    setUniforms(made->mods, made->values, made->uniforms);
    passes::start(made->mods);
    gState.store(made, std::memory_order_release);
    gGles.store(gles, std::memory_order_release);
    gVulkan.store(vulkan, std::memory_order_release);
    journal::detail("on for%s%s; the picture of the world is %s", gles ? " GLES" : "", vulkan ? " Vulkan" : "",
                    scene::wanted() ? "wanted" : "not wanted, so there are no shadows and no passes on the world");
}

State* state() { return gState.load(std::memory_order_acquire); }

bool active(Api api) { return (api == Api::Gles ? gGles : gVulkan).load(std::memory_order_acquire); }
bool active() { return active(Api::Gles) || active(Api::Vulkan); }

void applyValues(const std::string& values) {
    State* running = state();
    if (!running) return;
    std::lock_guard<std::mutex> lock(running->mutex);
    Values now = parseValues(values);
    const bool changed = now != running->now;
    if (changed) journal::detail("settings changed while the game runs: \"%s\"", values.c_str());
    running->now = std::move(now);
    if (setUniforms(running->mods, running->now, running->uniforms) || changed)
        running->generation.fetch_add(1, std::memory_order_release);
}

}  // namespace robian::shader_mods
