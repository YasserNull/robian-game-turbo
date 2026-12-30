// Settings the engine reads once, before the game draws, from the profile text.
#include "engine.h"
#include "device/device.h"
#include "renderlog/renderlog.h"
#include "scenecapture/scenecapture.h"
#include "shaderdump/shaderdump.h"
#include "shadermods/shadermods.h"
#include <cmath>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <string>
#include <utility>
#include <vector>

namespace robian::engine {
namespace {
// Profiles are stored by java.util.Properties, which escapes ':' '=' '#' '!'
// and backslashes. Undo it so the engine sees the values as they were set.
std::string unescape(const std::string& value) {
    std::string out;
    for (size_t i = 0; i < value.size(); ++i) {
        if (value[i] != '\\' || i + 1 == value.size()) {
            out += value[i];
            continue;
        }
        const char next = value[++i];
        switch (next) {
            case 't':
                out += '\t';
                break;
            case 'n':
                out += '\n';
                break;
            case 'r':
                out += '\r';
                break;
            case 'f':
                out += '\f';
                break;
            case 'u':
                if (i + 4 < value.size()) {
                    const unsigned long code = std::strtoul(value.substr(i + 1, 4).c_str(), nullptr, 16);
                    if (code < 0x80)
                        out += char(code);
                    else if (code < 0x800) {
                        out += char(0xC0 | (code >> 6));
                        out += char(0x80 | (code & 0x3F));
                    } else {
                        out += char(0xE0 | (code >> 12));
                        out += char(0x80 | ((code >> 6) & 0x3F));
                        out += char(0x80 | (code & 0x3F));
                    }
                    i += 4;
                    break;
                }
                out += next;
                break;
            default:
                out += next;
                break;
        }
    }
    return out;
}
std::string trimmed(const std::string& value) {
    const size_t first = value.find_first_not_of(" \t");
    if (first == std::string::npos) return {};
    return value.substr(first, value.find_last_not_of(" \t") - first + 1);
}
std::vector<std::pair<std::string, std::string>> entries(const std::string& profile) {
    std::vector<std::pair<std::string, std::string>> found;
    for (size_t start = 0; start < profile.size();) {
        size_t end = profile.find('\n', start);
        if (end == std::string::npos) end = profile.size();
        std::string line = profile.substr(start, end - start);
        start = end + 1;
        if (!line.empty() && line.back() == '\r') line.pop_back();
        const size_t equal = line.find('=');
        if (equal == std::string::npos || line[0] == '#') continue;
        found.emplace_back(line.substr(0, equal), unescape(line.substr(equal + 1)));
    }
    return found;
}
}  // namespace

std::vector<std::pair<std::string, std::string>> profileEntries(const std::string& profile) { return entries(profile); }

std::string profileValue(const std::string& profile, const std::string& key) {
    std::string value;
    for (const auto& [name, raw] : entries(profile))
        if (name == key) value = trimmed(raw);
    return value;
}

// MSAA and texture quality are parsed as the app parses them (core/Msaa.kt,
// core/TextureQuality.kt).
void applyLaunchText(const std::string& profile) {
    static constexpr const char* kGpuKeys[] = {"GPU_NAME",    "GPU_VENDOR",        "GPU_TYPE",       "VENDOR_ID",
                                               "DEVICE_ID",   "OPENGL_ES_VERSION", "VULKAN_VERSION", "GLSL_VERSION",
                                               "EGL_VERSION", "DRIVER_VERSION",    "DRIVER_NAME",    "DRIVER_INFO"};
    std::vector<std::pair<std::string, std::string>> gpu;
    int samples = 0, filtering = 0, anisotropy = 0;
    float bias = 0.f;
    for (const auto& [key, raw] : entries(profile)) {
        for (const char* wanted : kGpuKeys)
            if (key == wanted) gpu.emplace_back(key, raw);
        const std::string value = trimmed(raw);
        if (key == "VIRTUAL_MSAA")
            samples = value == "1x" ? 1 : value == "2x" ? 2 : value == "4x" ? 4 : 0;
        else if (key == "VIRTUAL_TEXTURE_FILTERING")
            filtering = value == "Balanced" ? 1 : value == "Performance" ? 2 : 0;
        else if (key == "VIRTUAL_ANISOTROPY") {
            char* end = nullptr;
            const long level = std::strtol(value.c_str(), &end, 10);
            const bool known = level == 1 || level == 2 || level == 4 || level == 8 || level == 16;
            anisotropy = *end == 0 && known ? int(level) : 0;
        } else if (key == "VIRTUAL_LOD_BIAS") {
            char* end = nullptr;
            const float parsed = std::strtof(value.c_str(), &end);
            bias = end != value.c_str() && *end == 0 && std::isfinite(parsed) ? std::fmax(-4.f, std::fmin(4.f, parsed))
                                                                              : 0.f;
        }
    }
    setGpuConfig(gpu);
    setTextureSettings(bias, filtering, anisotropy);
    setMsaa(samples);
    // Call logging: installed after the engine's hooks.
    render_log::configure(render_log::optionsFromProfile(profile));
    scene_capture::configure(scene_capture::wantedBy(profile));
}

namespace {
// SCREEN_RESOLUTION as the app writes it ("792x360"), or 0x0 for the game's own size.
void reducedSize(const std::string& profile, int& width, int& height) {
    width = height = 0;
    const std::string value = profileValue(profile, "SCREEN_RESOLUTION");
    const size_t x = value.find_first_of("xX");
    if (x == std::string::npos) return;
    auto number = [](std::string text) {
        while (!text.empty() && text.back() == ' ') text.pop_back();
        while (!text.empty() && text.front() == ' ') text.erase(0, 1);
        if (text.empty() || text.size() > 5) return 0;
        for (char c : text)
            if (c < '0' || c > '9') return 0;
        const int parsed = std::atoi(text.c_str());
        return parsed <= 16384 ? parsed : 0;
    };
    const int w = number(value.substr(0, x)), h = number(value.substr(x + 1));
    if (w > 0 && h > 0) {
        width = w;
        height = h;
    }
}
}  // namespace

void start(const std::string& profile, const Host& host) {
    // Before anything that may install the hooks: applying the profile already can.
    if (profileValue(profile, "VIRTUAL_SHADER_CAPTURE") == "true") {
        shader_dump::Options capture;
        capture.folder = host.shaderCapture;
        shader_dump::start(capture);
    }
    shader_mods::Options mods;
    mods.files = host.shaderMods;
    mods.mods = profileValue(profile, "VIRTUAL_SHADER_MODS");
    mods.values = profileValue(profile, "VIRTUAL_SHADER_VALUES");
    if (profileValue(profile, "VIRTUAL_SHADER_LOG") == "true") mods.journal = host.shaderLog;
    shader_mods::start(mods);
    device::configure(profile);
    device::hookProperties();
    if (!host.cpuInfo.empty() && !profileValue(profile, "prop>ro.soc.model").empty())
        device::serveCpuInfo(host.cpuInfo);
    device::serveMemory();
    applyLaunchText(profile);
    // A host may report the display before or after the start.
    if (host.displayMaxRefreshRate > 0.f) setDisplayMaxRefreshRate(host.displayMaxRefreshRate);
    if (host.displayWidth > 0 && host.displayHeight > 0) setWindowSize(host.displayWidth, host.displayHeight);
    setAndroidUiReduced(host.scalesAndroidUi);
    int width, height;
    reducedSize(profile, width, height);
    setScreen(width, height, 0.f);
    applyConfigText(profile);
    installHooks();
}

#if ENGINE_HAS_LIVE_CONFIG_FILE
void startFromFile(const std::string& path, const Host& host) {
    std::ifstream input(path, std::ios::binary);
    const std::string profile((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
    Host withFiles = host;
    // What the app keeps beside the profile: the chosen CPU as cpuinfo_<package>, and the shaders in
    // shaders/<package> (core/shaders/ShaderFolder.kt).
    const size_t slash = path.rfind('/');
    if (slash != std::string::npos) {
        const std::string folder = path.substr(0, slash + 1), package = path.substr(slash + 1);
        if (withFiles.cpuInfo.empty()) {
            std::ifstream cpu(folder + "cpuinfo_" + package, std::ios::binary);
            withFiles.cpuInfo.assign(std::istreambuf_iterator<char>(cpu), std::istreambuf_iterator<char>());
        }
        const std::string shaders = folder + "shaders/" + package;
        if (withFiles.shaderCapture.empty()) withFiles.shaderCapture = shaders + "/captured";
        if (withFiles.shaderMods.empty()) withFiles.shaderMods = shaders + "/plans/";
        if (withFiles.shaderLog.empty()) withFiles.shaderLog = shaders + "/shaders.log";
    }
    start(profile, withFiles);
    setLiveConfigPath(path);
}
#endif
}  // namespace robian::engine
