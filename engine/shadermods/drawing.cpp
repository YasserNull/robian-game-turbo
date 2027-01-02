#include "drawing.h"
#include "shadermods.h"
#include "state.h"
#include "../renderlog/driver.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>

namespace robian::shader_mods {
namespace {
void (*gOwnDrawing)(bool) = nullptr;
}
void setOwnDrawing(void (*around)(bool on)) { gOwnDrawing = around; }

Driver::Driver() {
    auto find = [this](auto& function, const char* name) {
        if (render_log::findDriver(function, name)) return;
        complete = false;
        log(ANDROID_LOG_ERROR, "scene: off, the driver has no %s", name);
    };
    find(currentContext, "eglGetCurrentContext");
    find(currentDisplay, "eglGetCurrentDisplay");
    find(queryContext, "eglQueryContext");
    find(getIntegerv, "glGetIntegerv");
    find(getFloatv, "glGetFloatv");
    find(getError, "glGetError");
    find(isEnabled, "glIsEnabled");
    find(enable, "glEnable");
    find(disable, "glDisable");
    find(getProgramiv, "glGetProgramiv");
    find(getActiveUniform, "glGetActiveUniform");
    find(getUniformLocation, "glGetUniformLocation");
    find(getUniformfv, "glGetUniformfv");
    find(uniform1i, "glUniform1i");
    find(uniform2i, "glUniform2i");
    find(uniform1fv, "glUniform1fv");
    find(uniform2fv, "glUniform2fv");
    find(uniform3fv, "glUniform3fv");
    find(uniform4fv, "glUniform4fv");
    find(uniformMatrix4fv, "glUniformMatrix4fv");
    find(activeTexture, "glActiveTexture");
    find(genTextures, "glGenTextures");
    find(deleteTextures, "glDeleteTextures");
    find(bindTexture, "glBindTexture");
    find(bindSampler, "glBindSampler");
    find(texStorage2D, "glTexStorage2D");
    find(bindBuffer, "glBindBuffer");
    find(pixelStorei, "glPixelStorei");
    find(texSubImage2D, "glTexSubImage2D");
    find(texParameteri, "glTexParameteri");
    find(generateMipmap, "glGenerateMipmap");
    find(genFramebuffers, "glGenFramebuffers");
    find(drawBuffers, "glDrawBuffers");
    find(checkFramebufferStatus, "glCheckFramebufferStatus");
    find(deleteFramebuffers, "glDeleteFramebuffers");
    find(bindFramebuffer, "glBindFramebuffer");
    find(framebufferTexture2D, "glFramebufferTexture2D");
    find(blitFramebuffer, "glBlitFramebuffer");
    find(createShader, "glCreateShader");
    find(shaderSource, "glShaderSource");
    find(compileShader, "glCompileShader");
    find(getShaderInfoLog, "glGetShaderInfoLog");
    find(getShaderiv, "glGetShaderiv");
    find(deleteShader, "glDeleteShader");
    find(createProgram, "glCreateProgram");
    find(attachShader, "glAttachShader");
    find(linkProgram, "glLinkProgram");
    find(deleteProgram, "glDeleteProgram");
    find(getProgramInfoLog, "glGetProgramInfoLog");
    find(useProgram, "glUseProgram");
    find(genVertexArrays, "glGenVertexArrays");
    find(bindVertexArray, "glBindVertexArray");
    find(drawArrays, "glDrawArrays");
    find(viewport, "glViewport");
    find(depthFunc, "glDepthFunc");
    find(depthMask, "glDepthMask");
    find(colorMask, "glColorMask");
    find(clearBufferfv, "glClearBufferfv");
    find(polygonOffset, "glPolygonOffset");
}
const Driver& gl() {
    static const Driver* found = new Driver();
    return *found;
}
bool ready() { return gl().complete && gl().currentContext() != EGL_NO_CONTEXT; }
bool version3() {
    EGLint version = 0;
    if (gl().queryContext(gl().currentDisplay(), gl().currentContext(), EGL_CONTEXT_CLIENT_VERSION, &version) &&
        version >= 3)
        return true;
    log(ANDROID_LOG_WARN, "scene: off, the game's context is OpenGL ES %d", version);
    return false;
}

// One can be inside another.
static thread_local int tOwn = 0;
Own::Own() {
    if (!tOwn++ && gOwnDrawing) gOwnDrawing(true);
}
Own::~Own() {
    if (!--tOwn && gOwnDrawing) gOwnDrawing(false);
}

GLint integer(GLenum name) {
    GLint value = 0;
    gl().getIntegerv(name, &value);
    return value;
}
void clearErrors() {
    for (int i = 0; i < 16 && gl().getError() != GL_NO_ERROR; ++i) {}
}

GLuint texture(int unit, GLenum format, GLint width, GLint height, bool mipmaps) {
    GLuint made = 0;
    gl().genTextures(1, &made);
    gl().activeTexture(GLenum(GL_TEXTURE0 + unit));
    gl().bindTexture(GL_TEXTURE_2D, made);
    const int levels = mipmaps ? 1 + int(std::log2(std::max(width, height))) : 1;
    gl().texStorage2D(GL_TEXTURE_2D, levels, format, width, height);
    const GLint between = mipmaps ? GL_LINEAR : GL_NEAREST;
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, mipmaps ? GL_LINEAR_MIPMAP_LINEAR : GL_NEAREST);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, between);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return made;
}

// A first copy of one buffer in each of |formats|. A multisampled one, and any depth, can only go to its own
// format, and nothing tells which that is where the game draws straight to the window.
bool copied(GLint width, GLint height, GLbitfield buffer, bool mipmaps, const std::vector<GLenum>& formats,
            GLenum& format, GLuint& made, int unit) {
    const bool depth = buffer == GL_DEPTH_BUFFER_BIT;
    std::vector<GLenum> order = formats;
    if (format) order.insert(order.begin(), format);
    for (const GLenum tried : order) {
        clearErrors();
        const GLuint texture_ = texture(unit, tried, width, height, mipmaps);
        const bool stencil = tried == GL_DEPTH24_STENCIL8 || tried == GL_DEPTH32F_STENCIL8;
        const GLenum point = !depth    ? GL_COLOR_ATTACHMENT0
                             : stencil ? GL_DEPTH_STENCIL_ATTACHMENT
                                       : GL_DEPTH_ATTACHMENT;
        if (depth) gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_TEXTURE_2D, 0, 0);
        gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, point, GL_TEXTURE_2D, texture_, 0);
        gl().blitFramebuffer(0, 0, width, height, 0, 0, width, height, buffer, GL_NEAREST);
        if (gl().getError() == GL_NO_ERROR) {
            format = tried;
            made = texture_;
            return true;
        }
        gl().deleteTextures(1, &texture_);
    }
    clearErrors();
    return false;
}

const char kWholeVertex[] = R"(#version 300 es
out highp vec2 robian_At;
void main() {
    robian_At = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(robian_At * 2.0 - 1.0, 0.0, 1.0);
}
)";
GLuint programOf(const char* vertex, const char* pixel, void (*refused)(GLuint shader, const std::string& words)) {
    const GLuint program = gl().createProgram();
    const std::pair<GLenum, const char*> sources[] = {{GL_VERTEX_SHADER, vertex}, {GL_FRAGMENT_SHADER, pixel}};
    for (const auto& [type, text] : sources) {
        const GLuint shader = gl().createShader(type);
        gl().shaderSource(shader, 1, &text, nullptr);
        gl().compileShader(shader);
        GLint compiled = 0, length = 0;
        gl().getShaderiv(shader, GL_COMPILE_STATUS, &compiled);
        if (!compiled && refused) {
            gl().getShaderiv(shader, GL_INFO_LOG_LENGTH, &length);
            std::string words(size_t(std::max(length, 1)), '\0');
            gl().getShaderInfoLog(shader, GLsizei(words.size()), nullptr, &words[0]);
            refused(shader, words.c_str());
        }
        gl().attachShader(program, shader);
        gl().deleteShader(shader);
    }
    gl().linkProgram(program);
    GLint status = 0;
    gl().getProgramiv(program, GL_LINK_STATUS, &status);
    if (status) return program;
    if (refused) {
        GLint length = 0;
        gl().getProgramiv(program, GL_INFO_LOG_LENGTH, &length);
        std::string words(size_t(std::max(length, 1)), '\0');
        gl().getProgramInfoLog(program, GLsizei(words.size()), nullptr, &words[0]);
        refused(0, words.c_str());
    }
    gl().deleteProgram(program);
    return 0;
}

}  // namespace robian::shader_mods
