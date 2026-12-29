#include "scene.h"
#include "shadermods.h"
#include "state.h"
#include "../renderlog/driver.h"
#include "../renderlog/renderlog.h"
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#undef GL_GLES_PROTOTYPES
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl32.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <map>
#include <set>

namespace robian::shader_mods {
namespace {
void (*gOwnDrawing)(bool) = nullptr;
}
void setOwnDrawing(void (*around)(bool on)) { gOwnDrawing = around; }

namespace scene {
namespace {
std::atomic<bool> gWanted{false};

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
    PFNGLTEXPARAMETERIPROC texParameteri = nullptr;
    PFNGLGENERATEMIPMAPPROC generateMipmap = nullptr;
    PFNGLGENFRAMEBUFFERSPROC genFramebuffers = nullptr;
    PFNGLBINDFRAMEBUFFERPROC bindFramebuffer = nullptr;
    PFNGLFRAMEBUFFERTEXTURE2DPROC framebufferTexture2D = nullptr;
    PFNGLBLITFRAMEBUFFERPROC blitFramebuffer = nullptr;
    PFNGLCREATESHADERPROC createShader = nullptr;
    PFNGLSHADERSOURCEPROC shaderSource = nullptr;
    PFNGLCOMPILESHADERPROC compileShader = nullptr;
    PFNGLDELETESHADERPROC deleteShader = nullptr;
    PFNGLCREATEPROGRAMPROC createProgram = nullptr;
    PFNGLATTACHSHADERPROC attachShader = nullptr;
    PFNGLLINKPROGRAMPROC linkProgram = nullptr;
    PFNGLUSEPROGRAMPROC useProgram = nullptr;
    PFNGLGENVERTEXARRAYSPROC genVertexArrays = nullptr;
    PFNGLBINDVERTEXARRAYPROC bindVertexArray = nullptr;
    PFNGLDRAWARRAYSPROC drawArrays = nullptr;
    PFNGLVIEWPORTPROC viewport = nullptr;
    PFNGLDEPTHFUNCPROC depthFunc = nullptr;
    PFNGLDEPTHMASKPROC depthMask = nullptr;
    PFNGLCLEARBUFFERFVPROC clearBufferfv = nullptr;
    bool complete = true;

    Driver() {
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
        find(texParameteri, "glTexParameteri");
        find(generateMipmap, "glGenerateMipmap");
        find(genFramebuffers, "glGenFramebuffers");
        find(bindFramebuffer, "glBindFramebuffer");
        find(framebufferTexture2D, "glFramebufferTexture2D");
        find(blitFramebuffer, "glBlitFramebuffer");
        find(createShader, "glCreateShader");
        find(shaderSource, "glShaderSource");
        find(compileShader, "glCompileShader");
        find(deleteShader, "glDeleteShader");
        find(createProgram, "glCreateProgram");
        find(attachShader, "glAttachShader");
        find(linkProgram, "glLinkProgram");
        find(useProgram, "glUseProgram");
        find(genVertexArrays, "glGenVertexArrays");
        find(bindVertexArray, "glBindVertexArray");
        find(drawArrays, "glDrawArrays");
        find(viewport, "glViewport");
        find(depthFunc, "glDepthFunc");
        find(depthMask, "glDepthMask");
        find(clearBufferfv, "glClearBufferfv");
    }
};
const Driver& gl() {
    static const Driver* found = new Driver();
    return *found;
}

constexpr char kEnd[] = "//robian-scene-end", kDay[] = "//robian-day ", kSun[] = "//robian-sun-map ",
               kLast[] = "robian_last_";
constexpr int kColor = 0, kDepth = 1, kSunMap = 2, kUnits = 3;  // the texture units, from the last one down
const char* const kSamplers[kUnits] = {"robian_SceneColor", "robian_SceneDepth", "robian_SunMap"};

// A uniform robian_last_<name>, and the program's own <name> where it has one.
struct Last {
    std::string name;
    GLenum type = 0;
    std::vector<GLint> to, from;  // by element. The driver leaves out the last ones a shader does not use
};
struct Info {
    bool ends = false, reads = false;
    GLint samplers[kUnits] = {-1, -1, -1};
    GLint size = -1, sunMatrix = -1, daySun = -1, dayLight = -1;
    std::vector<Last> last;
    // What the map of the sun is made from: the matrix of the camera, whole or in four columns, the way to the
    // sun, and metres above the camera.
    std::vector<GLint> matrix;
    GLint sun = -1;
    float above = 0;
    unsigned given = 0;  // the Scene::news its uniforms have
};
std::mutex gMutex;
std::map<Program, Info> gInfos;  // the programs that end or read the scene, in whatever context

// The day of a mod, by its settings: the hour, and how many minutes a whole day takes.
struct Day {
    std::string hourName, minutesName;
    bool on = false;
    float asked = -1;  // the setting, as it was last
    double hour = 12;
    std::chrono::steady_clock::time_point was;
    float sun[4] = {}, light[4] = {};
};
Day gDay;  // under gMutex

// The sun rises in +x at 6 and sets in -x at 18, a little to the side at noon. The moon is across from it.
void placeSun(Day& day) {
    const double angle = (day.hour - 6) / 12 * 3.14159265358979, high = std::sin(angle);
    const double sun[3] = {std::cos(angle), high * 0.88, high * 0.475};
    const double side = high >= 0 ? 1 : -1;
    for (int i = 0; i < 3; ++i) {
        day.sun[i] = float(sun[i]);
        day.light[i] = float(sun[i] * side);
    }
    day.sun[3] = float(day.hour);
    day.light[3] = side > 0 ? 1.f : 0.f;
}
// Called with gMutex. The clock goes on with the frames: a game in the background has no time.
void passTime(Day& day) {
    State* mods = state();
    if (!mods) return;
    float asked = 12, minutes = 0;
    {
        std::lock_guard<std::mutex> lock(mods->mutex);
        for (const Uniform& uniform : mods->uniforms) {
            if (uniform.name == day.hourName) asked = uniform.value[0];
            if (uniform.name == day.minutesName) minutes = uniform.value[0];
        }
    }
    const auto now = std::chrono::steady_clock::now();
    const double seconds = std::min(std::chrono::duration<double>(now - day.was).count(), 0.25);
    day.was = now;
    // A new hour in the settings sets the clock, and a clock that stands shows the settings' hour.
    if (asked != day.asked || !(minutes > 0)) {
        day.hour = asked;
        day.asked = asked;
    } else {
        day.hour += seconds * 24 / (double(minutes) * 60);
    }
    day.hour = std::fmod(std::fmod(day.hour, 24) + 24, 24);
    placeSun(day);
}

int parts(GLenum type) {
    switch (type) {
        case GL_FLOAT:
            return 1;
        case GL_FLOAT_VEC2:
            return 2;
        case GL_FLOAT_VEC3:
            return 3;
        case GL_FLOAT_VEC4:
            return 4;
        case GL_FLOAT_MAT4:
            return 16;
        default:
            return 0;
    }
}
void setFloats(GLint location, GLenum type, const float* values) {
    switch (type) {
        case GL_FLOAT:
            return gl().uniform1fv(location, 1, values);
        case GL_FLOAT_VEC2:
            return gl().uniform2fv(location, 1, values);
        case GL_FLOAT_VEC3:
            return gl().uniform3fv(location, 1, values);
        case GL_FLOAT_VEC4:
            return gl().uniform4fv(location, 1, values);
        case GL_FLOAT_MAT4:
            return gl().uniformMatrix4fv(location, 1, GL_FALSE, values);
        default:
            return;
    }
}

// Where the elements of a uniform of this name and type are.
std::vector<GLint> elements(GLuint program, const std::string& name, GLenum type) {
    std::vector<GLint> found;
    GLint count = 0;
    gl().getProgramiv(program, GL_ACTIVE_UNIFORMS, &count);
    for (GLint i = 0; i < count; ++i) {
        char active[256] = {};
        GLint size = 0;
        GLenum its = 0;
        gl().getActiveUniform(program, GLuint(i), sizeof(active), nullptr, &size, &its, active);
        if (its != type || (name != active && name + "[0]" != active)) continue;
        for (GLint at = 0; at < size; ++at)
            found.push_back(gl().getUniformLocation(
                program, (name + (name == active ? "" : "[" + std::to_string(at) + "]")).c_str()));
        break;
    }
    return found;
}
// Where a mat4, or a vec4[4], of this name is. Empty when it is neither.
std::vector<GLint> matrixIn(GLuint program, const std::string& name) {
    const std::vector<GLint> whole = elements(program, name, GL_FLOAT_MAT4);
    if (whole.size() == 1) return whole;
    const std::vector<GLint> columns = elements(program, name, GL_FLOAT_VEC4);
    return columns.size() == 4 ? columns : std::vector<GLint>();
}

using Matrix = std::array<double, 16>;  // by column
bool inverted(const Matrix& m, Matrix& out) {
    double rows[4][8] = {};
    for (int r = 0; r < 4; ++r) {
        for (int c = 0; c < 4; ++c) rows[r][c] = m[size_t(c * 4 + r)];
        rows[r][4 + r] = 1;
    }
    for (int c = 0; c < 4; ++c) {
        int best = c;
        for (int r = c + 1; r < 4; ++r)
            if (std::fabs(rows[r][c]) > std::fabs(rows[best][c])) best = r;
        if (!(std::fabs(rows[best][c]) > 1e-12)) return false;
        std::swap_ranges(rows[c], rows[c] + 8, rows[best]);
        const double by = rows[c][c];
        for (double& value : rows[c]) value /= by;
        for (int r = 0; r < 4; ++r) {
            const double times = rows[r][c];
            for (int i = 0; r != c && i < 8; ++i) rows[r][i] -= times * rows[c][i];
        }
    }
    for (int r = 0; r < 4; ++r)
        for (int c = 0; c < 4; ++c) out[size_t(c * 4 + r)] = rows[r][4 + c];
    return true;
}

// The map of the sun is made in two steps. What the camera sees goes into a map of heights, seen from above, which
// is true for any sun. From it comes, for each place, the height up to which it is in the shade: that is all a
// shader has to look up, and it is made anew as the sun moves on.
constexpr int kSunSize = 1024;
constexpr double kSunHalf = 160;                       // metres from the middle to the edge
constexpr double kSunTexel = 2 * kSunHalf / kSunSize;  // metres
constexpr double kSunRange = 8192;                     // depth 0 to 1 is this high to this deep
constexpr int kSunStep = 64;                           // texels the middle moves by
constexpr int kShadePasses = 9;                        // each looks twice as far as the one before: 511 texels
constexpr int kPassesAFrame = 3;
constexpr int kGridWide = 256, kGridHigh = 144;  // points taken from a frame
const char kPointsVertex[] = R"(#version 300 es
uniform highp sampler2D uDepth;
uniform highp mat4 uWorld, uSun;
uniform highp vec4 uEye;     // the camera, and the lowest height taken
uniform highp vec4 uPoint;   // x, y: this frame's place in a cell; z: a cell's size in texels, one metre away
uniform ivec2 uGrid;
void main() {
    highp vec2 at = (vec2(gl_VertexID % uGrid.x, gl_VertexID / uGrid.x) + uPoint.xy) / vec2(uGrid);
    highp float depth = textureLod(uDepth, at, 0.0).r;
    highp vec4 world = uWorld * vec4(vec3(at, depth) * 2.0 - 1.0, 1.0);
    world /= world.w;
    highp float far = distance(world.xyz, uEye.xyz);
    bool taken = depth > 0.0 && depth < 1.0 && world.y > uEye.w && far < 220.0;
    gl_Position = taken ? uSun * vec4(world.xyz, 1.0) : vec4(2.0, 2.0, 2.0, 1.0);
    gl_PointSize = clamp(far * uPoint.z + 1.0, 1.5, 4.0);
}
)";
const char kPointsPixel[] = "#version 300 es\nvoid main() {}\n";
const char kWholeVertex[] = R"(#version 300 es
void main() { gl_Position = vec4(vec2((gl_VertexID << 1) & 2, gl_VertexID & 2) * 2.0 - 1.0, 0.0, 1.0); }
)";
// The shade of a place is its own height, or that of the place uStep towards the sun less what the light falls on
// the way. Steps of 1, 2, 4... reach every place in between.
const char kShadePixel[] = R"(#version 300 es
uniform highp sampler2D uHeights;
uniform highp ivec2 uStep;
uniform highp float uDrop;
void main() {
    highp ivec2 at = ivec2(gl_FragCoord.xy), other = at + uStep;
    highp float height = texelFetch(uHeights, at, 0).r;
    if (other == clamp(other, ivec2(0), textureSize(uHeights, 0) - 1))
        height = min(height, texelFetch(uHeights, other, 0).r + uDrop);
    gl_FragDepth = height;
}
)";

struct SunMap {
    GLuint heights[2] = {}, heightsIn[2] = {}, shades[3] = {}, shadesIn[3] = {};
    GLuint points = 0, shade = 0, vertices = 0;
    GLint depth = -1, world = -1, sun = -1, eye = -1, point = -1, grid = -1;
    GLint from = -1, step = -1, drop = -1;
    int now = 0;  // of heights
    bool filled = false, failed = false;
    long long middle[2] = {};  // in texels along x and z
    double eyeWas[3] = {};
    // The shade being made: |pass| of kShadePasses, from |light| and the heights around |around|
    int pass = kShadePasses, shown = 0, last = 0;
    double light[3] = {};
    long long around[2] = {};
    float matrix[16] = {};  // the world to shades[shown], 0 to 1. The last is 0 while there is none
    int told = -1;          // the log: 1 with the map, 0 without
};
struct Scene {
    EGLContext context = EGL_NO_CONTEXT;
    bool usable = false;
    int firstUnit = 0;
    GLuint color = 0, depth = 0, framebuffer = 0;
    GLenum colorFormat = 0, depthFormat = 0;
    GLint width = 0, height = 0;
    bool pending = false;       // something that reads the scene drew, and no picture was taken since
    std::vector<Program> drew;  // those that did, the last one first
    int uses = 0;               // how often, and in the picture that was taken last
    float usesTaken = 0;
    unsigned frame = 0;  // this thread's: Android's own drawing has frames too
    unsigned generation = 0, taken = 0;
    unsigned news = 0;  // counts what the uniforms of a program may have missed
    bool fresh = false, toldSmall = false;
    std::map<std::string, std::vector<float>> values;  // of the uniforms <name>
    SunMap sunMap;
};
// The game's thread for drawing has one context; the textures live and die with it.
thread_local Scene tScene;

// Engine calls that are not the game's, for everything that watches or changes the game's.
class Own {
public:
    Own() {
        if (gOwnDrawing) gOwnDrawing(true);
    }
    ~Own() {
        if (gOwnDrawing) gOwnDrawing(false);
    }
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
bool copied(Scene& scene, GLbitfield buffer, const std::vector<GLenum>& formats, GLenum& format, GLuint& made,
            int unit) {
    const bool depth = buffer == GL_DEPTH_BUFFER_BIT;
    std::vector<GLenum> order = formats;
    if (format) order.insert(order.begin(), format);
    for (const GLenum tried : order) {
        clearErrors();
        const GLuint texture_ = texture(unit, tried, scene.width, scene.height, !depth);
        const bool stencil = tried == GL_DEPTH24_STENCIL8 || tried == GL_DEPTH32F_STENCIL8;
        const GLenum point = !depth    ? GL_COLOR_ATTACHMENT0
                             : stencil ? GL_DEPTH_STENCIL_ATTACHMENT
                                       : GL_DEPTH_ATTACHMENT;
        if (depth) gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_TEXTURE_2D, 0, 0);
        gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, point, GL_TEXTURE_2D, texture_, 0);
        gl().blitFramebuffer(0, 0, scene.width, scene.height, 0, 0, scene.width, scene.height, buffer, GL_NEAREST);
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

void resetFor(Scene& scene, EGLContext context) {
    scene = Scene{};  // the names of a context that is gone are gone with it
    scene.context = context;
    EGLint version = 0;
    if (!gl().queryContext(gl().currentDisplay(), context, EGL_CONTEXT_CLIENT_VERSION, &version) || version < 3) {
        log(ANDROID_LOG_WARN, "scene: off, the game's context is OpenGL ES %d", version);
        return;
    }
    // The last units: games count from the first.
    scene.firstUnit = integer(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) - kUnits;
    scene.usable = scene.firstUnit > 0;
}

// What the uniforms <name> are now, in the program that drew last and has them.
void keepValues(Scene& scene, Program program, const Info& info, std::set<std::string>& kept) {
    for (const Last& last : info.last) {
        if (last.from.empty() || !kept.insert(last.name).second) continue;
        const size_t size = size_t(parts(last.type));
        std::vector<float>& values = scene.values[last.name];
        values.assign(size * last.from.size(), 0.f);
        for (size_t i = 0; i < last.from.size(); ++i) gl().getUniformfv(program, last.from[i], &values[i * size]);
    }
}

GLuint programOf(const char* vertex, const char* pixel) {
    const GLuint program = gl().createProgram();
    const std::pair<GLenum, const char*> sources[] = {{GL_VERTEX_SHADER, vertex}, {GL_FRAGMENT_SHADER, pixel}};
    for (const auto& [type, text] : sources) {
        const GLuint shader = gl().createShader(type);
        gl().shaderSource(shader, 1, &text, nullptr);
        gl().compileShader(shader);
        gl().attachShader(program, shader);
        gl().deleteShader(shader);
    }
    gl().linkProgram(program);
    GLint status = 0;
    gl().getProgramiv(program, GL_LINK_STATUS, &status);
    return status ? program : 0;
}

bool makeSunMap(Scene& scene, SunMap& map) {
    map.points = programOf(kPointsVertex, kPointsPixel);
    map.shade = programOf(kWholeVertex, kShadePixel);
    if (!map.points || !map.shade) return false;
    map.depth = gl().getUniformLocation(map.points, "uDepth");
    map.world = gl().getUniformLocation(map.points, "uWorld");
    map.sun = gl().getUniformLocation(map.points, "uSun");
    map.eye = gl().getUniformLocation(map.points, "uEye");
    map.point = gl().getUniformLocation(map.points, "uPoint");
    map.grid = gl().getUniformLocation(map.points, "uGrid");
    map.from = gl().getUniformLocation(map.shade, "uHeights");
    map.step = gl().getUniformLocation(map.shade, "uStep");
    map.drop = gl().getUniformLocation(map.shade, "uDrop");
    gl().genVertexArrays(1, &map.vertices);
    const auto make = [&](GLuint& name, GLuint& in) {
        gl().genFramebuffers(1, &in);
        name = texture(scene.firstUnit + kSunMap, GL_DEPTH_COMPONENT24, kSunSize, kSunSize, false);
        gl().bindFramebuffer(GL_FRAMEBUFFER, in);
        gl().framebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, name, 0);
    };
    for (int i = 0; i < 2; ++i) make(map.heights[i], map.heightsIn[i]);
    for (int i = 0; i < 3; ++i) make(map.shades[i], map.shadesIn[i]);
    return true;
}

// Moves the middle of the map, keeping what both places have.
void moveSunMap(SunMap& map, const long long middle[2]) {
    const long long x = middle[0] - map.middle[0], y = middle[1] - map.middle[1];
    const int next = 1 - map.now;
    const float far = 1;
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, map.heightsIn[map.now]);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, map.heightsIn[next]);
    gl().clearBufferfv(GL_DEPTH, 0, &far);
    if (map.filled && std::llabs(x) < kSunSize && std::llabs(y) < kSunSize) {
        const GLint fromX = GLint(std::max(x, 0LL)), fromY = GLint(std::max(y, 0LL));
        const GLint toX = GLint(std::max(-x, 0LL)), toY = GLint(std::max(-y, 0LL));
        const GLint wide = kSunSize - GLint(std::llabs(x)), high = kSunSize - GLint(std::llabs(y));
        gl().blitFramebuffer(fromX, fromY, fromX + wide, fromY + high, toX, toY, toX + wide, toY + high,
                             GL_DEPTH_BUFFER_BIT, GL_NEAREST);
    }
    map.now = next;
    map.filled = true;
    std::copy(middle, middle + 2, map.middle);
}

// The world to the map around |middle|, -1 to 1.
void fromAbove(const long long middle[2], float out[16]) {
    std::fill(out, out + 16, 0.f);
    out[0] = out[9] = float(1 / kSunHalf);
    out[6] = float(-1 / kSunRange);
    for (int i = 0; i < 2; ++i) out[12 + i] = float(-double(middle[i]) * kSunTexel / kSunHalf);
    out[15] = 1;
}

// Adds what this frame shows to the heights. They stay while the player drives on, so a building goes on giving
// shadow when it is out of the picture. Only what stands higher than the camera is taken. That leaves out the
// cars, which would leave a trail.
void addHeights(Scene& scene, const Matrix& forward, const Matrix& back, const double eye[3], float above) {
    SunMap& map = scene.sunMap;
    double moved = 0;
    for (int i = 0; i < 3; ++i) moved = std::max(moved, std::fabs(eye[i] - map.eyeWas[i]));
    std::copy(eye, eye + 3, map.eyeWas);
    if (moved > 60) map.filled = false;  // another place
    long long middle[2];
    for (int i = 0; i < 2; ++i) {
        const double at = eye[i * 2] / kSunTexel;
        middle[i] = std::llround(at / kSunStep) * kSunStep;
        // Not to and fro at the middle between two steps
        if (map.filled && std::fabs(at - double(map.middle[i])) < kSunStep) middle[i] = map.middle[i];
    }
    if (!map.filled || middle[0] != map.middle[0] || middle[1] != map.middle[1]) moveSunMap(map, middle);

    float world[16], picture[16];
    for (size_t i = 0; i < 16; ++i) world[i] = float(back[i]);
    fromAbove(map.middle, picture);
    const float camera[4] = {float(eye[0]), float(eye[1]), float(eye[2]), float(eye[1] + above)};
    // How wide the picture is, one metre away: the length of the matrix's first row.
    const double zoom = std::sqrt(forward[0] * forward[0] + forward[4] * forward[4] + forward[8] * forward[8]);
    const unsigned turn = scene.generation;
    const float point[4] = {float(std::fmod(turn * 0.7548776662, 1.0)), float(std::fmod(turn * 0.5698402910, 1.0)),
                            float(2 / std::max(zoom, 0.1) / kGridWide / kSunTexel), 0};
    gl().bindFramebuffer(GL_FRAMEBUFFER, map.heightsIn[map.now]);
    gl().depthFunc(GL_LESS);
    gl().useProgram(map.points);
    gl().uniform1i(map.depth, scene.firstUnit + kDepth);
    gl().uniformMatrix4fv(map.world, 1, GL_FALSE, world);
    gl().uniformMatrix4fv(map.sun, 1, GL_FALSE, picture);
    gl().uniform4fv(map.eye, 1, camera);
    gl().uniform4fv(map.point, 1, point);
    gl().uniform2i(map.grid, kGridWide, kGridHigh);
    gl().drawArrays(GL_POINTS, 0, kGridWide * kGridHigh);
}

// Goes on with the shade, or begins with the next one. The one that is shown stays until a new one is whole.
void makeShade(Scene& scene, const double light[3]) {
    SunMap& map = scene.sunMap;
    if (map.pass >= kShadePasses) {
        map.pass = 0;
        std::copy(light, light + 3, map.light);
        std::copy(map.middle, map.middle + 2, map.around);
    }
    gl().depthFunc(GL_ALWAYS);
    gl().useProgram(map.shade);
    gl().uniform1i(map.from, scene.firstUnit + kSunMap);
    gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kSunMap));
    const double across = std::max(std::hypot(map.light[0], map.light[2]), 1e-3);
    for (int i = 0; i < kPassesAFrame && map.pass < kShadePasses; ++i, ++map.pass) {
        const int to = 3 - map.shown - (map.pass ? map.last : (map.shown + 1) % 3);
        const double far = double(1 << map.pass);
        const GLint x = GLint(std::lround(far * map.light[0] / across)),
                    z = GLint(std::lround(far * map.light[2] / across));
        gl().bindTexture(GL_TEXTURE_2D, map.pass ? map.shades[map.last] : map.heights[map.now]);
        gl().bindFramebuffer(GL_FRAMEBUFFER, map.shadesIn[to]);
        gl().uniform2i(map.step, x, z);
        const float drop = float(std::hypot(x, z) * kSunTexel * map.light[1] / across / (2 * kSunRange));
        gl().uniform1fv(map.drop, 1, &drop);
        gl().drawArrays(GL_TRIANGLES, 0, 3);
        map.last = to;
    }
    if (map.pass < kShadePasses) return;
    map.shown = map.last;
    fromAbove(map.around, map.matrix);
    for (int i = 0; i < 16; ++i) map.matrix[i] *= i % 4 == 3 ? 1.f : 0.5f;
    for (int row = 0; row < 3; ++row) map.matrix[12 + row] += 0.5f;
}

void drawSunMap(Scene& scene, Program from, const Info& info) {
    SunMap& map = scene.sunMap;
    if (map.failed || info.matrix.empty()) return;
    float view[16] = {}, light[16] = {};
    for (size_t i = 0; i < info.matrix.size(); ++i) gl().getUniformfv(from, info.matrix[i], view + 4 * i);
    gl().getUniformfv(from, info.sun, light);
    const double length =
        std::sqrt(double(light[0]) * light[0] + double(light[1]) * light[1] + double(light[2]) * light[2]);
    Matrix forward, back;
    for (size_t i = 0; i < 16; ++i) forward[i] = view[i];
    // The camera is where x, y and w of the picture are 0: along z of the inverse. Without perspective there is none.
    const bool seen = inverted(forward, back) && std::fabs(back[11]) > 1e-12;
    const bool up = length > 0.5 && light[1] / length > 0.03;
    if (map.told != int(seen && up)) {
        map.told = int(seen && up);
        log(ANDROID_LOG_INFO, "scene: %s map of the sun, light from %.2f %.2f %.2f, camera at %.0f %.0f %.0f",
            seen && up ? "a" : "no", light[0], light[1], light[2], seen ? back[8] / back[11] : 0,
            seen ? back[9] / back[11] : 0, seen ? back[10] / back[11] : 0);
    }
    if (!up) {
        map.pass = kShadePasses;
        map.matrix[15] = 0;
    }
    if (!seen || integer(GL_TRANSFORM_FEEDBACK_ACTIVE)) return;
    const double eye[3] = {back[8] / back[11], back[9] / back[11], back[10] / back[11]};
    const double sun[3] = {light[0] / length, light[1] / length, light[2] / length};

    GLint viewport[4];
    gl().getIntegerv(GL_VIEWPORT, viewport);
    const GLint program = integer(GL_CURRENT_PROGRAM), vertices = integer(GL_VERTEX_ARRAY_BINDING),
                function = integer(GL_DEPTH_FUNC), mask = integer(GL_DEPTH_WRITEMASK);
    const Switched depthTest(GL_DEPTH_TEST, true), stencil(GL_STENCIL_TEST, false),
        discard(GL_RASTERIZER_DISCARD, false), cull(GL_CULL_FACE, false);
    gl().depthMask(GL_TRUE);
    if (!map.points && !makeSunMap(scene, map)) {
        map.failed = true;
        log(ANDROID_LOG_ERROR, "scene: the driver refuses the map of the sun");
    } else {
        gl().viewport(0, 0, kSunSize, kSunSize);
        gl().bindVertexArray(map.vertices);
        // Half of the frames are enough for what stands still.
        if (scene.frame % 2 || !map.filled) addHeights(scene, forward, back, eye, info.above);
        if (up) makeShade(scene, sun);
    }
    gl().useProgram(GLuint(program));
    gl().bindVertexArray(GLuint(vertices));
    gl().depthFunc(GLenum(function));
    gl().depthMask(GLboolean(mask));
    gl().viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
}

// Whether |info|'s matrix in |program| is of a camera without perspective.
bool flatCamera(Program program, const Info& info) {
    if (info.matrix.empty()) return false;
    float view[16] = {};
    for (size_t i = 0; i < info.matrix.size(); ++i) gl().getUniformfv(program, info.matrix[i], view + 4 * i);
    return view[3] == 0 && view[7] == 0 && view[11] == 0;
}

// Takes the picture and the depth out of the framebuffer the game draws to.
void take() {
    Scene& scene = tScene;
    scene.pending = false;
    if (!scene.usable) return;
    // The last program that fills the map of the sun first: it draws with the camera the others are to follow.
    std::vector<std::pair<Program, Info>> drew;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        for (const Program program : scene.drew)
            if (const auto found = gInfos.find(program); found != gInfos.end()) drew.emplace_back(*found);
    }
    scene.drew.clear();
    const int uses = scene.uses;
    scene.uses = 0;
    std::stable_partition(drew.begin(), drew.end(), [](const auto& one) { return !one.second.matrix.empty(); });
    if (drew.empty()) return;
    const Own own;
    GLint viewport[4] = {};
    gl().getIntegerv(GL_VIEWPORT, viewport);
    const GLint width = viewport[2], height = viewport[3];
    // Part of a framebuffer is a split screen or a map in a corner.
    if (viewport[0] || viewport[1] || width < 16 || height < 16) return;
    // A mirror or a map with its own, smaller camera: not while the large one is drawn.
    const bool known = scene.color && scene.depth;
    if (known && scene.frame - scene.taken < 30 &&
        (long long)width * height * 10 < (long long)scene.width * scene.height * 8)
        return;
    // Something of the interface drawn as the world is, a present or a map, after the world and with a camera of its
    // own. In place of the world it would leave nothing to mirror and no shadows.
    if (known && scene.frame - scene.taken < 30 &&
        (float(uses) * 1.5f <= scene.usesTaken || flatCamera(drew.front().first, drew.front().second))) {
        scene.usesTaken *= 0.98f;  // a view with less in it is the world again after some frames
        if (!scene.toldSmall)
            log(ANDROID_LOG_INFO, "scene: leaves out a small picture after the world's (%d uses, not %.0f)", uses,
                scene.usesTaken);
        scene.toldSmall = true;
        return;
    }

    const GLint read = integer(GL_READ_FRAMEBUFFER_BINDING), draw = integer(GL_DRAW_FRAMEBUFFER_BINDING),
                active = integer(GL_ACTIVE_TEXTURE);
    const Switched scissor(GL_SCISSOR_TEST, false);
    if (!scene.framebuffer) gl().genFramebuffers(1, &scene.framebuffer);
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(draw));
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, scene.framebuffer);
    bool done = true;
    if (known && scene.width == width && scene.height == height) {
        gl().blitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT,
                             GL_NEAREST);
    } else {
        const GLuint old[] = {scene.color, scene.depth};
        gl().deleteTextures(2, old);
        scene.color = scene.depth = 0;
        scene.width = width;
        scene.height = height;
        done = copied(scene, GL_COLOR_BUFFER_BIT,
                      {GL_RGBA8, GL_RGB8, GL_RGB565, GL_RGB10_A2, GL_R11F_G11F_B10F, GL_SRGB8_ALPHA8, GL_RGBA16F},
                      scene.colorFormat, scene.color, scene.firstUnit + kColor) &&
               copied(scene, GL_DEPTH_BUFFER_BIT,
                      {GL_DEPTH24_STENCIL8, GL_DEPTH_COMPONENT24, GL_DEPTH_COMPONENT16, GL_DEPTH_COMPONENT32F,
                       GL_DEPTH32F_STENCIL8},
                      scene.depthFormat, scene.depth, scene.firstUnit + kDepth);
        if (done) {
            // Not every format a game draws in can have mipmaps: found now, so no later frame leaves an error.
            gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kColor));
            gl().bindTexture(GL_TEXTURE_2D, scene.color);
            gl().generateMipmap(GL_TEXTURE_2D);
            done = gl().getError() == GL_NO_ERROR;
        }
        if (done)
            log(ANDROID_LOG_INFO, "scene: %dx%d from framebuffer %d, colour 0x%x, depth 0x%x", width, height, draw,
                scene.colorFormat, scene.depthFormat);
        else
            log(ANDROID_LOG_ERROR, "scene: off, the %s of framebuffer %d (%dx%d) cannot be copied",
                scene.color ? "depth" : "colour", draw, width, height);
    }
    if (done) {
        gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kDepth));
        gl().bindTexture(GL_TEXTURE_2D, scene.depth);
        gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kColor));
        gl().bindTexture(GL_TEXTURE_2D, scene.color);
        gl().generateMipmap(GL_TEXTURE_2D);
        std::set<std::string> kept;
        for (const auto& [program, info] : drew) keepValues(scene, program, info, kept);
        ++scene.generation;
        ++scene.news;
        scene.taken = scene.frame;
        scene.usesTaken = float(uses);
        scene.fresh = true;
        drawSunMap(scene, drew.front().first, drew.front().second);
        if (scene.sunMap.points) {
            gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kSunMap));
            gl().bindTexture(GL_TEXTURE_2D, scene.sunMap.shades[scene.sunMap.shown]);
        }
        for (int unit = 0; unit < kUnits; ++unit) gl().bindSampler(GLuint(scene.firstUnit + unit), 0);
    } else {
        scene.usable = false;
    }
    gl().activeTexture(GLenum(active));
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(read));
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(draw));
}

bool ready() { return gl().complete && gl().currentContext() != EGL_NO_CONTEXT; }
}  // namespace

bool wanted() { return gWanted.load(std::memory_order_acquire); }
void want() { gWanted.store(true, std::memory_order_release); }

void linked(Program program, const std::string& source) {
    if (!ready()) return;
    Info info;
    info.ends = source.find(kEnd) != std::string::npos;
    if (const size_t at = source.find(kSun); at != std::string::npos) {
        char camera[128] = {}, sun[128] = {};
        const std::string line = source.substr(at + sizeof(kSun) - 1, source.find('\n', at) - at - sizeof(kSun) + 1);
        if (std::sscanf(line.c_str(), "%127s %127s %f", camera, sun, &info.above) == 3) {
            info.sun = gl().getUniformLocation(program, sun);
            info.matrix = matrixIn(program, camera);
            if (info.sun < 0) info.matrix.clear();
            if (info.matrix.empty())
                log(ANDROID_LOG_WARN, "scene: program %u has no matrix %s and direction %s for the map of the sun",
                    program, camera, sun);
        } else {
            log(ANDROID_LOG_WARN, "scene: \"%s%s\" is not a matrix, a direction and a height", kSun, line.c_str());
        }
    }
    for (int i = 0; i < kUnits; ++i) info.samplers[i] = gl().getUniformLocation(program, kSamplers[i]);
    info.size = gl().getUniformLocation(program, "robian_SceneSize");
    info.sunMatrix = gl().getUniformLocation(program, "robian_SunMatrix");
    info.daySun = gl().getUniformLocation(program, "robian_Sun");
    info.dayLight = gl().getUniformLocation(program, "robian_Light");
    if (const size_t at = source.find(kDay); at != std::string::npos) {
        char hour[128] = {}, minutes[128] = {};
        const std::string line = source.substr(at + sizeof(kDay) - 1, source.find('\n', at) - at - sizeof(kDay) + 1);
        if (std::sscanf(line.c_str(), "%127s %127s", hour, minutes) == 2) {
            std::lock_guard<std::mutex> lock(gMutex);
            if (!gDay.on) {
                gDay.hourName = hour;
                gDay.minutesName = minutes;
                gDay.on = true;
                passTime(gDay);
                log(ANDROID_LOG_INFO, "scene: a day from %s and %s, now %.1f", hour, minutes, gDay.hour);
            }
        } else {
            log(ANDROID_LOG_WARN, "scene: \"%s%s\" is not an hour and minutes", kDay, line.c_str());
        }
    }
    GLint count = 0, longest = 0;
    gl().getProgramiv(program, GL_ACTIVE_UNIFORMS, &count);
    gl().getProgramiv(program, GL_ACTIVE_UNIFORM_MAX_LENGTH, &longest);
    std::string name(size_t(std::max(longest, 1)), '\0');
    for (GLint i = 0; i < count; ++i) {
        GLsizei length = 0;
        GLint size = 0;
        Last last;
        gl().getActiveUniform(program, GLuint(i), GLsizei(name.size()), &length, &size, &last.type, &name[0]);
        last.name.assign(name.data(), size_t(std::max(length, 0)));
        if (last.name.compare(0, sizeof(kLast) - 1, kLast) != 0) continue;
        if (!parts(last.type)) {
            log(ANDROID_LOG_WARN, "scene: %s in program %u cannot be of type 0x%x", last.name.c_str(), program,
                last.type);
            continue;
        }
        last.name = last.name.substr(sizeof(kLast) - 1);
        const bool array = last.name.size() > 3 && last.name.compare(last.name.size() - 3, 3, "[0]") == 0;
        if (array) last.name.resize(last.name.size() - 3);
        for (GLint at = 0; at < size; ++at) {
            const std::string element = last.name + (array ? "[" + std::to_string(at) + "]" : "");
            last.to.push_back(gl().getUniformLocation(program, (kLast + element).c_str()));
        }
        last.from = elements(program, last.name, last.type);
        info.last.push_back(std::move(last));
    }
    info.reads = info.size >= 0 || info.sunMatrix >= 0 || info.daySun >= 0 || info.dayLight >= 0 || !info.last.empty();
    for (const GLint sampler : info.samplers) info.reads |= sampler >= 0;
    std::lock_guard<std::mutex> lock(gMutex);
    if (info.ends || info.reads)
        gInfos[program] = std::move(info);
    else
        gInfos.erase(program);
}
void forget(Program program) {
    std::lock_guard<std::mutex> lock(gMutex);
    gInfos.erase(program);
}

void beforeUse(Program program) {
    if (!tScene.pending) return;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        const auto found = gInfos.find(program);
        if (found == gInfos.end() || !found->second.ends) return;
    }
    leaving();
}

void used(Program program) {
    std::lock_guard<std::mutex> lock(gMutex);
    const auto found = gInfos.find(program);
    if (found == gInfos.end() || !found->second.reads || !ready()) return;
    Info& info = found->second;
    Scene& scene = tScene;
    if (const EGLContext context = gl().currentContext(); context != scene.context) resetFor(scene, context);
    // Uniforms are the program's: a game that draws with it from two threads has one last frame.
    if (scene.fresh && (!scene.usable || scene.frame - scene.taken > 2)) {
        scene.fresh = false;  // a menu was in between
        ++scene.generation;
        ++scene.news;
    }
    scene.pending = scene.usable;
    ++scene.uses;
    if (scene.pending && (scene.drew.empty() || scene.drew.front() != program)) {
        scene.drew.erase(std::remove(scene.drew.begin(), scene.drew.end(), program), scene.drew.end());
        scene.drew.insert(scene.drew.begin(), program);
    }
    if (info.given == scene.news + 1) return;
    info.given = scene.news + 1;
    const render_log::Mute mute;
    // Without a picture too: on unit 0 they would meet the game's own, and a draw with a sampler of another type
    // there is an error.
    for (int i = 0; i < kUnits; ++i)
        if (info.samplers[i] >= 0 && scene.firstUnit > 0) gl().uniform1i(info.samplers[i], scene.firstUnit + i);
    const float size[4] = {float(scene.width), float(scene.height), scene.fresh ? 1.f : 0.f,
                           float(scene.generation % 64)};
    if (info.size >= 0) gl().uniform4fv(info.size, 1, size);
    if (gDay.on && info.daySun >= 0) gl().uniform4fv(info.daySun, 1, gDay.sun);
    if (gDay.on && info.dayLight >= 0) gl().uniform4fv(info.dayLight, 1, gDay.light);
    if (info.sunMatrix >= 0) {
        const float none[16] = {};
        gl().uniformMatrix4fv(info.sunMatrix, 1, GL_FALSE, scene.fresh ? scene.sunMap.matrix : none);
    }
    for (const Last& last : info.last) {
        const auto values = scene.values.find(last.name);
        const size_t each = size_t(parts(last.type));
        if (values == scene.values.end()) continue;
        for (size_t i = 0; i < last.to.size() && (i + 1) * each <= values->second.size(); ++i)
            if (last.to[i] >= 0) setFloats(last.to[i], last.type, &values->second[i * each]);
    }
}

void leaving() {
    if (!tScene.pending) return;
    if (!ready() || gl().currentContext() != tScene.context) {
        tScene.pending = false;
        return;
    }
    take();
}
void binding(unsigned framebuffer) {
    if (!tScene.pending || !ready()) return;
    GLint now = 0;
    {
        const Own own;
        now = integer(GL_DRAW_FRAMEBUFFER_BINDING);
    }
    if (GLuint(now) != framebuffer) leaving();
}
void frameEnd() {
    leaving();
    ++tScene.frame;
    std::lock_guard<std::mutex> lock(gMutex);
    if (!gDay.on) return;
    passTime(gDay);
    ++tScene.news;
}
}  // namespace scene

bool wantsScene() { return scene::wanted(); }
void leavingFramebuffer() {
    if (scene::wanted()) scene::leaving();
}
void bindingFramebuffer(unsigned target, unsigned name) {
    if (scene::wanted() && target != GL_READ_FRAMEBUFFER) scene::binding(name);
}
}  // namespace robian::shader_mods
