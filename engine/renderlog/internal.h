#pragma once
// Shared by the RenderLog sources and the generated wrappers. Not for the rest
// of the engine: use renderlog.h.
#include "renderlog.h"
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <type_traits>

namespace robian::render_log {

enum class Api : int { Gles = 0, Egl = 1, Vulkan = 2 };
constexpr int kApis = 3;
constexpr int kMaxPerApi = 512;

// The addresses one function can be wrapped at. RenderLog's own functions have the first two; those
// that carry shaders have all, because a dump that misses an address misses the shaders sent there.
//   0  behind a hook on the library's export
//   1  returned by a proc-address lookup
//   2  behind a hook on libGLESv3's export, where that is another address than libGLESv2's
//   3+ more addresses from lookups (vkGetInstanceProcAddr and vkGetDeviceProcAddr give two, a
//      second driver its own)
constexpr int kSlots = 6;
constexpr int kExports = 2;
constexpr int kExportSlots[kExports] = {0, 2};

struct Entry {
    const char* name;
    void* wrapper[2];
    // The wrappers of slots 2 and up, for a function that carries shaders: ShaderDump and ShaderMods
    // work in its calls, so it is wrapped whether RenderLog logs or not. Null for the others.
    void* const* more = nullptr;

    // One ShaderMods needs only for the last frame (shadermods/scene.h): called all the time.
    bool scene = false;

    void* at(int slot) const { return slot < 2 ? wrapper[slot] : more ? more[slot - 2] : nullptr; }
};

struct Table {
    Api api;
    const char* label;
    const Entry* entries;
    int count;
    void* (*originals)[kSlots];  // per entry and slot: what the wrapper calls, a hook's trampoline or a driver pointer
    void* (*targets)[kExports];  // per entry: the exports hooked, or null
};
const Table& glesTable();
const Table& eglTable();
const Table& vulkanTable();

// Printed in hex: enums, bit fields, Vulkan flags.
struct Hex {
    unsigned long long value;
};
// A C string (null prints as null), cut at 120 characters.
struct Str {
    const char* value;
};

// Lines go to logcat, the file and the test sink. Capture lines count against
// the capture budget; others always go out.
void emit(const char* line);
void emitf(const char* format, ...) __attribute__((format(printf, 1, 2)));
bool capturing();
long long frameNumber();
bool shouldLogFirst(Api api, int index);
void count(Api api, int index);
// Calls the engine or Android's UI makes, not the game.
bool ownCall();
bool threadMuted();
// Whether ShaderDump takes this thread's calls.
bool dumping();
// Whether ShaderMods may change this thread's calls of |api|.
bool modding(Api api);
// Whether ShaderDump or ShaderMods runs, which need the functions that carry shaders.
bool shadersWanted();
// Whether a function is to be wrapped: every one while RenderLog is on, those that carry shaders while
// they are wanted.
bool wanted(const Entry& entry);

// One wrapped call. Counts it, decides whether its arguments are logged, and
// writes its line when it goes out of scope (after the real call, so the
// return value is on it).
class Call {
public:
    Call(Api api, int index) : api_(api), index_(index) {
        active_ = !threadMuted();
        if (!active_) return;
        count(api, index);
        logging_ = capturing() || shouldLogFirst(api, index);
        if (logging_) start();
    }
    ~Call() {
        if (logging_) finish();
    }
    Call(const Call&) = delete;
    Call& operator=(const Call&) = delete;
    bool active() const { return active_; }
    bool logging() const { return logging_; }

    template <class T>
    void arg(const char* name, const T& value) {
        separator();
        append("%s=", name);
        value_(value);
    }
    template <class T>
    void ret(const T& value) {
        append(") -> ");
        closed_ = true;
        value_(value);
    }

private:
    void start();
    void finish();
    void separator() { append(arguments_++ ? ", " : ""); }
    void append(const char* format, ...) __attribute__((format(printf, 2, 3)));

    void value_(const Hex& v) { append("0x%llx", v.value); }
    void value_(const Str& v) {
        if (v.value)
            append("\"%.120s\"", v.value);
        else
            append("null");
    }
    template <class T>
    void value_(const T& v) {
        if constexpr (std::is_pointer_v<T>) {
            if constexpr (std::is_function_v<std::remove_pointer_t<T>>)
                append("%p", reinterpret_cast<const void*>(v));
            else
                append("%p", static_cast<const void*>(v));
        } else if constexpr (std::is_enum_v<T>) {
            append("%lld", static_cast<long long>(v));
        } else if constexpr (std::is_floating_point_v<T>) {
            append("%g", static_cast<double>(v));
        } else if constexpr (std::is_integral_v<T> && std::is_signed_v<T>) {
            append("%lld", static_cast<long long>(v));
        } else if constexpr (std::is_integral_v<T>) {
            append("%llu", static_cast<unsigned long long>(v));
        } else {
            append("?");
        }
    }

    Api api_;
    int index_;
    bool active_ = false;
    bool logging_ = false;
    int arguments_ = 0;
    bool closed_ = false;
    int length_ = 0;
    char line_[768];
};

// Observers that call the driver go through these, never through the
// exported names (the Magisk build turns those into macros).
inline void* anyOriginal(const Table& table, int index) {
    for (int slot = 0; slot < kSlots; ++slot)
        if (void* original = table.originals[index][slot]) return original;
    return nullptr;
}

// Short names for formats and attachments in the log.
const char* glFormatName(unsigned format, char* buffer, size_t size);
bool glIsDepthFormat(unsigned format);

}  // namespace robian::render_log
