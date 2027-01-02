#pragma once
// A GLES context, and the driver's functions as they are or through the wrappers a game's lookup of them gets.
// Shared by the ShaderDump and ShaderMods suites. One file of each defines FGTEST_GL_LOADER_IMPL before it.
#include "gl_loader.h"
#include "renderlog/driver.h"
#include "renderlog/renderlog.h"
#include <GLES3/gl32.h>
#include <dlfcn.h>
#include <cstring>
#include <string>

namespace gles_test {
namespace egl = fgtest::gl;

inline std::string gGlesLibrary;
inline void* driverFunction(const char* name) {
    static void* const library = dlopen(gGlesLibrary.c_str(), RTLD_NOW);
    if (void* symbol = library ? dlsym(library, name) : nullptr) return symbol;
    if (!std::strcmp(name, "eglGetCurrentContext")) return reinterpret_cast<void*>(egl::eglGetCurrentContext);
    if (!std::strcmp(name, "eglQueryContext")) return reinterpret_cast<void*>(egl::eglQueryContext);
    return reinterpret_cast<void*>(egl::eglGetProcAddress(name));
}

// The functions of the checks: the driver's own, or what a game's lookup of them returns.
#define GLES_TEST_GLES(X)                                                        \
    X(PFNGLCREATESHADERPROC, glCreateShader)                                     \
    X(PFNGLSHADERSOURCEPROC, glShaderSource)                                     \
    X(PFNGLCOMPILESHADERPROC, glCompileShader)                                   \
    X(PFNGLGETSHADERIVPROC, glGetShaderiv)                                       \
    X(PFNGLDELETESHADERPROC, glDeleteShader)                                     \
    X(PFNGLSHADERBINARYPROC, glShaderBinary)                                     \
    X(PFNGLCREATEPROGRAMPROC, glCreateProgram)                                   \
    X(PFNGLATTACHSHADERPROC, glAttachShader)                                     \
    X(PFNGLDETACHSHADERPROC, glDetachShader)                                     \
    X(PFNGLLINKPROGRAMPROC, glLinkProgram)                                       \
    X(PFNGLGETPROGRAMIVPROC, glGetProgramiv)                                     \
    X(PFNGLPROGRAMBINARYPROC, glProgramBinary)                                   \
    X(PFNGLGETPROGRAMBINARYPROC, glGetProgramBinary)                             \
    X(PFNGLCREATESHADERPROGRAMVPROC, glCreateShaderProgramv)                     \
    X(PFNGLGETINTEGERVPROC, glGetIntegerv)                                       \
    X(PFNGLGETERRORPROC, glGetError)                                             \
    X(PFNGLENABLEPROC, glEnable)                                                 \
    X(PFNGLUSEPROGRAMPROC, glUseProgram)                                         \
    X(PFNGLGETUNIFORMLOCATIONPROC, glGetUniformLocation)                         \
    X(PFNGLUNIFORM4FPROC, glUniform4f)                                           \
    X(PFNGLVIEWPORTPROC, glViewport)                                             \
    X(PFNGLDRAWARRAYSPROC, glDrawArrays)                                         \
    X(PFNGLREADPIXELSPROC, glReadPixels)                                         \
    X(PFNGLGENPROGRAMPIPELINESPROC, glGenProgramPipelines)                       \
    X(PFNGLBINDPROGRAMPIPELINEPROC, glBindProgramPipeline)                       \
    X(PFNGLUSEPROGRAMSTAGESPROC, glUseProgramStages)                             \
    X(PFNGLGETSHADERSOURCEPROC, glGetShaderSource)                               \
    X(PFNGLDELETEPROGRAMPROC, glDeleteProgram)                                   \
    X(PFNGLUNIFORM1FPROC, glUniform1f)                                           \
    X(PFNGLUNIFORM4FVPROC, glUniform4fv)                                         \
    X(PFNGLCLEARPROC, glClear)                                                   \
    X(PFNGLCLEARCOLORPROC, glClearColor)                                         \
    X(PFNGLDISABLEPROC, glDisable)                                               \
    X(PFNGLISENABLEDPROC, glIsEnabled)                                           \
    X(PFNGLSCISSORPROC, glScissor)                                               \
    X(PFNGLDEPTHFUNCPROC, glDepthFunc)                                           \
    X(PFNGLACTIVETEXTUREPROC, glActiveTexture)                                   \
    X(PFNGLBINDFRAMEBUFFERPROC, glBindFramebuffer)                               \
    X(PFNGLGENFRAMEBUFFERSPROC, glGenFramebuffers)                               \
    X(PFNGLGENRENDERBUFFERSPROC, glGenRenderbuffers)                             \
    X(PFNGLBINDRENDERBUFFERPROC, glBindRenderbuffer)                             \
    X(PFNGLRENDERBUFFERSTORAGEMULTISAMPLEPROC, glRenderbufferStorageMultisample) \
    X(PFNGLFRAMEBUFFERRENDERBUFFERPROC, glFramebufferRenderbuffer)               \
    X(PFNGLBLITFRAMEBUFFERPROC, glBlitFramebuffer)                               \
    X(PFNGLDELETEFRAMEBUFFERSPROC, glDeleteFramebuffers)                         \
    X(PFNGLDELETERENDERBUFFERSPROC, glDeleteRenderbuffers)
struct Gles {
#define GLES_TEST_MEMBER(type, name) type name##_ = nullptr;
    GLES_TEST_GLES(GLES_TEST_MEMBER)
#undef GLES_TEST_MEMBER
    std::string missing;

    explicit Gles(bool wrapped) {
#define GLES_TEST_FIND(type, name)                                                                   \
    {                                                                                                \
        void* found = driverFunction(#name);                                                         \
        if (!found) missing += " " #name;                                                            \
        name##_ = reinterpret_cast<type>(wrapped ? robian::render_log::route(#name, found) : found); \
    }
        GLES_TEST_GLES(GLES_TEST_FIND)
#undef GLES_TEST_FIND
    }
};
inline const Gles& direct() {
    static const Gles functions(false);
    return functions;
}
inline const Gles& wrapped() {
    static const Gles functions(true);
    return functions;
}

// A context of this version on this thread, gone with the object. |error| says why there is none.
class Context {
public:
    explicit Context(int version) {
        static std::string failure;
        static const bool loaded = [] {
            egl::Libraries libraries;
            if (!egl::load(libraries, failure)) return false;
            gGlesLibrary = libraries.gles;
            robian::render_log::setDriverLookup(driverFunction);
            return true;
        }();
        if (!loaded) {
            error = failure;
            return;
        }
        display_ = egl::eglGetDisplay(EGL_DEFAULT_DISPLAY);
        EGLConfig config = nullptr;
        EGLint count = 0;
        const EGLint attributes[] = {EGL_RENDERABLE_TYPE,
                                     EGL_OPENGL_ES3_BIT_KHR,
                                     EGL_SURFACE_TYPE,
                                     EGL_PBUFFER_BIT,
                                     EGL_RED_SIZE,
                                     8,
                                     EGL_GREEN_SIZE,
                                     8,
                                     EGL_BLUE_SIZE,
                                     8,
                                     EGL_ALPHA_SIZE,
                                     8,
                                     EGL_NONE};
        const EGLint size[] = {EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE};
        const EGLint wanted[] = {EGL_CONTEXT_CLIENT_VERSION, version, EGL_NONE};
        if (!egl::eglInitialize(display_, nullptr, nullptr) || !egl::eglBindAPI(EGL_OPENGL_ES_API) ||
            !egl::eglChooseConfig(display_, attributes, &config, 1, &count) || !count) {
            error = "no EGL display or config";
            return;
        }
        context_ = egl::eglCreateContext(display_, config, EGL_NO_CONTEXT, wanted);
        surface_ = egl::eglCreatePbufferSurface(display_, config, size);
        if (!current()) error = "no GLES " + std::to_string(version) + " context";
    }
    ~Context() {
        if (!display_) return;
        egl::eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (context_) egl::eglDestroyContext(display_, context_);
        if (surface_) egl::eglDestroySurface(display_, surface_);
    }
    bool current() const { return context_ && egl::eglMakeCurrent(display_, surface_, surface_, context_); }

    std::string error;

private:
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
};

}  // namespace gles_test
