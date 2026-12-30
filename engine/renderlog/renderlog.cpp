// RenderLog core: options, counters, frames, the log and proc-address routing.
// The hooks themselves are installed by install.cpp (engine builds
// only); the device tests route the driver's functions through route().
#include "internal.h"
#include "../shaderdump/shaderdump.h"
#include "../shadermods/journal.h"
#include "../shadermods/shadermods.h"
#include <android/log.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <algorithm>
#include <chrono>
#include <cstdarg>
#include <cstdlib>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace robian::render_log {

// Defined by the API sources; called at each frame end.
void glesFrameEnd(bool report);
void vulkanFrameEnd(bool report);
void vulkanMapRequest();

namespace {
constexpr const char* kTag = "RenderLog";
using Clock = std::chrono::steady_clock;

Options gOptions;
std::atomic<bool> gEnabled{false};
std::mutex gOutputMutex;
FILE* gFile = nullptr;
void (*gSink)(const char*) = nullptr;
bool (*gMutePredicate)() = nullptr;

std::atomic<uint32_t> gInterval[kApis][kMaxPerApi];
std::atomic<uint32_t> gFirstSeen[kApis][kMaxPerApi];
std::atomic<long long> gFrame{0};
std::atomic<bool> gCapturing{false};
std::atomic<int> gCaptureLines{0};
std::atomic<bool> gCaptureCut{false};
std::atomic<bool> gCaptureRequested{false};

std::mutex gFrameMutex;
Clock::time_point gIntervalStart{};
Clock::time_point gLastCapture{};
long long gIntervalFrames = 0;
bool gStarted = false;

thread_local int tMuteDepth = 0;
thread_local int tThreadState = -1;  // -1 unknown, 0 recorded, 1 muted by name

std::string trimmed(const std::string& value) {
    const size_t first = value.find_first_not_of(" \t\r");
    if (first == std::string::npos) return {};
    return value.substr(first, value.find_last_not_of(" \t\r") - first + 1);
}
std::string value(const std::string& profile, const char* key) {
    std::string found;
    const std::string prefix = std::string(key) + "=";
    for (size_t start = 0; start < profile.size();) {
        size_t end = profile.find('\n', start);
        if (end == std::string::npos) end = profile.size();
        const std::string line = profile.substr(start, end - start);
        start = end + 1;
        if (line.compare(0, prefix.size(), prefix) == 0) found = trimmed(line.substr(prefix.size()));
    }
    return found;
}
int number(const std::string& text, int fallback, int low, int high) {
    if (text.empty()) return fallback;
    char* end = nullptr;
    const long parsed = std::strtol(text.c_str(), &end, 10);
    if (*end != 0) return fallback;
    return int(std::max<long>(low, std::min<long>(high, parsed)));
}
long tid() { return long(syscall(SYS_gettid)); }

const Table& tableOf(Api api) {
    switch (api) {
        case Api::Gles:
            return glesTable();
        case Api::Egl:
            return eglTable();
        default:
            return vulkanTable();
    }
}

void emitLocked(const char* line) {
    __android_log_print(ANDROID_LOG_INFO, kTag, "%s", line);
    if (gFile) {
        std::fputs(line, gFile);
        std::fputc('\n', gFile);
    }
    if (gSink) gSink(line);
}

void summary(double seconds, long long frames) {
    struct Item {
        uint32_t calls;
        Api api;
        int index;
    };
    std::vector<Item> items;
    uint64_t total = 0;
    for (int a = 0; a < kApis; ++a) {
        const Table& table = tableOf(Api(a));
        for (int i = 0; i < table.count; ++i) {
            const uint32_t calls = gInterval[a][i].exchange(0, std::memory_order_relaxed);
            if (!calls) continue;
            total += calls;
            items.push_back({calls, Api(a), i});
        }
    }
    std::sort(items.begin(), items.end(), [](const Item& x, const Item& y) { return x.calls > y.calls; });
    const double perFrame = frames > 0 ? double(frames) : 1.0;
    emitf("summary: %lld frames in %.1f s (%.1f fps), %.0f calls per frame, %zu functions used", frames, seconds,
          seconds > 0 ? frames / seconds : 0.0, total / perFrame, items.size());
    // Ten functions a line, every function that was called.
    char line[1024];
    int length = 0;
    for (size_t i = 0; i < items.size(); ++i) {
        const Table& table = tableOf(items[i].api);
        length += std::snprintf(line + length, sizeof(line) - length, "%s%s %.1f",
                                length ? ", " : "  per frame: ", table.entries[items[i].index].name,
                                items[i].calls / perFrame);
        if ((i + 1) % 10 == 0 || i + 1 == items.size() || length > int(sizeof(line)) - 96) {
            emit(line);
            length = 0;
        }
    }
}
}  // namespace

Options optionsFromProfile(const std::string& profile) {
    Options options;
    const std::string on = value(profile, "VIRTUAL_RENDER_LOG");
    options.enabled = on == "true" || on == "1";
    options.firstCalls = number(value(profile, "VIRTUAL_RENDER_LOG_FIRST"), options.firstCalls, 0, 1000);
    options.captureEverySeconds =
        number(value(profile, "VIRTUAL_RENDER_LOG_CAPTURE_EVERY"), options.captureEverySeconds, 0, 3600);
    options.captureLines =
        number(value(profile, "VIRTUAL_RENDER_LOG_CAPTURE_LINES"), options.captureLines, 100, 1000000);
    options.summarySeconds = number(value(profile, "VIRTUAL_RENDER_LOG_SUMMARY"), options.summarySeconds, 1, 3600);
    options.file = value(profile, "VIRTUAL_RENDER_LOG_FILE");
    return options;
}

void configure(const Options& options) {
    std::lock_guard<std::mutex> lock(gOutputMutex);
    gOptions = options;
    if (gFile) {
        std::fclose(gFile);
        gFile = nullptr;
    }
    if (options.enabled && !options.file.empty()) {
        gFile = std::fopen(options.file.c_str(), "a");
        if (gFile)
            std::setvbuf(gFile, nullptr, _IOLBF, 0);
        else
            __android_log_print(ANDROID_LOG_WARN, kTag, "cannot open %s; logcat only", options.file.c_str());
    }
    gEnabled = options.enabled;
    if (options.enabled)
        __android_log_print(
            ANDROID_LOG_INFO, kTag,
            "on: first %d calls per function, a whole frame every %d s (at most %d lines), summary every %d s%s%s",
            options.firstCalls, options.captureEverySeconds, options.captureLines, options.summarySeconds,
            options.file.empty() ? "" : ", file ", options.file.c_str());
}

bool enabled() { return gEnabled.load(std::memory_order_relaxed); }

void setMutePredicate(bool (*predicate)()) { gMutePredicate = predicate; }
void setLineSink(void (*sink)(const char*)) {
    std::lock_guard<std::mutex> lock(gOutputMutex);
    gSink = sink;
}

Mute::Mute() { ++tMuteDepth; }
Mute::~Mute() { --tMuteDepth; }

bool ownCall() {
    if (tMuteDepth > 0) return true;
    if (gMutePredicate && gMutePredicate()) return true;
    if (tThreadState < 0) {
        char name[17] = {};
        prctl(PR_GET_NAME, name, 0, 0, 0);
        // Android's UI renderer (HWUI) draws the app's views with GLES on this thread.
        tThreadState = std::strcmp(name, "RenderThread") == 0 ? 1 : 0;
    }
    return tThreadState == 1;
}
bool threadMuted() { return !enabled() || ownCall(); }
bool dumping() { return shader_dump::active() && !ownCall(); }
bool modding(Api api) {
    if (api == Api::Egl) return false;
    return shader_mods::active(api == Api::Gles ? shader_mods::Api::Gles : shader_mods::Api::Vulkan) && !ownCall();
}
bool shadersWanted() { return shader_dump::active() || shader_mods::active(); }
bool wanted(const Entry& entry) {
    return enabled() || (entry.scene ? shader_mods::wantsScene() : entry.more && shadersWanted());
}

void emit(const char* line) {
    if (gCapturing.load(std::memory_order_relaxed)) {
        const int used = gCaptureLines.fetch_add(1, std::memory_order_relaxed);
        if (used >= gOptions.captureLines) {
            if (!gCaptureCut.exchange(true)) {
                std::lock_guard<std::mutex> lock(gOutputMutex);
                char note[96];
                std::snprintf(note, sizeof(note), "capture: cut at %d lines", gOptions.captureLines);
                emitLocked(note);
            }
            return;
        }
    }
    std::lock_guard<std::mutex> lock(gOutputMutex);
    emitLocked(line);
}

void emitf(const char* format, ...) {
    char line[1024];
    va_list args;
    va_start(args, format);
    std::vsnprintf(line, sizeof(line), format, args);
    va_end(args);
    emit(line);
}

bool capturing() { return gCapturing.load(std::memory_order_relaxed) && !gCaptureCut.load(std::memory_order_relaxed); }
long long frameNumber() { return gFrame.load(std::memory_order_relaxed); }

bool shouldLogFirst(Api api, int index) {
    if (gOptions.firstCalls <= 0) return false;
    auto& seen = gFirstSeen[int(api)][index];
    if (seen.load(std::memory_order_relaxed) >= uint32_t(gOptions.firstCalls)) return false;
    return seen.fetch_add(1, std::memory_order_relaxed) < uint32_t(gOptions.firstCalls);
}

void count(Api api, int index) { gInterval[int(api)][index].fetch_add(1, std::memory_order_relaxed); }

void Call::start() {
    const Table& table = tableOf(api_);
    length_ = std::snprintf(line_, sizeof(line_), "%s f%lld t%ld %s(", capturing() ? "call" : "first", frameNumber(),
                            tid(), table.entries[index_].name);
}
void Call::append(const char* format, ...) {
    if (length_ >= int(sizeof(line_)) - 1) return;
    va_list args;
    va_start(args, format);
    const int written = std::vsnprintf(line_ + length_, sizeof(line_) - length_, format, args);
    va_end(args);
    if (written > 0) length_ = std::min<int>(length_ + written, sizeof(line_) - 1);
}
void Call::finish() {
    if (!closed_) append(")");
    emit(line_);
}

void frameEnd(const char* api) {
    if (!enabled() || (gMutePredicate && gMutePredicate()) || tMuteDepth > 0) return;
    const Clock::time_point now = Clock::now();
    bool reportPasses = false;
    {
        std::lock_guard<std::mutex> lock(gFrameMutex);
        if (!gStarted) {
            gStarted = true;
            gIntervalStart = gLastCapture = now;
            emitf("first frame (%s)", api);
        }
        const bool wasCapturing = gCapturing.exchange(false);
        ++gIntervalFrames;
        const double seconds = std::chrono::duration<double>(now - gIntervalStart).count();
        const bool summaryDue = seconds >= gOptions.summarySeconds;
        reportPasses = wasCapturing || summaryDue;
        if (wasCapturing) emitf("=== capture end f%lld (%d lines)", frameNumber(), gCaptureLines.load());
        // The frame's passes go first, while its counters are still the frame's.
        glesFrameEnd(reportPasses);
        vulkanFrameEnd(reportPasses);
        if (summaryDue) {
            summary(seconds, gIntervalFrames);
            gIntervalFrames = 0;
            gIntervalStart = now;
        }
        gFrame.fetch_add(1, std::memory_order_relaxed);
        const bool requested = gCaptureRequested.exchange(false);
        if (requested || (gOptions.captureEverySeconds > 0 &&
                          std::chrono::duration<double>(now - gLastCapture).count() >= gOptions.captureEverySeconds)) {
            gLastCapture = now;
            if (std::strcmp(api, "vulkan") == 0) vulkanMapRequest();
            // A frame is thousands of calls: logcat keeps the first few hundred,
            // and the session log would be full in a minute or two. Whole frames
            // go to a file of their own only.
            if (gFile || gSink) {
                gCaptureLines = 0;
                gCaptureCut = false;
                emitf("=== capture begin f%lld: every call of this frame, in order", frameNumber());
                gCapturing = true;
            }
        }
    }
}

void requestCapture() { gCaptureRequested = true; }

namespace {
// The table entry of a function. An entry point promoted to core is found
// under its KHR name too: the two have the same signature.
std::pair<const Table*, int> entryOf(const char* name) {
    static std::once_flag once;
    static std::unordered_map<std::string, std::pair<const Table*, int>>* names = nullptr;
    std::call_once(once, [] {
        names = new std::unordered_map<std::string, std::pair<const Table*, int>>();
        for (int a = 0; a < kApis; ++a) {
            const Table& table = tableOf(Api(a));
            for (int i = 0; i < table.count; ++i) (*names)[table.entries[i].name] = {&table, i};
        }
    });
    std::string key = name;
    auto found = names->find(key);
    if (found == names->end() && key.size() > 5 && key.compare(0, 2, "vk") == 0 &&
        key.compare(key.size() - 3, 3, "KHR") == 0)
        found = names->find(key.substr(0, key.size() - 3));
    return found == names->end() ? std::pair<const Table*, int>{nullptr, 0} : found->second;
}
bool isWrapper(const Entry& entry, void* function) {
    for (int slot = 0; slot < kSlots; ++slot)
        if (function == entry.at(slot)) return true;
    return false;
}
// Slots are given out by whatever thread looks a function up.
std::mutex gSlotMutex;
}  // namespace

void* engineOriginal(const char* name, void* original) {
    if (!(enabled() || shadersWanted()) || !name || !original) return original;
    const auto [table, index] = entryOf(name);
    if (!table || !wanted(table->entries[index])) return original;
    std::lock_guard<std::mutex> lock(gSlotMutex);
    void*& slot = table->originals[index][0];
    if (slot || isWrapper(table->entries[index], original)) return original;
    slot = original;
    return table->entries[index].wrapper[0];
}

void* route(const char* name, void* resolved) {
    if (!(enabled() || shadersWanted()) || !name || !resolved) return resolved;
    const auto [found, index] = entryOf(name);
    if (!found) return resolved;
    const Table& table = *found;
    const Entry& entry = table.entries[index];
    if (!wanted(entry) || isWrapper(entry, resolved)) return resolved;
    std::lock_guard<std::mutex> lock(gSlotMutex);
    // A hooked export already passes through its wrapper.
    for (int i = 0; i < kExports; ++i)
        if (table.originals[index][kExportSlots[i]] && resolved == table.targets[index][i]) return resolved;
    for (int slot = 1; slot < kSlots; ++slot) {
        if (slot == kExportSlots[1] || !entry.at(slot)) continue;
        void*& original = table.originals[index][slot];
        if (!original) original = resolved;
        if (original == resolved) {
            if (entry.scene) shader_mods::journal::once("hook %s: given to the game when it asked by name", name);
            return entry.at(slot);
        }
    }
    // Another device or context with its own driver function, and every slot
    // taken: this one goes unwrapped.
    if (entry.more && shadersWanted())
        __android_log_print(ANDROID_LOG_WARN, "RenderLog", "%s has one address too many, %p: its shaders are missed",
                            name, resolved);
    if (enabled() && shouldLogFirst(table.api, index))
        emitf("route: %s has another address %p (first %p); not wrapped", name, resolved, table.originals[index][1]);
    return resolved;
}

const char* glFormatName(unsigned format, char* buffer, size_t size) {
    switch (format) {
        case 0x8058:
            return "RGBA8";
        case 0x8051:
            return "RGB8";
        case 0x881A:
            return "RGBA16F";
        case 0x8814:
            return "RGBA32F";
        case 0x8C3A:
            return "R11F_G11F_B10F";
        case 0x8C43:
            return "SRGB8_ALPHA8";
        case 0x8229:
            return "R8";
        case 0x822B:
            return "RG8";
        case 0x822D:
            return "R16F";
        case 0x822F:
            return "RG16F";
        case 0x8D62:
            return "RGB565";
        case 0x8056:
            return "RGBA4";
        case 0x8057:
            return "RGB5_A1";
        case 0x8059:
            return "RGB10_A2";
        case 0x1908:
            return "RGBA";
        case 0x1907:
            return "RGB";
        case 0x1902:
            return "DEPTH_COMPONENT";
        case 0x84F9:
            return "DEPTH_STENCIL";
        case 0x81A5:
            return "DEPTH_COMPONENT16";
        case 0x81A6:
            return "DEPTH_COMPONENT24";
        case 0x8CAC:
            return "DEPTH_COMPONENT32F";
        case 0x88F0:
            return "DEPTH24_STENCIL8";
        case 0x8CAD:
            return "DEPTH32F_STENCIL8";
        case 0x8D48:
            return "STENCIL_INDEX8";
        default:
            std::snprintf(buffer, size, "0x%x", format);
            return buffer;
    }
}

bool glIsDepthFormat(unsigned format) {
    switch (format) {
        case 0x1902:
        case 0x84F9:
        case 0x81A5:
        case 0x81A6:
        case 0x8CAC:
        case 0x88F0:
        case 0x8CAD:
            return true;
        default:
            return false;
    }
}

}  // namespace robian::render_log
