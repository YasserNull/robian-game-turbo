// ShaderMods on the phone's GLES driver: each check draws with the game's shaders, through the wrappers a
// game's lookup of the functions gets, and reads the colour back.
#define FGTEST_GL_LOADER_IMPL 1
#include "../shaderdump/gles_test.h"
#include "checks.h"
#include "shaderdump/shaderdump.h"
#include "shadermods/journal.h"
#include "shadermods/shadermods.h"
#include <cmath>
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <set>
#include <thread>

namespace shadermods_test {
namespace {
using gles_test::Context;
using gles_test::direct;
using gles_test::Gles;
using gles_test::wrapped;

const std::string kVertex =
    "#version 300 es\nvoid main() { vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);"
    " gl_Position = vec4(p * 2.0 - 1.0, 0, 1); }\n";
// The game's: all of one colour, each with a name of its own for the mods to know it by.
std::string game(const std::string& name, const std::string& color = "0, 0, 0") {
    return "#version 300 es\nprecision highp float;\nout vec4 color;\nvoid main() { /* " + name + " */ color = vec4(" +
           color + ", 1); }\n";
}
// A mod's: |body| writes the colour.
std::string modded(const std::string& body, const std::string& declared = "") {
    return "#version 300 es\nprecision highp float;\n" + declared + "out vec4 color;\nvoid main() { " + body + " }\n";
}

std::string text(int r, int g, int b) { return std::to_string(r) + "," + std::to_string(g) + "," + std::to_string(b); }
GLuint compiled(const Gles& gl, GLenum type, const std::string& source) {
    const GLuint shader = gl.glCreateShader_(type);
    // As games do: in pieces, one with its length and one up to its NUL.
    const char* parts[] = {source.c_str(), source.c_str() + 5};
    const GLint lengths[] = {5, -1};
    gl.glShaderSource_(shader, 2, parts, lengths);
    gl.glCompileShader_(shader);
    return shader;
}
bool good(const Gles& gl, GLuint shader) {
    GLint status = 0;
    gl.glGetShaderiv_(shader, GL_COMPILE_STATUS, &status);
    return status != 0;
}
bool linkedWell(const Gles& gl, GLuint program) {
    GLint status = 0;
    gl.glGetProgramiv_(program, GL_LINK_STATUS, &status);
    return status != 0;
}
GLuint linked(const Gles& gl, const std::string& vertex, const std::string& pixel) {
    const GLuint program = gl.glCreateProgram_();
    const GLuint shaders[] = {compiled(gl, GL_VERTEX_SHADER, vertex), compiled(gl, GL_FRAGMENT_SHADER, pixel)};
    for (const GLuint shader : shaders) gl.glAttachShader_(program, shader);
    gl.glLinkProgram_(program);
    for (const GLuint shader : shaders) gl.glDeleteShader_(shader);
    return program;
}
// The colour the current program draws, and any GL error left.
std::string drawn(const Gles& gl) {
    gl.glViewport_(0, 0, 16, 16);
    gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
    uint8_t pixel[4] = {};
    gl.glReadPixels_(8, 8, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
    const GLenum error = gl.glGetError_();
    return text(pixel[0], pixel[1], pixel[2]) + (error ? " error " + std::to_string(error) : "");
}
std::string drawnBy(const Gles& gl, GLuint program) {
    gl.glUseProgram_(program);
    return drawn(gl);
}
// 128 may come out as 127: compared with some room.
std::string expect(const std::string& got, int r, int g, int b) {
    int red = -9, green = -9, blue = -9, end = 0;
    std::sscanf(got.c_str(), "%d,%d,%d%n", &red, &green, &blue, &end);
    if (size_t(end) == got.size() && std::abs(red - r) < 3 && std::abs(green - g) < 3 && std::abs(blue - b) < 3)
        return "";
    return "drew " + got + ", not " + text(r, g, b);
}

template <class Run>
std::function<std::string()> inContext(Run run, int version = 3) {
    return [run, version]() -> std::string {
        const Context context(version);
        if (!context.error.empty()) return "skip: " + context.error;
        if (!wrapped().missing.empty()) return "skip: the driver has no" + wrapped().missing;
        return run(wrapped());
    };
}

const std::string kReplaced = game("replaced"), kPatched = game("patched", "0.5, 0.0, 0.0"), kUniform = game("uniform"),
                  kSecond = game("second uniform"), kMacro = game("macro"),
                  kBadCompile = game("bad compile", "0, 0, 1"), kBadLink = game("bad link", "0, 0, 1"),
                  kSeparable = game("separable"), kBadSeparable = game("bad separable", "0, 0, 1"),
                  kUntouched = game("untouched", "0, 1, 1"), kTypes = game("types"), kScene = game("scene"),
                  kInterface = game("interface", "1, 1, 1"), kSun = game("sun"), kSky = game("sky"), kDay = game("day"),
                  kReader = game("reader"), kWorld = game("world"), kRoof = game("roof"), kGround = game("ground");
// A game's own, with a camera.
const std::string kPlaced =
    "#version 300 es\nuniform vec4 camera[4];\nuniform vec4 sun;\nuniform vec4 plane;\nout highp vec3 at;\nout highp vec4 light;\n"
    "void main() { vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2) * 2.0 - 1.0;"
    " at = plane.w > 0.5 ? vec3(p.x * plane.x, plane.y + p.y * plane.x, plane.z) : vec3(p.x * 500.0, plane.y, p.y * 500.0);"
    " light = sun; gl_Position = camera[0] * at.x + camera[1] * at.y + camera[2] * at.z + camera[3]; }\n";

// A level square, seen from above: |square| is its middle and half its width.
const std::string kLevel =
    "#version 300 es\nuniform vec4 camera[4];\nuniform vec4 square;\nuniform vec4 sun;\nout highp vec3 at;\n"
    "out highp vec4 light;\nvoid main() { vec2 p = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.0 - 1.0;"
    " at = vec3(square.x + p.x * square.w, square.y, square.z + p.y * square.w); light = sun;"
    " gl_Position = camera[0] * at.x + camera[1] * at.y + camera[2] * at.z + camera[3]; }\n";

std::string replaces(const Gles& gl) {
    if (const std::string wrong = expect(drawnBy(gl, linked(gl, kVertex, kReplaced)), 0, 255, 0); !wrong.empty())
        return wrong;
    if (const std::string wrong = expect(drawnBy(gl, linked(gl, kVertex, kPatched)), 128, 255, 0); !wrong.empty())
        return "patched: " + wrong;
    // The dump keeps what the game gave.
    robian::shader_dump::flush();
    for (const std::string* source : {&kReplaced, &kPatched})
        if (readFile(dumpFolder() + "/gles/source/" + hashOf(*source) + ".fragment.glsl") != *source)
            return "the dump has not the game's own shader";
    return "";
}

std::string leavesOthersAlone(const Gles& gl) {
    const GLuint shader = compiled(gl, GL_FRAGMENT_SHADER, kUntouched);
    std::string source(kUntouched.size() + 100, '\0');
    GLsizei length = 0;
    gl.glGetShaderSource_(shader, GLsizei(source.size()), &length, &source[0]);
    source.resize(size_t(length));
    if (source != kUntouched) return "the driver has another text: " + source;
    // A shader of the game's own that does not compile is the game's to deal with.
    const GLuint broken = compiled(gl, GL_FRAGMENT_SHADER, "#version 300 es\nthis is none");
    if (good(gl, broken)) return "a broken shader compiled";
    // Calls that are wrong answer with the driver's error, and nothing else.
    const char* some = "void main() {}";
    gl.glShaderSource_(0, 1, &some, nullptr);
    const GLenum first = gl.glGetError_();
    gl.glShaderSource_(shader, -1, &some, nullptr);
    const GLenum second = gl.glGetError_();
    gl.glCompileShader_(123456);
    const GLenum third = gl.glGetError_();
    gl.glLinkProgram_(123456);
    const GLenum fourth = gl.glGetError_();
    const Gles& own = direct();
    own.glShaderSource_(0, 1, &some, nullptr);
    if (own.glGetError_() != first) return "another error for shader 0";
    own.glShaderSource_(shader, -1, &some, nullptr);
    if (own.glGetError_() != second) return "another error for a count of -1";
    own.glCompileShader_(123456);
    if (own.glGetError_() != third) return "another error for a shader there is not";
    own.glLinkProgram_(123456);
    if (own.glGetError_() != fourth) return "another error for a program there is not";
    return expect(drawnBy(gl, linked(gl, kVertex, kUntouched)), 0, 255, 255);
}

// Values change while the game draws with another program, or with none.
std::string uniforms(const Gles& gl) {
    namespace mods = robian::shader_mods;
    mods::applyValues(kStartValues);
    const GLuint program = linked(gl, kVertex, kUniform), second = linked(gl, kVertex, kSecond),
                 other = linked(gl, kVertex, kUntouched);
    GLint current = -1;
    gl.glGetIntegerv_(GL_CURRENT_PROGRAM, &current);
    if (current != 0) return "a program is left in use after the link";
    if (std::string wrong = expect(drawnBy(gl, program), 64, 0, 0); !wrong.empty()) return "at the start: " + wrong;
    if (std::string wrong = expect(drawnBy(gl, second), 64, 0, 255); !wrong.empty()) return "a second: " + wrong;
    gl.glUseProgram_(other);
    mods::applyValues("uni/level 1;uni/tint 00ff00");
    if (std::string wrong = expect(drawnBy(gl, program), 64, 0, 0); !wrong.empty())
        return "before the frame's end: " + wrong;
    gl.glUseProgram_(other);
    mods::frame();
    gl.glGetIntegerv_(GL_CURRENT_PROGRAM, &current);
    if (GLuint(current) != other) return "another program is in use after the frame";
    if (std::string wrong = expect(drawn(gl), 0, 255, 255); !wrong.empty()) return "the game's program: " + wrong;
    if (std::string wrong = expect(drawnBy(gl, program), 255, 0, 0); !wrong.empty()) return "changed: " + wrong;
    if (std::string wrong = expect(drawnBy(gl, second), 255, 255, 0); !wrong.empty())
        return "a second one changed: " + wrong;
    // The program in use is deleted: it must live until the game uses another one.
    gl.glUseProgram_(other);
    gl.glDeleteProgram_(other);
    mods::applyValues("uni/level 0.5");
    mods::frame();
    if (std::string wrong = expect(drawn(gl), 0, 255, 255); !wrong.empty()) return "a deleted program: " + wrong;
    gl.glUseProgram_(0);
    mods::frame();
    if (std::string wrong = expect(drawnBy(gl, program), 128, 0, 0); !wrong.empty())
        return "after the deleted program: " + wrong;
    // A program linked later, and one linked again, have the values of now.
    if (std::string wrong = expect(drawnBy(gl, linked(gl, kVertex, kUniform)), 128, 0, 0); !wrong.empty())
        return "linked later: " + wrong;
    gl.glLinkProgram_(program);
    if (std::string wrong = expect(drawnBy(gl, program), 128, 0, 0); !wrong.empty()) return "linked again: " + wrong;
    gl.glDeleteProgram_(program);
    mods::applyValues("uni/level 0");
    mods::frame();
    return gl.glGetError_() ? "an error is left" : "";
}

std::string uniformTypes(const Gles& gl) {
    robian::shader_mods::applyValues(kStartValues);
    const GLuint program = linked(gl, kVertex, kTypes);
    if (std::string wrong = expect(drawnBy(gl, program), 255, 128, 51); !wrong.empty()) return wrong;
    if (!logged("cannot be a uniform of type")) return "no line about a uniform of a type no setting has";
    return "";
}

std::string macros(const Gles& gl) {
    // Chosen at the start: a change while the game runs waits for the next one.
    robian::shader_mods::applyValues("macro/bright false");
    const std::string wrong = expect(drawnBy(gl, linked(gl, kVertex, kMacro)), 255, 0, 128);
    robian::shader_mods::applyValues(kStartValues);
    return wrong;
}

std::string givesBackUncompiled(const Gles& gl) {
    const GLuint shader = compiled(gl, GL_FRAGMENT_SHADER, kBadCompile);
    if (!good(gl, shader)) return "the game sees the mod's shader fail";
    if (std::string wrong = expect(drawnBy(gl, linked(gl, kVertex, kBadCompile)), 0, 0, 255); !wrong.empty())
        return wrong;
    if (!logged("refuses the changed shader")) return "no line about the refused shader";
    if (!logged("patches/bad.glsl:7:     color = vec4(nothing, 1);")) return "no line that says where the mistake is";
    if (logged("refuses the changed shader") != 1) return "the refused shader is tried again";
    return "";
}
std::string givesBackUnlinked(const Gles& gl) {
    const GLuint program = linked(gl, kVertex, kBadLink);
    if (!linkedWell(gl, program)) return "the game sees the mod's program fail";
    if (std::string wrong = expect(drawnBy(gl, program), 0, 0, 255); !wrong.empty()) return wrong;
    return logged("does not link with the changed shaders") ? "" : "no line about the refused program";
}

std::string separable(const Gles& gl) {
    const auto draw = [&](const std::string& pixel) -> std::string {
        const char* parts[] = {pixel.c_str()};
        const GLuint program = gl.glCreateShaderProgramv_(GL_FRAGMENT_SHADER, 1, parts);
        const char* vertex = kVertex.c_str();
        const GLuint first = gl.glCreateShaderProgramv_(GL_VERTEX_SHADER, 1, &vertex);
        if (!linkedWell(gl, program) || !linkedWell(gl, first)) return "a program that is not linked";
        GLuint pipeline = 0;
        gl.glGenProgramPipelines_(1, &pipeline);
        gl.glUseProgramStages_(pipeline, GL_VERTEX_SHADER_BIT, first);
        gl.glUseProgramStages_(pipeline, GL_FRAGMENT_SHADER_BIT, program);
        gl.glUseProgram_(0);
        gl.glBindProgramPipeline_(pipeline);
        return drawn(gl);
    };
    if (std::string wrong = expect(draw(kSeparable), 0, 255, 0); !wrong.empty()) return wrong;
    if (std::string wrong = expect(draw(kBadSeparable), 0, 0, 255); !wrong.empty()) return "refused: " + wrong;
    return "";
}

std::string binaries(const Gles& gl) {
    const Gles& own = direct();
    GLint formats = 0;
    own.glGetIntegerv_(GL_NUM_PROGRAM_BINARY_FORMATS, &formats);
    if (!formats) return "skip: the driver keeps no programs";
    const GLuint program = linked(gl, kVertex, kUntouched);
    GLint length = 0;
    gl.glGetProgramiv_(program, GL_PROGRAM_BINARY_LENGTH, &length);
    if (length <= 0) return "skip: the driver has no binary of it";
    std::string binary(size_t(length), '\0'), given(size_t(length), 'x');
    GLenum format = 0, noFormat = 1;
    GLsizei written = 0, given_ = 1;
    own.glGetProgramBinary_(program, length, &written, &format, &binary[0]);
    gl.glGetProgramBinary_(program, length, &given_, &noFormat, &given[0]);
    if (own.glGetError_()) return "an error of reading it";
    if (given_ || noFormat || given != std::string(size_t(length), '\0')) return "the game gets a binary";
    const GLuint kept = gl.glCreateProgram_();
    gl.glProgramBinary_(kept, format, binary.data(), written);
    if (linkedWell(gl, kept)) return "a program of an earlier start is used";
    if (const GLenum error = gl.glGetError_()) return "loading it leaves error " + std::to_string(error);
    // Not even seen by the driver, which would refuse this format with an error.
    gl.glProgramBinary_(kept, 0xDEAD, binary.data(), written);
    if (own.glGetError_()) return "the driver is given the program";
    return "";
}

// A loading thread with a context of its own links, the drawing one has the values set.
std::string otherContexts(const Gles& gl) {
    namespace mods = robian::shader_mods;
    mods::applyValues(kStartValues);
    const GLuint here = linked(gl, kVertex, kUniform);
    std::string there;
    std::thread([&] {
        const Context context(3);
        if (!context.error.empty()) return void(there = context.error);
        const GLuint program = linked(gl, kVertex, kUniform);
        mods::applyValues("uni/level 1");
        mods::frame();
        there = expect(drawnBy(gl, program), 255, 0, 0);
    }).join();
    if (!there.empty()) return "in the other: " + there;
    mods::frame();
    return expect(drawnBy(gl, here), 255, 0, 0);
}

std::string gles2(const Gles& gl) {
    robian::shader_mods::applyValues(kStartValues);
    const std::string vertex = "attribute vec4 at;\nvoid main() { gl_Position = at; gl_PointSize = 40.0; }\n",
                      pixel = "precision mediump float;\nvoid main() { gl_FragColor = vec4(0.0); } // of GLES 2\n";
    const GLuint program = linked(gl, vertex, pixel);
    if (!linkedWell(gl, program)) return "not linked";
    gl.glUseProgram_(program);
    gl.glViewport_(0, 0, 16, 16);
    gl.glDrawArrays_(GL_POINTS, 0, 1);
    robian::shader_mods::applyValues("uni/level 1");
    gl.glUseProgram_(0);
    robian::shader_mods::frame();
    gl.glUseProgram_(program);
    gl.glDrawArrays_(GL_POINTS, 0, 1);
    uint8_t color[4] = {};
    gl.glReadPixels_(8, 8, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, color);
    const GLenum error = gl.glGetError_();
    return expect(text(color[0], color[1], color[2]) + (error ? " error " + std::to_string(error) : ""), 255, 255, 0);
}

// A framebuffer of the size that is worth taking a picture of.
struct Target {
    const Gles& gl;
    GLuint framebuffer = 0, buffers[2] = {};
    Target(const Gles& functions, int width, int height, GLenum depth, int samples) : gl(functions) {
        gl.glGenFramebuffers_(1, &framebuffer);
        gl.glGenRenderbuffers_(2, buffers);
        gl.glBindFramebuffer_(GL_FRAMEBUFFER, framebuffer);
        const GLenum formats[] = {GL_RGBA8, depth};
        const GLenum points[] = {GL_COLOR_ATTACHMENT0, GLenum(depth == GL_DEPTH24_STENCIL8 ? GL_DEPTH_STENCIL_ATTACHMENT
                                                                                           : GL_DEPTH_ATTACHMENT)};
        for (int i = 0; i < 2; ++i) {
            gl.glBindRenderbuffer_(GL_RENDERBUFFER, buffers[i]);
            gl.glRenderbufferStorageMultisample_(GL_RENDERBUFFER, samples, formats[i], width, height);
            gl.glFramebufferRenderbuffer_(GL_FRAMEBUFFER, points[i], GL_RENDERBUFFER, buffers[i]);
        }
    }
    ~Target() {
        gl.glBindFramebuffer_(GL_FRAMEBUFFER, 0);
        gl.glDeleteFramebuffers_(1, &framebuffer);
        gl.glDeleteRenderbuffers_(2, buffers);
    }
};

// The shader draws the last picture's red plus a quarter, the last value of a uniform in green, and the last
// depth in blue. The end of the scene is the interface's shader, a clear or another framebuffer.
std::string lastFrame(const Gles& gl) {
    const GLuint scene = linked(gl, kPlaced, kScene), interface_ = linked(gl, kVertex, kInterface);
    if (!linkedWell(gl, scene) || !linkedWell(gl, interface_)) return "a program does not link";
    struct Case {
        const char* name;
        GLenum depth;
        int samples, end;
    };
    const Case cases[] = {{"16 bits", GL_DEPTH_COMPONENT16, 0, 0},
                          {"24 bits and stencil, cleared", GL_DEPTH24_STENCIL8, 0, 1},
                          {"24 bits, multisampled", GL_DEPTH_COMPONENT24, 4, 0},
                          {"32 bits, another framebuffer", GL_DEPTH_COMPONENT32F, 0, 2},
                          {"16 bits, swapped", GL_DEPTH_COMPONENT16, 0, 3}};
    // Everything the engine touches, set to what it does not use itself.
    gl.glEnable_(GL_SCISSOR_TEST);
    gl.glActiveTexture_(GL_TEXTURE3);
    int number = 0;
    for (const Case& one : cases) {
        const std::string named = std::string(one.name) + ": ";
        const int size = 64 + 16 * number;
        ++number;
        const Target target(gl, size, size, one.depth, one.samples);
        const Target other(gl, size, size, GL_DEPTH_COMPONENT16, 0);
        const Target seen(gl, size, size, GL_DEPTH_COMPONENT16, 0);
        gl.glViewport_(0, 0, size, size);
        for (int frame = 0; frame < 4; ++frame) {
            gl.glBindFramebuffer_(GL_FRAMEBUFFER, target.framebuffer);
            gl.glScissor_(0, 0, size, size);
            gl.glEnable_(GL_DEPTH_TEST);
            gl.glDepthFunc_(GL_ALWAYS);
            gl.glClearColor_(0, 0, 0, 1);
            gl.glClear_(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            gl.glUseProgram_(scene);
            // Every point at half of the depth, and a value to see again in the next frame
            const float camera[16] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0.2f * float(frame), 0, 0, 1};
            gl.glUniform4fv_(gl.glGetUniformLocation_(scene, "camera"), 4, camera);
            gl.glUniform4f_(gl.glGetUniformLocation_(scene, "plane"), 3, 0, 0, 1);
            gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
            gl.glScissor_(1, 2, 5, 6);
            if (one.end == 0) {
                gl.glUseProgram_(interface_);
                gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
            } else if (one.end == 1) {
                gl.glClear_(GL_DEPTH_BUFFER_BIT);
            } else if (one.end == 2) {
                robian::shader_mods::bindingFramebuffer(GL_FRAMEBUFFER, other.framebuffer);
                gl.glBindFramebuffer_(GL_FRAMEBUFFER, other.framebuffer);
            }
            GLint box[4], active = 0, draws = 0, reads = 0, function = 0;
            const GLuint bound = one.end == 2 ? other.framebuffer : target.framebuffer;
            robian::shader_mods::frame();
            gl.glGetIntegerv_(GL_SCISSOR_BOX, box);
            gl.glGetIntegerv_(GL_ACTIVE_TEXTURE, &active);
            gl.glGetIntegerv_(GL_DRAW_FRAMEBUFFER_BINDING, &draws);
            gl.glGetIntegerv_(GL_READ_FRAMEBUFFER_BINDING, &reads);
            gl.glGetIntegerv_(GL_DEPTH_FUNC, &function);
            if (box[2] != 5 || active != GL_TEXTURE3 || GLuint(draws) != bound || GLuint(reads) != bound ||
                function != GL_ALWAYS || !gl.glIsEnabled_(GL_SCISSOR_TEST) || !gl.glIsEnabled_(GL_DEPTH_TEST))
                return named + "the game's state is not as it was";
            if (const GLenum error = gl.glGetError_()) return named + "error " + std::to_string(error);
        }
        // The 4th frame had 3 quarters from before, and 0.6 for the uniform.
        gl.glBindFramebuffer_(GL_FRAMEBUFFER, seen.framebuffer);
        gl.glScissor_(0, 0, size, size);
        gl.glUseProgram_(scene);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        uint8_t pixel[4] = {};
        gl.glReadPixels_(size / 2, size / 2, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        if (const std::string wrong = expect(text(pixel[0], pixel[1], pixel[2]), 255, 153, 128); !wrong.empty())
            return named + wrong;
        robian::shader_mods::frame();
    }
    gl.glDisable_(GL_SCISSOR_TEST);
    gl.glDisable_(GL_DEPTH_TEST);
    gl.glDepthFunc_(GL_LESS);
    // After frames without the scene there is no last picture.
    for (int i = 0; i < 4; ++i) robian::shader_mods::frame();
    const Target target(gl, 64, 64, GL_DEPTH_COMPONENT16, 0);
    gl.glUseProgram_(interface_);
    gl.glViewport_(0, 0, 64, 64);
    gl.glUseProgram_(scene);
    gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
    uint8_t pixel[4] = {};
    gl.glReadPixels_(32, 32, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
    return expect(text(pixel[0], pixel[1], pixel[2]), 64, 0, 0);
}

// A wall 20 metres high across the view, and the ground. The sun is low behind the wall: the ground in front of
// it is in its shadow, also once the camera looks the other way.
std::string sunMap(const Gles& gl) {
    const GLuint scene = linked(gl, kPlaced, kSun), sky = linked(gl, kPlaced, kSky),
                 interface_ = linked(gl, kVertex, kInterface);
    if (!linkedWell(gl, scene) || !linkedWell(gl, sky) || !linkedWell(gl, interface_)) return "a program does not link";
    const Target target(gl, 128, 128, GL_DEPTH_COMPONENT24, 0);
    gl.glEnable_(GL_DEPTH_TEST);
    gl.glViewport_(0, 0, 128, 128);
    int presents = 0;
    const auto frame = [&](float x, float facing, float light) {
        gl.glClearColor_(0, 0, 0, 1);
        gl.glClear_(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        gl.glUseProgram_(scene);
        // At (x, 2, 0), looking along -z (facing 1) or +z (-1); 0.1 to 500 metres
        const float a = -500.1f / 499.9f, b = -100.f / 499.9f;
        const float camera[16] = {facing, 0, 0, 0, 0, 1, 0, 0, 0, 0, a * facing, -facing, -x * facing, -2, b, 0};
        gl.glUniform4fv_(gl.glGetUniformLocation_(scene, "camera"), 4, camera);
        gl.glUniform4f_(gl.glGetUniformLocation_(scene, "sun"), 0, 0.6f * std::fabs(light), -0.8f * light, 0);
        const GLint plane = gl.glGetUniformLocation_(scene, "plane");
        gl.glUniform4f_(plane, 0, 0, 0, 0);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        gl.glUniform4f_(plane, 40, 0, -30, 1);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        uint8_t pixel[4] = {};
        gl.glReadPixels_(64, 40, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        // Another one that knows less draws last, as a sky does.
        gl.glUseProgram_(sky);
        gl.glUniform4fv_(gl.glGetUniformLocation_(sky, "camera"), 4, camera);
        gl.glUseProgram_(interface_);
        // A present that turns in the interface, with the same shader: its own camera, flat or not, and no world.
        gl.glClear_(GL_DEPTH_BUFFER_BIT);
        gl.glUseProgram_(scene);
        const float flat[16] = {0.01f, 0, 0, 0, 0, 0.01f, 0, 0, 0, 0, -0.01f, 0, 0, 0, 0, 1};
        const float near[16] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, a, -1, -900, -900, b, 0};
        gl.glUniform4fv_(gl.glGetUniformLocation_(scene, "camera"), 4, ++presents % 2 ? flat : near);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        robian::shader_mods::frame();
        const GLenum error = gl.glGetError_();
        return text(pixel[0], pixel[1], pixel[2]) + (error ? " error " + std::to_string(error) : "");
    };
    const std::pair<const char*, std::array<float, 3>> steps[] = {{"in front of the wall", {0, 1, 1}},
                                                                  {"after some way", {35, 1, 1}},
                                                                  {"looking away", {35, -1, 1}},
                                                                  {"driving along it", {-20, -1, 1}}};
    for (const auto& [name, step] : steps) {
        std::string got;
        for (int i = 0; i < 12; ++i) got = frame(step[0], step[1], step[2]);
        if (const std::string wrong = expect(got, 255, 0, 0); !wrong.empty()) return std::string(name) + ": " + wrong;
    }
    // The sun goes round to the other side of a wall the camera has not seen since, and back.
    for (const float light : {-1.f, 1.f}) {
        std::string got;
        for (int i = 0; i < 12; ++i) got = frame(-20, -1, light);
        if (const std::string wrong = expect(got, light > 0 ? 255 : 0, light > 0 ? 0 : 255, 0); !wrong.empty())
            return (light > 0 ? "the sun back: " : "the sun on this side: ") + wrong;
    }
    // Far from the wall, and by night
    for (const auto& [x, light] : {std::pair<float, float>{400, 1}, {0, 0}}) {
        std::string got;
        for (int i = 0; i < 12; ++i) got = frame(x, -1, light);
        if (const std::string wrong = expect(got, 0, x > 0 ? 255 : 0, x > 0 ? 0 : 255); !wrong.empty())
            return (x > 0 ? "far away: " : "at night: ") + wrong;
    }
    gl.glDisable_(GL_DEPTH_TEST);
    return "";
}

uint32_t pixelAt(const Gles& gl, int x, int y) {
    uint8_t p[4] = {};
    gl.glReadPixels_(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, p);
    return uint32_t(p[0]) << 24 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 8 | p[3];
}
std::string expectAt(const Gles& gl, int x, int y, int r, int g, int b) {
    const uint32_t p = pixelAt(gl, x, y);
    const std::string wrong = expect(text(p >> 24, p >> 16 & 255, p >> 8 & 255), r, g, b);
    return wrong.empty() ? "" : "at " + std::to_string(x) + "," + std::to_string(y) + " " + wrong;
}

// A roof over a floor, seen from 20 metres up: its shadow lies beside it, away from the sun, in the same frame.
std::string shadows(const Gles& gl) {
    const GLuint roof = linked(gl, kLevel, kRoof), ground = linked(gl, kLevel, kGround),
                 interface_ = linked(gl, kVertex, kInterface);
    if (!linkedWell(gl, roof) || !linkedWell(gl, ground) || !linkedWell(gl, interface_))
        return "a program does not link";
    const Target target(gl, 64, 64, GL_DEPTH_COMPONENT24, 0);
    gl.glEnable_(GL_DEPTH_TEST);
    gl.glViewport_(0, 0, 64, 64);
    // Looking down, -z up in the picture; 0.1 to 100 metres
    const float a = -100.1f / 99.9f, b = -20.f / 99.9f;
    const float camera[16] = {1, 0, 0, 0, 0, 0, a, -1, 0, -1, 0, 0, 0, 0, -20 * a + b, 20};
    const auto draw = [&](GLuint program, float x, float y, float half) {
        gl.glUseProgram_(program);
        gl.glUniform4fv_(gl.glGetUniformLocation_(program, "camera"), 4, camera);
        gl.glUniform4f_(gl.glGetUniformLocation_(program, "square"), x, y, 0, half);
        gl.glUniform4f_(gl.glGetUniformLocation_(program, "sun"), 0.5f, 0.866f, 0, 0);
        gl.glDrawArrays_(GL_TRIANGLE_STRIP, 0, 4);
    };
    for (int i = 0; i < 8; ++i) {
        const float x = i < 5 ? 0.f : 6.f;
        gl.glClearColor_(0, 0, 0, 1);
        gl.glClear_(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        draw(roof, x, 5, 2);
        // Again without its matrix being set anew: it has to be the camera's still.
        gl.glUniform4f_(gl.glGetUniformLocation_(roof, "square"), 0, 5, -10, 1);
        gl.glDrawArrays_(GL_TRIANGLE_STRIP, 0, 4);
        draw(ground, 0, 0, 30);
        const std::string frame = "frame " + std::to_string(i) + ": ";
        if (i >= 2) {
            const int left = i < 5 ? 0 : 255;
            if (const std::string wrong = expectAt(gl, 26, 32, left, left, left); !wrong.empty())
                return frame + "left of the roof: " + wrong;
            if (const std::string wrong = expectAt(gl, 38, 32, 255 - left, 255 - left, 255 - left); !wrong.empty())
                return frame + "right of the roof: " + wrong;
            if (const std::string wrong = expectAt(gl, 32, 53, 255, 0, 0); !wrong.empty())
                return frame + "the second square: " + wrong;
        }
        gl.glUseProgram_(interface_);
        gl.glClear_(GL_DEPTH_BUFFER_BIT);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        if (const GLenum error = gl.glGetError_()) return frame + "error " + std::to_string(error);
        robian::shader_mods::frame();
    }
    for (int i = 0; i < 40; ++i) robian::shader_mods::frame();
    gl.glDisable_(GL_DEPTH_TEST);
    return "";
}

// What the details log says of the frames above: enough to tell why a shadow is not there.
std::string detailsLog(const Gles& gl) {
    if (const std::string wrong = shadows(gl); !wrong.empty()) return wrong;
    robian::shader_mods::journal::summary();
    const std::string log = readFile(dumpFolder() + ".log");
    for (const char* line :
         {"---- a game starts", "mods turned on:", "the driver: ", "shader gles ", ": left alone", ": changed by ",
          "casts shadows", "scene: a picture of 64x64", "drawn into the map of the shadows",
          "of programs that cast shadows", "shaders of its stage"})
        if (log.find(line) == std::string::npos) return std::string("no line with ") + line;
    // Draws were cast, and it says why the interface's are not.
    const size_t at = log.rfind("of programs that cast shadows, ");
    if (std::atol(log.c_str() + at + std::strlen("of programs that cast shadows, ")) < 1)
        return "it counts no draw in the map of the shadows";
    return "";
}

// Passes over the whole frame, in a game none of whose shaders is changed.
std::string framePasses(const Gles& gl) {
    namespace mods = robian::shader_mods;
    if (!mods::wantsFrame()) return "no mod wants the frame";
    const GLuint own = linked(gl, kVertex, game("under the passes", "0.2, 0.4, 0.6"));
    const Target target(gl, 64, 32, GL_DEPTH_COMPONENT16, 0);
    gl.glEnable_(GL_DEPTH_TEST);
    gl.glDepthFunc_(GL_NEVER);
    gl.glEnable_(GL_BLEND);
    gl.glEnable_(GL_SCISSOR_TEST);
    gl.glScissor_(3, 3, 4, 4);
    gl.glActiveTexture_(GL_TEXTURE5);
    const auto frame = [&] {
        gl.glDisable_(GL_SCISSOR_TEST);
        gl.glDisable_(GL_DEPTH_TEST);
        gl.glDisable_(GL_BLEND);
        gl.glViewport_(0, 0, 64, 32);
        gl.glUseProgram_(own);
        gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
        gl.glEnable_(GL_SCISSOR_TEST);
        gl.glEnable_(GL_DEPTH_TEST);
        gl.glEnable_(GL_BLEND);
        gl.glViewport_(1, 2, 3, 4);
        mods::frame();
        mods::finish(target.framebuffer, 64, 32);
    };
    // Off by its setting: the picture is the game's.
    mods::applyValues(std::string(kStartValues) + ";passes/on false");
    frame();
    if (const std::string wrong = expectAt(gl, 5, 5, 51, 102, 153); !wrong.empty()) return "off: " + wrong;
    mods::applyValues(std::string(kStartValues) + ";passes/on true");
    // The second of two that change the picture swaps red and blue, after the first took the green out. Bottom left
    // is the red of the mod's texture.
    for (int i = 1; i <= 3; ++i) {
        frame();
        if (const GLenum error = gl.glGetError_()) return "error " + std::to_string(error);
        std::string wrong = expectAt(gl, 48, 24, 153, 0, 51);
        if (wrong.empty()) wrong = expectAt(gl, 8, 8, 255, 0, 0);
        if (wrong.empty()) wrong = expectAt(gl, 8, 24, 0, 255, 0);
        // What is kept: one more each frame, of 10
        if (wrong.empty()) wrong = expectAt(gl, 40, 4, 25.5 * i, 25.5 * (i - 1), 255);
        if (!wrong.empty()) return "frame " + std::to_string(i) + ": " + wrong;
    }
    GLint box[4], view[4], active = 0, program = 0, bound = 0, depth = 0;
    gl.glGetIntegerv_(GL_SCISSOR_BOX, box);
    gl.glGetIntegerv_(GL_VIEWPORT, view);
    gl.glGetIntegerv_(GL_ACTIVE_TEXTURE, &active);
    gl.glGetIntegerv_(GL_CURRENT_PROGRAM, &program);
    gl.glGetIntegerv_(GL_DRAW_FRAMEBUFFER_BINDING, &bound);
    gl.glGetIntegerv_(GL_DEPTH_FUNC, &depth);
    if (box[0] != 3 || view[0] != 1 || view[3] != 4 || active != GL_TEXTURE5 || GLuint(program) != own ||
        GLuint(bound) != target.framebuffer || depth != GL_NEVER || !gl.glIsEnabled_(GL_BLEND) ||
        !gl.glIsEnabled_(GL_SCISSOR_TEST) || !gl.glIsEnabled_(GL_DEPTH_TEST))
        return "the game's state is not as it was";
    // A setting of a pass follows while the game runs, and what was kept goes after a rest.
    mods::applyValues(std::string(kStartValues) + ";passes/on true;passes/bright 0.5");
    for (int i = 0; i < 6; ++i) mods::frame();
    frame();
    std::string wrong = expectAt(gl, 48, 24, 76, 0, 25);
    if (wrong.empty()) wrong = expectAt(gl, 40, 4, 25, 0, 255);
    if (!wrong.empty()) return "after a rest: " + wrong;
    if (!logged("passes/40-broken.glsl; it is left out")) return "no line about the broken pass";
    if (!logged("is passes/40-broken.glsl:3")) return "no line about where it is broken";
    // A shader of the game can use a texture and a pass's picture too.
    gl.glDisable_(GL_SCISSOR_TEST);
    gl.glDisable_(GL_DEPTH_TEST);
    gl.glDisable_(GL_BLEND);
    const GLuint reader = linked(gl, kVertex, kReader);
    if (!linkedWell(gl, reader)) return "the reader does not link";
    if (wrong = expect(drawnBy(gl, reader), 0, 255, 25); !wrong.empty()) return "in the game's shader: " + wrong;
    mods::frame();
    if (wrong = expect(drawnBy(gl, reader), 0, 255, 25); !wrong.empty()) return "a frame later: " + wrong;
    gl.glDepthFunc_(GL_LESS);
    mods::applyValues(kStartValues);
    return "";
}

// A pass between the world and the interface, on a framebuffer with samples, with the camera of the game.
std::string worldPasses(const Gles& gl) {
    namespace mods = robian::shader_mods;
    mods::applyValues(std::string(kStartValues) + ";passes/world true");
    const GLuint world = linked(gl, kPlaced, kWorld), interface_ = linked(gl, kVertex, kInterface);
    if (!linkedWell(gl, world)) return "the world does not link";
    for (const int samples : {0, 4}) {
        const std::string named = std::to_string(samples) + " samples: ";
        const Target target(gl, 64, 64, GL_DEPTH_COMPONENT24, samples);
        const Target seen(gl, 64, 64, GL_DEPTH_COMPONENT24, 0);
        for (int i = 0; i < 6; ++i) {
            gl.glBindFramebuffer_(GL_FRAMEBUFFER, target.framebuffer);
            gl.glViewport_(0, 0, 64, 64);
            gl.glEnable_(GL_DEPTH_TEST);
            gl.glClearColor_(0, 0, 0, 1);
            gl.glClear_(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            gl.glUseProgram_(world);
            // 100 metres up and i along x, looking down -z
            const float a = -500.1f / 499.9f, b = -100.f / 499.9f;
            const float camera[16] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, a, -1, -float(i), -100, b, 0};
            gl.glUniform4fv_(gl.glGetUniformLocation_(world, "camera"), 4, camera);
            gl.glUniform4f_(gl.glGetUniformLocation_(world, "plane"), 40, 100, -30, 1);
            gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
            gl.glUseProgram_(interface_);
            gl.glViewport_(0, 0, 16, 16);
            gl.glDrawArrays_(GL_TRIANGLES, 0, 3);
            gl.glViewport_(0, 0, 64, 64);
            gl.glBindFramebuffer_(GL_READ_FRAMEBUFFER, target.framebuffer);
            gl.glBindFramebuffer_(GL_DRAW_FRAMEBUFFER, seen.framebuffer);
            gl.glBlitFramebuffer_(0, 0, 64, 64, 0, 0, 64, 64, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            gl.glBindFramebuffer_(GL_FRAMEBUFFER, seen.framebuffer);
            // The place of the camera, where a point is in the world, and how far the camera went
            std::string wrong = expectAt(gl, 48, 40, 51 + 5 * i, 255, i ? 255 : 0);
            if (wrong.empty()) wrong = expectAt(gl, 4, 4, 255, 255, 255);
            if (wrong.empty())
                if (const GLenum error = gl.glGetError_()) wrong = "error " + std::to_string(error);
            if (!wrong.empty()) return named + "frame " + std::to_string(i) + ": " + wrong;
            mods::frame();
        }
        for (int i = 0; i < 40; ++i) mods::frame();
    }
    gl.glDisable_(GL_DEPTH_TEST);
    mods::applyValues(kStartValues);
    return "";
}

// The clock of a mod's day: set by its setting, going on with the frames, standing at 0 minutes.
std::string day(const Gles& gl) {
    const GLuint program = linked(gl, kVertex, kDay);
    if (!linkedWell(gl, program)) return "does not link";
    const auto at = [&](const std::string& values, int frames) {
        robian::shader_mods::applyValues(std::string(kStartValues) + values);
        std::string got;
        for (int i = 0; i < frames; ++i) {
            robian::shader_mods::frame();
            got = drawnBy(gl, program);
        }
        return got;
    };
    // Red: the height of the sun from -1 to 1, green: that of what shines, blue: the hour of 24
    if (const std::string wrong = expect(at(";scene/hour 12", 2), 240, 240, 128); !wrong.empty())
        return "noon: " + wrong;
    if (const std::string wrong = expect(at(";scene/hour 0", 2), 15, 240, 0); !wrong.empty())
        return "midnight: " + wrong;
    if (const std::string wrong = expect(at(";scene/hour 18", 2), 128, 128, 191); !wrong.empty())
        return "evening: " + wrong;
    // A day of 0.6 seconds: in 0.3 of them noon turns to midnight, and the clock goes round.
    at(";scene/hour 12;scene/minutes 0.01", 1);
    std::set<std::string> seen;
    for (int i = 0; i < 40; ++i) {
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        seen.insert(at(";scene/hour 12;scene/minutes 0.01", 1));
    }
    if (seen.size() < 15) return "the clock stands: " + std::to_string(seen.size()) + " hours seen";
    at("", 2);
    return "";
}
}  // namespace

const char kStartValues[] = "uni/level 0.25;macro/bright true;macro/tone high;macro/off false";

std::vector<TestMod> glesMods() {
    const std::string gles = "gles ";
    return {
        {"files", Plan("files")
                      .block(gles + hashOf(kReplaced), modded("color = vec4(0, 1, 0, 1);"))
                      .block(gles + hashOf(kSeparable), modded("color = vec4(0, 1, 0, 1);"))
                      .patch("fragment", {"patched"}, {"0.5, 0.0", "0.5, 1.0"})
                      .patch("fragment", {"of GLES 2"},
                             {"void main() { gl_FragColor = vec4(0.0);",
                              "uniform float u_level;\nvoid main() { gl_FragColor = vec4(u_level, 1.0, 0.0, 1.0);"})
                      .end()},
        {"uni",
         Plan("uni")
             .line("setting level float 0.5 0 1")
             .line("uniform level u_level")
             .line("setting tint color 0000ff 0 0")
             .line("uniform tint u_tint")
             .line("setting on toggle true 0 1")
             .line("uniform on u_on")
             .line("setting steps int 5 0 9")
             .line("uniform steps u_steps")
             .line("setting pair choice b 0 0")
             .block("choice pair a", "0, 0")
             .block("choice pair b", "0.1, 0.2")
             .line("uniform pair u_pair")
             .line("setting matrix float 1 0 1")
             .line("uniform matrix u_matrix")
             .block(gles + hashOf(kUniform), modded("color = vec4(u_level, 0, 0, 1);", "uniform float u_level;\n"))
             .block(gles + hashOf(kSecond),
                    modded("color = vec4(u_level, u_tint.yz, 1);", "uniform float u_level;\nuniform vec3 u_tint;\n"))
             .block(gles + hashOf(kTypes),
                    modded("color = vec4(u_on ? 1.0 : 0.0, float(u_steps) / 10.0, u_pair.y, 1) + u_matrix[0];",
                           "uniform bool u_on;\nuniform int u_steps;\nuniform vec2 u_pair;\n"
                           "uniform mat4 u_matrix;\n"))
             .end()},
        {"macro", Plan("macro")
                      .line("setting bright toggle false 0 1")
                      .block("define bright", "BRIGHT")
                      .line("setting off toggle true 0 1")
                      .block("define off", "OFF")
                      .line("setting tone choice low 0 0")
                      .block("choice tone low", "(c)")
                      .block("choice tone high", "((c) * 0.5)")
                      .block("define tone", "TONE(c)")
                      .block(gles + hashOf(kMacro),
                             "#version 300 es\n#ifdef BRIGHT\nprecision highp float;\n#endif\n"
                             "out vec4 color;\nvoid main() {\ncolor = vec4(1, 0, TONE(1.0), 1);\n"
                             "#ifdef OFF\ncolor = vec4(0);\n#endif\n}\n")
                      .end()},
        {"scene",
         Plan("scene")
             .line("setting hour float 12 0 24")
             .line("uniform hour u_hour")
             .line("setting minutes float 0 0 60")
             .line("uniform minutes u_minutes")
             .block(
                 gles + hashOf(kDay),
                 modded("color = vec4(robian_Sun.y * 0.5 + 0.5, robian_Light.y * 0.5 + 0.5, robian_Sun.w / 24.0, 1);",
                        "//robian-day u_hour u_minutes\nuniform highp vec4 robian_Sun, robian_Light;\n"))
             .block(gles + hashOf(kScene),
                    modded("color = vec4(texture(robian_SceneColor, vec2(0.5)).r + 0.25,"
                           " robian_last_camera[3].x, texture(robian_SceneDepth, vec2(0.5)).r, 1);"
                           " if (robian_SceneSize.z < 0.5) color.rgb = vec3(0.25, 0, 0);",
                           "uniform highp sampler2D robian_SceneColor, robian_SceneDepth;\n"
                           "uniform vec4 robian_SceneSize;\nuniform vec4 robian_last_camera[4];\n"))
             .block(gles + hashOf(kRoof), modded("color = vec4(1, 0, 0, 1);", "//robian-caster camera 40\n"))
             .block(gles + hashOf(kGround),
                    modded("highp vec4 on = robian_ShadowMatrix * vec4(at, 1);"
                           " float lit = texture(robian_ShadowMap, on.xyz - vec3(0, 0, 0.001));"
                           " color = vec4(vec3(on.w > 0.5 ? lit : 0.5), 1); if (light.w > 5.0) color = vec4(0);",
                           "//robian-camera camera\n//robian-sun-map camera sun 1.5\nin highp vec3 at;\n"
                           "in highp vec4 light;\nuniform highp sampler2DShadow robian_ShadowMap;\n"
                           "uniform highp mat4 robian_ShadowMatrix;\nuniform highp sampler2D robian_SunMap;\n"))
             .block(
                 gles + hashOf(kSun),
                 modded(
                     "vec4 on = robian_SunMatrix * vec4(at, 1);"
                     " float first = texture(robian_SunMap, on.xy).r;"
                     " color = on.w < 0.5 ? vec4(0, 0, 1, 1) :"
                     " first < on.z - 1.0 / 16384.0 ? vec4(1, 0, 0, 1) : vec4(0, 1, 0, 1); if (light.w > 5.0) color = vec4(0.5);"
                     " if (on.w > 0.5 && (robian_last_camera[2].z == 0.0 || abs(robian_last_camera[0].x) < 0.5)) color = vec4(1);",
                     "//robian-sun-map camera sun 1.5\n"
                     "uniform highp sampler2D robian_SunMap;\nuniform mat4 robian_SunMatrix;\n"
                     "uniform vec4 robian_last_camera[4];\nin vec3 at;\nin vec4 light;\n"))
             .block(gles + hashOf(kSky),
                    modded("color = robian_last_camera[0];", "uniform vec4 robian_last_camera[4];\n"))
             .block(gles + hashOf(kInterface), modded("color = vec4(1);") + "//robian-scene-end\n")
             .end()},
        {"passes",
         Plan("passes")
             .line("setting on toggle false 0 1")
             .line("setting world toggle false 0 1")
             .line("setting bright float 1 0 1")
             .line("uniform bright u_bright")
             .block(gles + hashOf(kReader), modded("color = vec4(texture(robian_Texture_dots, vec2(0.25, 0.75)).xy,"
                                                   " texture(robian_Pass_count, vec2(0.5)).r, 1);",
                                                   "uniform highp sampler2D robian_Texture_dots, robian_Pass_count;\n"))
             .block(gles + hashOf(kWorld),
                    modded("color = vec4(0, 0, 0, 1);", "//robian-camera camera\n//robian-world\n"))
             .block("texture dots 2 2 clamp nearest 0",
                    std::string("\xff\0\0\xff\0\0\xff\xff\0\xff\0\xff\0\0\0\xff", 16))
             .block("pass", "passes/10-count.glsl")
             .line("draws frame count")
             .line("size 0.5 0.5 rgba16f 1")
             .line("when on")
             .block("code",
                    "uniform sampler2D robian_Last_count;\n"
                    "void main() { robian_Color = texture(robian_Last_count, robian_At) + vec4(0.1); }")
             .block("pass", "passes/20-no-green.glsl")
             .line("draws frame")
             .line("when on")
             .block(
                 "code",
                 "uniform sampler2D robian_Picture;\nuniform float u_bright;\n"
                 "void main() { robian_Color = texture(robian_Picture, robian_At) * vec4(u_bright, 0, u_bright, 1); }")
             .block("pass", "passes/30-swap.glsl")
             .line("draws frame")
             .line("when on")
             .block(
                 "code",
                 "uniform sampler2D robian_Picture, robian_Texture_dots, robian_Pass_count, robian_Last_count;\n"
                 "uniform vec4 robian_Size;\nuniform vec3 robian_Time;\n"
                 "void main() {\n    robian_Color = texture(robian_Picture, robian_At).bgra;\n"
                 "    robian_Color.a = 0.0;\n"
                 "    if (robian_At.x < 0.25) robian_Color = texture(robian_Texture_dots, vec2(0.25, robian_At.y));\n"
                 "    else if (robian_At.y < 0.25 && robian_Time.x >= 0.0) robian_Color = "
                 "vec4(texture(robian_Pass_count, robian_At).r, texture(robian_Last_count, robian_At).r,"
                 " robian_Size.xy == vec2(64, 32), 1);\n}")
             .block("pass", "passes/40-broken.glsl")
             .line("draws frame")
             .line("when on")
             .block("code",
                    "//robian-line passes/40-broken.glsl 1\n\nvoid main() {\n    robian_Color = vec4(nothing);\n}")
             .block("pass", "passes/50-world.glsl")
             .line("draws world")
             .line("when world")
             .block(
                 "code",
                 "uniform sampler2D robian_SceneDepth;\nuniform mat4 robian_CameraInverse, robian_Camera, robian_LastCamera;\n"
                 "uniform vec4 robian_CameraPlace;\n"
                 "void main() {\n    float depth = texture(robian_SceneDepth, robian_At).r;\n"
                 "    vec4 at = robian_CameraInverse * vec4(vec3(robian_At, depth) * 2.0 - 1.0, 1);\n    at /= at.w;\n"
                 "    robian_Color = vec4(0.2 + robian_CameraPlace.x * 0.02,"
                 " abs(at.z + 30.0) < 0.3 && abs(robian_CameraPlace.y - 100.0) < 0.01,"
                 " abs(robian_LastCamera[3].x - robian_Camera[3].x - 1.0) < 0.01, 1);\n}")
             .end()},
        {"bad", Plan("bad")
                    .block(gles + hashOf(kBadSeparable), modded("color = vec4(nothing, 1);"))
                    .block(gles + hashOf(kBadLink), modded("color = vec4(missing, 1);", "in vec3 missing;\n"))
                    .block("file fragment", "patches/bad.glsl")
                    .block("contains", "bad compile")
                    .block("wrap",
                           "//robian-line patches/bad.glsl 4\n\nvoid main() {\n    game_main();\n"
                           "    color = vec4(nothing, 1);\n}\n//robian-line")
                    .end()},
    };
}

std::vector<Check> glesChecks() {
    return {{"gles/changes-shaders", inContext(replaces)},
            {"gles/leaves-others-alone", inContext(leavesOthersAlone)},
            {"gles/uniforms-while-running", inContext(uniforms)},
            {"gles/uniform-types", inContext(uniformTypes)},
            {"gles/macros-at-the-start", inContext(macros)},
            {"gles/shader-that-does-not-compile", inContext(givesBackUncompiled)},
            {"gles/program-that-does-not-link", inContext(givesBackUnlinked)},
            {"gles/separable-programs", inContext(separable)},
            {"gles/kept-programs", inContext(binaries)},
            {"gles/last-frame", inContext(lastFrame)},
            {"gles/map-of-the-sun", inContext(sunMap)},
            {"gles/shadows", inContext(shadows)},
            {"gles/details-log", inContext(detailsLog)},
            {"gles/day", inContext(day)},
            {"gles/passes-over-the-frame", inContext(framePasses)},
            {"gles/passes-over-the-world", inContext(worldPasses)},
            {"gles/two-contexts", inContext(otherContexts)},
            {"gles/gles2", inContext(gles2, 2)}};
}

}  // namespace shadermods_test
