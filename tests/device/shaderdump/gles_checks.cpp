// ShaderDump on the phone's GLES driver. The same calls run on the driver's own functions and
// through the wrappers a game gets, each in a context of its own, and must answer the same.
#define FGTEST_GL_LOADER_IMPL 1
#include "gl_loader.h"
#include "checks.h"
#include "renderlog/renderlog.h"
#include "shaderdump/shaderdump.h"
#include <GLES3/gl32.h>
#include <dlfcn.h>
#include <algorithm>
#include <cstring>

namespace shaderdump_test {
namespace {
namespace egl = fgtest::gl;
using robian::render_log::route;

std::string gGlesLibrary;
void* driverFunction(const char* name) {
    static void* const library = dlopen(gGlesLibrary.c_str(), RTLD_NOW);
    if (void* symbol = library ? dlsym(library, name) : nullptr) return symbol;
    if (!std::strcmp(name, "eglGetCurrentContext")) return reinterpret_cast<void*>(egl::eglGetCurrentContext);
    if (!std::strcmp(name, "eglQueryContext")) return reinterpret_cast<void*>(egl::eglQueryContext);
    return reinterpret_cast<void*>(egl::eglGetProcAddress(name));
}

// The functions of the checks: the driver's own, or what a game's lookup of them returns.
#define SHADERDUMP_GLES(X)                                   \
    X(PFNGLCREATESHADERPROC, glCreateShader)                 \
    X(PFNGLSHADERSOURCEPROC, glShaderSource)                 \
    X(PFNGLCOMPILESHADERPROC, glCompileShader)               \
    X(PFNGLGETSHADERIVPROC, glGetShaderiv)                   \
    X(PFNGLDELETESHADERPROC, glDeleteShader)                 \
    X(PFNGLSHADERBINARYPROC, glShaderBinary)                 \
    X(PFNGLCREATEPROGRAMPROC, glCreateProgram)               \
    X(PFNGLATTACHSHADERPROC, glAttachShader)                 \
    X(PFNGLDETACHSHADERPROC, glDetachShader)                 \
    X(PFNGLLINKPROGRAMPROC, glLinkProgram)                   \
    X(PFNGLGETPROGRAMIVPROC, glGetProgramiv)                 \
    X(PFNGLPROGRAMBINARYPROC, glProgramBinary)               \
    X(PFNGLGETPROGRAMBINARYPROC, glGetProgramBinary)         \
    X(PFNGLCREATESHADERPROGRAMVPROC, glCreateShaderProgramv) \
    X(PFNGLGETINTEGERVPROC, glGetIntegerv)                   \
    X(PFNGLGETERRORPROC, glGetError)                         \
    X(PFNGLENABLEPROC, glEnable)                             \
    X(PFNGLUSEPROGRAMPROC, glUseProgram)                     \
    X(PFNGLGETUNIFORMLOCATIONPROC, glGetUniformLocation)     \
    X(PFNGLUNIFORM4FPROC, glUniform4f)                       \
    X(PFNGLVIEWPORTPROC, glViewport)                         \
    X(PFNGLDRAWARRAYSPROC, glDrawArrays)                     \
    X(PFNGLREADPIXELSPROC, glReadPixels)
struct Gles {
#define SHADERDUMP_MEMBER(type, name) type name##_ = nullptr;
    SHADERDUMP_GLES(SHADERDUMP_MEMBER)
#undef SHADERDUMP_MEMBER
    std::string missing;

    explicit Gles(bool wrapped) {
#define SHADERDUMP_FIND(type, name)                                              \
    {                                                                            \
        void* found = driverFunction(#name);                                     \
        if (!found) missing += " " #name;                                        \
        name##_ = reinterpret_cast<type>(wrapped ? route(#name, found) : found); \
    }
        SHADERDUMP_GLES(SHADERDUMP_FIND)
#undef SHADERDUMP_FIND
    }
};
const Gles& direct() {
    static const Gles functions(false);
    return functions;
}
const Gles& wrapped() {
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
            robian::shader_dump::setDriverLookup(driverFunction);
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

const std::string kVertex =
    "#version 300 es\nvoid main() { vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);"
    " gl_Position = vec4(p * 2.0 - 1.0, 0, 1); }\n";
std::string fragment(const std::string& name) {
    return "#version 300 es\nprecision highp float;\nuniform vec4 " + name +
           ";\nout vec4 color;\nvoid main() { color = " + name + "; }\n";
}

GLuint compiled(const Gles& gl, GLenum type, const std::string& source) {
    const GLuint shader = gl.glCreateShader_(type);
    const char* text = source.c_str();
    gl.glShaderSource_(shader, 1, &text, nullptr);
    gl.glCompileShader_(shader);
    return shader;
}
GLuint linked(const Gles& gl, const std::string& vertex, const std::string& pixel, bool detach = false) {
    const GLuint program = gl.glCreateProgram_();
    const GLuint shaders[] = {compiled(gl, GL_VERTEX_SHADER, vertex), compiled(gl, GL_FRAGMENT_SHADER, pixel)};
    for (const GLuint shader : shaders) gl.glAttachShader_(program, shader);
    gl.glLinkProgram_(program);
    for (const GLuint shader : shaders) {
        if (detach) gl.glDetachShader_(program, shader);
        gl.glDeleteShader_(shader);
    }
    return program;
}
struct Binary {
    std::string bytes;
    GLenum format = 0;
    std::string ending() const {
        char text[24];
        std::snprintf(text, sizeof(text), ".%04x.bin", format);
        return text;
    }
};
Binary binaryOf(const Gles& gl, GLuint program) {
    Binary binary;
    GLint length = 0;
    gl.glGetProgramiv_(program, GL_PROGRAM_BINARY_LENGTH, &length);
    if (length <= 0) return binary;
    binary.bytes.resize(size_t(length));
    GLsizei written = 0;
    gl.glGetProgramBinary_(program, length, &written, &binary.format, &binary.bytes[0]);
    binary.bytes.resize(size_t(written));
    return binary;
}

// Everything a game can see of these calls, errors after each included.
std::vector<std::string> transcript(const Gles& gl, std::string& pixels) {
    std::vector<std::string> seen;
    auto note = [&](const char* what, long long value = 0) {
        seen.push_back(std::string(what) + " " + std::to_string(value) + " error " + std::to_string(gl.glGetError_()));
    };
    auto parameter = [&](auto read, GLuint name, GLenum which) {
        GLint value = -1;
        read(name, which, &value);
        return value;
    };
    // In pieces: one with its length, one up to its NUL.
    const std::string pixel = fragment("tint");
    const GLuint vertex = compiled(gl, GL_VERTEX_SHADER, kVertex);
    note("vertex", vertex);
    const GLuint shader = gl.glCreateShader_(GL_FRAGMENT_SHADER);
    const std::string head = pixel.substr(0, 20) + "not part of it", tail = pixel.substr(20);
    const char* pieces[] = {head.c_str(), tail.c_str()};
    const GLint lengths[] = {20, -1};
    gl.glShaderSource_(shader, 2, pieces, lengths);
    note("fragment", shader);
    gl.glCompileShader_(shader);
    note("compiled", parameter(gl.glGetShaderiv_, shader, GL_COMPILE_STATUS));
    note("source length", parameter(gl.glGetShaderiv_, shader, GL_SHADER_SOURCE_LENGTH));
    const GLuint program = gl.glCreateProgram_();
    gl.glAttachShader_(program, vertex);
    gl.glAttachShader_(program, shader);
    // An error of the game's own, from before the link, is still there after it.
    gl.glEnable_(0xBAD);
    gl.glLinkProgram_(program);
    note("link", program);
    note("linked", parameter(gl.glGetProgramiv_, program, GL_LINK_STATUS));
    // And a link with none leaves none.
    gl.glLinkProgram_(program);
    note("link again");
    note("retrievable", parameter(gl.glGetProgramiv_, program, GL_PROGRAM_BINARY_RETRIEVABLE_HINT));
    const GLint tint = gl.glGetUniformLocation_(program, "tint");
    note("uniform", tint);
    gl.glUseProgram_(program);
    gl.glUniform4f_(tint, 0.25f, 0.5f, 0.75f, 1.f);
    gl.glViewport_(0, 0, 16, 16);
    gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
    pixels.assign(16 * 16 * 4, '\0');
    gl.glReadPixels_(0, 0, 16, 16, GL_RGBA, GL_UNSIGNED_BYTE, &pixels[0]);
    note("drawn");

    const Binary binary = binaryOf(gl, program);
    note("binary format", binary.format);
    note("binary bytes", (long long)binary.bytes.size());
    if (!binary.bytes.empty()) {
        char small[4] = {1, 2, 3, 4};
        GLsizei written = -7;
        GLenum format = 7;
        gl.glGetProgramBinary_(program, 4, &written, &format, small);
        note("binary in too small a buffer", written);
        const GLuint loaded = gl.glCreateProgram_();
        gl.glProgramBinary_(loaded, binary.format, binary.bytes.data(), GLsizei(binary.bytes.size()));
        note("load", loaded);
        note("loaded", parameter(gl.glGetProgramiv_, loaded, GL_LINK_STATUS));
    }
    // What goes wrong must go wrong in the same way.
    const char* text = kVertex.c_str();
    gl.glShaderSource_(9999, 1, &text, nullptr);
    note("source of no shader");
    gl.glShaderSource_(vertex, -1, &text, nullptr);
    note("source with a negative count");
    gl.glShaderSource_(program, 1, &text, nullptr);
    note("source of a program");
    gl.glLinkProgram_(9999);
    note("link of no program");
    gl.glLinkProgram_(vertex);
    note("link of a shader");
    const GLuint empty = gl.glCreateProgram_();
    gl.glAttachShader_(empty, vertex);
    gl.glLinkProgram_(empty);
    note("half a program", parameter(gl.glGetProgramiv_, empty, GL_LINK_STATUS));
    char room[4];
    GLsizei none = 0;
    GLenum noFormat = 0;
    gl.glGetProgramBinary_(empty, sizeof(room), &none, &noFormat, room);
    note("binary of half a program");
    gl.glCreateShader_(0xBAD);
    note("shader of no type");
    gl.glShaderBinary_(1, &vertex, 0xBAD, "bytes", 5);
    note("shader binary of no format");
    gl.glProgramBinary_(9999, binary.format, "bytes", 5);
    note("binary for no program");
    return seen;
}

std::string sameResults() {
    std::string pixels[2];
    std::vector<std::string> seen[2];
    for (const bool through : {false, true}) {
        const Context context(3);
        if (!context.error.empty()) return "skip: " + context.error;
        const Gles& gl = through ? wrapped() : direct();
        if (!gl.missing.empty()) return "missing" + gl.missing;
        seen[through] = transcript(gl, pixels[through]);
    }
    if (direct().glLinkProgram_ == wrapped().glLinkProgram_) return "the functions are not wrapped";
    for (size_t i = 0; i < seen[0].size(); ++i)
        if (seen[0][i] != seen[1][i]) return "\"" + seen[0][i] + "\" became \"" + seen[1][i] + "\"";
    if (pixels[0] != pixels[1]) return "other pixels";
    // It is no test if nothing was drawn.
    return uint8_t(pixels[0][1]) == 128 || uint8_t(pixels[0][1]) == 127 ? "" : "the picture is wrong without the dump";
}

std::string source() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    const std::string whole = fragment("in_pieces"), head = whole.substr(0, 20) + "not part of it";
    // A length, a negative one and none: the last two mean up to the NUL.
    const char* pieces[] = {head.c_str(), whole.c_str() + 20};
    const GLint lengths[] = {20, -1};
    wrapped().glShaderSource_(wrapped().glCreateShader_(GL_FRAGMENT_SHADER), 2, pieces, lengths);
    compiled(wrapped(), GL_VERTEX_SHADER, kVertex);
    robian::shader_dump::flush();
    const std::string answer = expectItem(dumpFolder(), "gles", "source", whole, ".fragment.glsl", "fragment", "-");
    return answer.empty() ? expectItem(dumpFolder(), "gles", "source", kVertex, ".vertex.glsl", "vertex", "-") : answer;
}

// The binary of a program the game never asks for, against the one the driver gives here.
std::string programBinary() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    const std::string pixel = fragment("linked");
    const GLuint program = linked(wrapped(), kVertex, pixel, true);
    const Binary binary = binaryOf(direct(), program);
    if (binary.bytes.empty()) return "skip: this driver gives no program binaries";
    robian::shader_dump::flush();
    // The driver may list the attached shaders in any order.
    const std::string shaders[] = {hashOf(kVertex), hashOf(pixel)};
    const auto lines = indexOf(dumpFolder());
    const Line* line = find(lines, "program_binary", hashOf(binary.bytes));
    if (!line) return "no program binary with these bytes";
    if (line->extra != shaders[0] + "," + shaders[1] && line->extra != shaders[1] + "," + shaders[0])
        return "its shaders are " + line->extra;
    return expectItem(dumpFolder(), "gles", "program_binary", binary.bytes, binary.ending(), "-", line->extra);
}

// What the game loads is kept as it came, one the driver refuses too.
std::string loadedBinary() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    GLint formats = 0;
    direct().glGetIntegerv_(GL_NUM_PROGRAM_BINARY_FORMATS, &formats);
    if (formats <= 0) return "skip: this driver takes no program binaries";
    std::vector<GLint> list(static_cast<size_t>(formats));
    direct().glGetIntegerv_(GL_PROGRAM_BINARY_FORMATS, list.data());
    Binary binary;
    binary.bytes = std::string("not a program\0of this driver", 28);
    binary.format = GLenum(list[0]);
    const GLuint program = wrapped().glCreateProgram_();
    wrapped().glProgramBinary_(program, binary.format, binary.bytes.data(), GLsizei(binary.bytes.size()));
    robian::shader_dump::flush();
    return expectItem(dumpFolder(), "gles", "program_binary", binary.bytes, binary.ending(), "-", "-");
}

std::string separable() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    const std::string head = "#version 310 es\nout gl_PerVertex { vec4 gl_Position; };\n",
                      tail = "void main() { gl_Position = vec4(0); }\n";
    const char* pieces[] = {head.c_str(), tail.c_str()};
    const GLuint program = wrapped().glCreateShaderProgramv_(GL_VERTEX_SHADER, 2, pieces);
    const GLenum error = direct().glGetError_();
    if (!program || error) return "program " + std::to_string(program) + " error " + std::to_string(error);
    robian::shader_dump::flush();
    std::string answer = expectItem(dumpFolder(), "gles", "source", head + tail, ".vertex.glsl", "vertex", "-");
    if (!answer.empty()) return answer;
    // Read by the game: listed with the source it came from.
    const Binary binary = binaryOf(wrapped(), program);
    if (binary.bytes.empty()) return "";
    robian::shader_dump::flush();
    return expectItem(dumpFolder(), "gles", "program_binary", binary.bytes, binary.ending(), "-", hashOf(head + tail));
}

std::string shaderBinary() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    const GLuint shaders[] = {wrapped().glCreateShader_(GL_VERTEX_SHADER),
                              wrapped().glCreateShader_(GL_FRAGMENT_SHADER)};
    const std::string bytes = "two shaders in one binary";
    wrapped().glShaderBinary_(2, shaders, 0x93B0, bytes.data(), GLsizei(bytes.size()));
    robian::shader_dump::flush();
    return expectItem(dumpFolder(), "gles", "shader_binary", bytes, ".93b0.bin", "vertex,fragment", "-");
}

std::string failedLink() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    robian::shader_dump::flush();
    const int before = filesUnder(dumpFolder() + "/gles/program_binary", "");
    const GLuint program = linked(wrapped(), kVertex, "#version 300 es\nthis is no shader\n");
    GLint status = 1;
    direct().glGetProgramiv_(program, GL_LINK_STATUS, &status);
    if (status) return "it linked";
    if (const GLenum error = direct().glGetError_()) return "error " + std::to_string(error);
    robian::shader_dump::flush();
    if (filesUnder(dumpFolder() + "/gles/program_binary", "") != before) return "a binary of a program that is none";
    return expectItem(dumpFolder(), "gles", "source", "#version 300 es\nthis is no shader\n", ".fragment.glsl",
                      "fragment", "-");
}

// The engine's own shaders, compiled inside the game's calls.
std::string muted() {
    const Context context(3);
    if (!context.error.empty()) return "skip: " + context.error;
    const std::string pixel = fragment("engines_own");
    {
        const robian::render_log::Mute mute;
        linked(wrapped(), kVertex, pixel);
    }
    robian::shader_dump::flush();
    return find(indexOf(dumpFolder()), "source", hashOf(pixel)) ? "the engine's own shader is dumped" : "";
}

// Two contexts that share nothing use the same names for other shaders.
std::string twoContexts() {
    const Context first(3), second(3);
    if (!first.error.empty() || !second.error.empty()) return "skip: " + first.error + second.error;
    const Gles& gl = wrapped();
    const std::string pixels[] = {fragment("of_first"), fragment("of_second")};
    GLuint programs[2] = {};
    const Context* contexts[] = {&first, &second};
    GLuint shaders[2][2];
    for (int i = 0; i < 2; ++i) {
        contexts[i]->current();
        shaders[i][0] = compiled(gl, GL_VERTEX_SHADER, kVertex);
        shaders[i][1] = compiled(gl, GL_FRAGMENT_SHADER, pixels[i]);
        programs[i] = gl.glCreateProgram_();
        for (const GLuint shader : shaders[i]) gl.glAttachShader_(programs[i], shader);
    }
    if (shaders[0][1] != shaders[1][1]) return "skip: this driver's contexts use different names";
    for (int i = 0; i < 2; ++i) {
        contexts[i]->current();
        gl.glLinkProgram_(programs[i]);
        const Binary binary = binaryOf(direct(), programs[i]);
        if (binary.bytes.empty()) return "skip: this driver gives no program binaries";
        robian::shader_dump::flush();
        const auto lines = indexOf(dumpFolder());
        const Line* line = find(lines, "program_binary", hashOf(binary.bytes));
        if (!line) return "no program binary with these bytes";
        if (line->extra.find(hashOf(pixels[i])) == std::string::npos)
            return "the program of context " + std::to_string(i) + " is listed with " + line->extra;
    }
    return "";
}

std::string gles2() {
    const Context context(2);
    if (!context.error.empty()) return "skip: " + context.error;
    const Gles& gl = wrapped();
    const std::string vertex = "attribute vec4 p; void main() { gl_Position = p; }\n",
                      pixel = "precision mediump float; uniform vec4 gles2; void main() { gl_FragColor = gles2; }\n";
    const GLuint program = linked(gl, vertex, pixel);
    if (const GLenum error = direct().glGetError_()) return "error " + std::to_string(error);
    robian::shader_dump::flush();
    std::string answer = expectItem(dumpFolder(), "gles", "source", pixel, ".fragment.glsl", "fragment", "-");
    if (!answer.empty()) return answer;
    const auto getString = reinterpret_cast<PFNGLGETSTRINGPROC>(driverFunction("glGetString"));
    const char* extensions = reinterpret_cast<const char*>(getString(GL_EXTENSIONS));
    if (!extensions || !std::strstr(extensions, "GL_OES_get_program_binary")) return "";
    GLint length = 0, status = 0;
    direct().glGetProgramiv_(program, GL_LINK_STATUS, &status);
    direct().glGetProgramiv_(program, GL_PROGRAM_BINARY_LENGTH, &length);
    if (!status) return "the program does not link";
    if (length <= 0) return "";
    for (const Line& line : indexOf(dumpFolder()))
        if (line.kind == "program_binary" && line.extra.find(hashOf(pixel)) != std::string::npos) return "";
    return "no program binary";
}

// Both on at once: RenderLog's log must not cost the dump anything, nor the other way round.
std::string withRenderLog() {
    robian::render_log::Options options;
    options.enabled = true;
    options.captureEverySeconds = 0;
    robian::render_log::configure(options);
    std::string pixels;
    std::vector<std::string> plain, logged;
    std::string error;
    {
        const Context context(3);
        error = context.error;
        if (error.empty()) plain = transcript(direct(), pixels);
    }
    {
        const Context context(3);
        if (error.empty()) logged = transcript(Gles(true), pixels);
    }
    const std::string pixel = fragment("while_logging");
    {
        const Context context(3);
        if (error.empty()) linked(Gles(true), kVertex, pixel);
    }
    robian::render_log::configure({});
    if (!error.empty()) return "skip: " + error;
    if (plain != logged) return "other results";
    robian::shader_dump::flush();
    return expectItem(dumpFolder(), "gles", "source", pixel, ".fragment.glsl", "fragment", "-");
}
}  // namespace

std::vector<Check> glesChecks() {
    return {{"gles.same_results", sameResults},     {"gles.source", source},
            {"gles.program_binary", programBinary}, {"gles.loaded_binary", loadedBinary},
            {"gles.separable_program", separable},  {"gles.shader_binary", shaderBinary},
            {"gles.failed_link", failedLink},       {"gles.engine_calls", muted},
            {"gles.two_contexts", twoContexts},     {"gles.version_2", gles2},
            {"gles.with_render_log", withRenderLog}};
}
}  // namespace shaderdump_test
