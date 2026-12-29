// RenderLog for EGL: the generated wrappers, frame ends at the swap, and the
// contexts the game creates and makes current.
#include "internal.h"
#include <EGL/egl.h>
#include <EGL/eglext.h>

namespace robian::render_log {
namespace egl {
namespace {
constexpr Api kApi = Api::Egl;
}
#include "generated/egl_observers.inc"
namespace {
void* gOriginals[512][kSlots];
void* gTargets[512][kExports];
void* original(int index, int slot) { return gOriginals[index][slot]; }
#include "generated/egl_calls.inc"
static_assert(kCount <= kMaxPerApi, "raise kMaxPerApi");

void attributes(const char* what, const EGLint* list) {
    char line[512];
    int length = std::snprintf(line, sizeof(line), "%s", what);
    for (int i = 0; list && list[i] != EGL_NONE && i < 64 && length < int(sizeof(line)) - 32; i += 2)
        length += std::snprintf(line + length, sizeof(line) - length, " 0x%x=%d", unsigned(list[i]), list[i + 1]);
    emit(line);
}
}  // namespace

void before_eglSwapBuffers(EGLDisplay, EGLSurface) { frameEnd("egl"); }
void before_eglSwapBuffersWithDamageKHR(EGLDisplay, EGLSurface, const EGLint*, EGLint) { frameEnd("egl"); }
void before_eglSwapBuffersWithDamageEXT(EGLDisplay, EGLSurface, const EGLint*, EGLint) { frameEnd("egl"); }
void after_eglCreateContext(EGLContext result, EGLDisplay, EGLConfig config, EGLContext share, const EGLint* list) {
    char what[160];
    std::snprintf(what, sizeof(what), "egl context %p config %p share %p attributes", result, config, share);
    attributes(what, list);
}
void after_eglMakeCurrent(EGLBoolean result, EGLDisplay, EGLSurface draw, EGLSurface read, EGLContext context) {
    // Some games switch contexts every frame: the first 20, then in captures.
    static std::atomic<int> logged{0};
    if (!capturing() && logged.fetch_add(1) >= 20) return;
    emitf("egl make current -> %u: context %p draw %p read %p", result, context, draw, read);
}
}  // namespace egl

const Table& eglTable() {
    static const Table table{Api::Egl, "egl", egl::kEntries, egl::kCount, egl::gOriginals, egl::gTargets};
    return table;
}

}  // namespace robian::render_log
