// ShaderMods on the phone's GLES driver: each check draws with the game's shaders, through the wrappers a
// game's lookup of the functions gets, and reads the colour back.
#define FGTEST_GL_LOADER_IMPL 1
#include "../shaderdump/gles_test.h"
#include "checks.h"
#include "shaderdump/shaderdump.h"
#include "shadermods/shadermods.h"
#include <algorithm>
#include <cstdlib>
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
                  kUntouched = game("untouched", "0, 1, 1"), kTypes = game("types");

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
        {"bad", Plan("bad")
                    .block(gles + hashOf(kBadCompile), modded("color = vec4(nothing, 1);"))
                    .block(gles + hashOf(kBadSeparable), modded("color = vec4(nothing, 1);"))
                    .block(gles + hashOf(kBadLink), modded("color = vec4(missing, 1);", "in vec3 missing;\n"))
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
            {"gles/two-contexts", inContext(otherContexts)},
            {"gles/gles2", inContext(gles2, 2)}};
}

}  // namespace shadermods_test
