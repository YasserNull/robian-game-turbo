#pragma once
// What ShaderMods draws with in a game's context: the driver's functions, and putting the game's state back.
#include "../renderlog/renderlog.h"
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#undef GL_GLES_PROTOTYPES
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl32.h>
#include <string>
#include <vector>

namespace robian::shader_mods {

// By name, as in gles.cpp.
struct Driver {
    EGLContext(EGLAPIENTRY* currentContext)() = nullptr;
    EGLDisplay(EGLAPIENTRY* currentDisplay)() = nullptr;
    EGLBoolean(EGLAPIENTRY* queryContext)(EGLDisplay, EGLContext, EGLint, EGLint*) = nullptr;
    PFNGLGETINTEGERVPROC getIntegerv = nullptr;
    PFNGLGETFLOATVPROC getFloatv = nullptr;
    PFNGLGETERRORPROC getError = nullptr;
    PFNGLISENABLEDPROC isEnabled = nullptr;
    PFNGLENABLEPROC enable = nullptr;
    PFNGLDISABLEPROC disable = nullptr;
    PFNGLGETPROGRAMIVPROC getProgramiv = nullptr;
    PFNGLGETACTIVEUNIFORMPROC getActiveUniform = nullptr;
    PFNGLGETUNIFORMLOCATIONPROC getUniformLocation = nullptr;
    PFNGLGETUNIFORMFVPROC getUniformfv = nullptr;
    PFNGLUNIFORM1IPROC uniform1i = nullptr;
    PFNGLUNIFORM2IPROC uniform2i = nullptr;
    PFNGLUNIFORM1FVPROC uniform1fv = nullptr;
    PFNGLUNIFORM2FVPROC uniform2fv = nullptr;
    PFNGLUNIFORM3FVPROC uniform3fv = nullptr;
    PFNGLUNIFORM4FVPROC uniform4fv = nullptr;
    PFNGLUNIFORMMATRIX4FVPROC uniformMatrix4fv = nullptr;
    PFNGLACTIVETEXTUREPROC activeTexture = nullptr;
    PFNGLGENTEXTURESPROC genTextures = nullptr;
    PFNGLDELETETEXTURESPROC deleteTextures = nullptr;
    PFNGLBINDTEXTUREPROC bindTexture = nullptr;
    PFNGLBINDSAMPLERPROC bindSampler = nullptr;
    PFNGLTEXSTORAGE2DPROC texStorage2D = nullptr;
    PFNGLBINDBUFFERPROC bindBuffer = nullptr;
    PFNGLPIXELSTOREIPROC pixelStorei = nullptr;
    PFNGLTEXSUBIMAGE2DPROC texSubImage2D = nullptr;
    PFNGLTEXPARAMETERIPROC texParameteri = nullptr;
    PFNGLGENERATEMIPMAPPROC generateMipmap = nullptr;
    PFNGLGENFRAMEBUFFERSPROC genFramebuffers = nullptr;
    PFNGLDRAWBUFFERSPROC drawBuffers = nullptr;
    PFNGLCHECKFRAMEBUFFERSTATUSPROC checkFramebufferStatus = nullptr;
    PFNGLDELETEFRAMEBUFFERSPROC deleteFramebuffers = nullptr;
    PFNGLBINDFRAMEBUFFERPROC bindFramebuffer = nullptr;
    PFNGLFRAMEBUFFERTEXTURE2DPROC framebufferTexture2D = nullptr;
    PFNGLBLITFRAMEBUFFERPROC blitFramebuffer = nullptr;
    PFNGLCREATESHADERPROC createShader = nullptr;
    PFNGLSHADERSOURCEPROC shaderSource = nullptr;
    PFNGLCOMPILESHADERPROC compileShader = nullptr;
    PFNGLGETSHADERINFOLOGPROC getShaderInfoLog = nullptr;
    PFNGLGETSHADERIVPROC getShaderiv = nullptr;
    PFNGLDELETESHADERPROC deleteShader = nullptr;
    PFNGLCREATEPROGRAMPROC createProgram = nullptr;
    PFNGLATTACHSHADERPROC attachShader = nullptr;
    PFNGLLINKPROGRAMPROC linkProgram = nullptr;
    PFNGLDELETEPROGRAMPROC deleteProgram = nullptr;
    PFNGLGETPROGRAMINFOLOGPROC getProgramInfoLog = nullptr;
    PFNGLUSEPROGRAMPROC useProgram = nullptr;
    PFNGLGENVERTEXARRAYSPROC genVertexArrays = nullptr;
    PFNGLBINDVERTEXARRAYPROC bindVertexArray = nullptr;
    PFNGLDRAWARRAYSPROC drawArrays = nullptr;
    PFNGLVIEWPORTPROC viewport = nullptr;
    PFNGLDEPTHFUNCPROC depthFunc = nullptr;
    PFNGLDEPTHMASKPROC depthMask = nullptr;
    PFNGLCOLORMASKPROC colorMask = nullptr;
    PFNGLCLEARBUFFERFVPROC clearBufferfv = nullptr;
    PFNGLPOLYGONOFFSETPROC polygonOffset = nullptr;
    bool complete = true;

    Driver();
};
const Driver& gl();
// Whether this thread has a context to ask.
bool ready();
// Whether that context is of OpenGL ES 3.
bool version3();

// Engine calls that are not the game's, for everything that watches or changes the game's.
class Own {
public:
    Own();
    ~Own();
    Own(const Own&) = delete;
    Own& operator=(const Own&) = delete;

private:
    render_log::Mute mute_;
};
// Turns |what| off or on for as long as it lives.
class Switched {
public:
    Switched(GLenum what, bool on) : what_(what), was_(gl().isEnabled(what)), on_(on) {
        if (was_ != on_) set(on_);
    }
    ~Switched() {
        if (was_ != on_) set(was_);
    }
    Switched(const Switched&) = delete;
    Switched& operator=(const Switched&) = delete;

private:
    void set(bool on) { on ? gl().enable(what_) : gl().disable(what_); }
    GLenum what_;
    bool was_, on_;
};

GLint integer(GLenum name);
void clearErrors();
// A new texture, left bound to |unit|.
GLuint texture(int unit, GLenum format, GLint width, GLint height, bool mipmaps);
// A first copy of one buffer of the framebuffer that is read, in the first of |formats| the driver takes, |format|
// before them all.
bool copied(GLint width, GLint height, GLbitfield buffer, bool mipmaps, const std::vector<GLenum>& formats,
            GLenum& format, GLuint& made, int unit);
// 0 when the driver refuses it. |refused| gets its words, with shader 0 for those about the whole.
GLuint programOf(const char* vertex, const char* pixel,
                 void (*refused)(GLuint shader, const std::string& words) = nullptr);
// The whole picture, as 3 vertices without a buffer.
extern const char kWholeVertex[];

}  // namespace robian::shader_mods
