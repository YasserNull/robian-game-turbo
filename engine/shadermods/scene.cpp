#include "scene.h"
#include "drawing.h"
#include "journal.h"
#include "passes.h"
#include "shadows.h"
#include "shadermods.h"
#include "state.h"
#include <android/log.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <map>
#include <optional>
#include <set>

namespace robian::shader_mods {
namespace scene {
namespace {
std::atomic<bool> gWanted{false};

constexpr char kEnd[] = "//robian-scene-end", kDay[] = "//robian-day ", kSun[] = "//robian-sun-map ",
               kLast[] = "robian_last_", kCamera[] = "//robian-camera ", kWorld[] = "//robian-world",
               kCaster[] = "//robian-caster ";
constexpr int kColor = 0, kDepth = 1, kSunMap = 2, kShadows = 3;
const char* const kSamplers[kUnits] = {"robian_SceneColor", "robian_SceneDepth", "robian_SunMap", "robian_ShadowMap"};
constexpr size_t kPictures = 8;  // units below those, for the mods' own textures in the game's shaders

// A uniform robian_last_<name>, and the program's own <name> where it has one.
struct Last {
    std::string name;
    GLenum type = 0;
    std::vector<GLint> to, from;  // by element. The driver leaves out the last ones a shader does not use
};
struct Info {
    bool ends = false;
    bool reads = false;  // the picture of the world: it is taken after what draws with it
    bool gets = false;   // anything at all
    Ready ready;
    // The mods' own textures it samples, and what the passes made.
    std::vector<std::pair<GLint, std::string>> pictures;
    std::vector<Last> last;
    // The matrix of the camera, whole or in four columns. For the map of the sun also the way to the sun, and metres
    // above the camera.
    std::vector<GLint> matrix;
    GLint sun = -1;
    float above = 0;
    shadows::Caster caster;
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
Day gDay;                         // under gMutex
std::atomic<bool> gTimed{false};  // a shader of the game wants robian_Time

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
    shadows::State shadows;
    long asked = -100;        // the frame something that reads the shadows drew in last
    shadows::Caster casting;  // of the program in use
    double sunWay[3] = {};    // of the map of the sun, for the shadows of a mod without a day
    // The camera of the picture and of the one before, by their matrices. The last number of the place is 1 with one.
    float camera[16] = {}, inverse[16] = {}, lastCamera[16] = {}, place[4] = {};
    std::vector<std::string> pictures;  // of the mods' own textures: by unit, down from the first of the scene
    std::chrono::steady_clock::time_point began, was;
    float time[3] = {};  // seconds, those of the last frame, frames
};
// The game's thread for drawing has one context; the textures live and die with it.
thread_local Scene tScene;
thread_local std::optional<shadows::Onto> tOnto;  // around one draw of the game's

void resetFor(Scene& scene, EGLContext context) {
    const auto began = scene.began, was = scene.was;
    const std::array<float, 3> time = {scene.time[0], scene.time[1], scene.time[2]};
    const unsigned frame = scene.frame;
    scene = Scene{};  // the names of a context that is gone are gone with it
    scene.context = context;
    scene.began = began;
    scene.was = was;
    scene.frame = frame;
    std::copy(time.begin(), time.end(), scene.time);
    if (!version3()) {
        journal::once("scene: a context of OpenGL ES 2: no picture of the world in it");
        return;
    }
    // The last units: games count from the first.
    scene.firstUnit = integer(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) - kUnits;
    scene.usable = scene.firstUnit > 0;
    journal::once("scene: a context with %d texture units%s", scene.firstUnit + kUnits,
                  scene.usable ? "" : ", too few for the picture of the world");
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

// The camera |from| drew with, for the shaders: the picture that is there now was seen with it.
void keepCamera(Scene& scene, Program from, const Info& info) {
    float view[16] = {};
    for (size_t i = 0; i < info.matrix.size(); ++i) gl().getUniformfv(from, info.matrix[i], view + 4 * i);
    Matrix forward, back;
    std::copy(view, view + 16, forward.begin());
    if (info.matrix.empty() || !inverted(forward, back) || !(std::fabs(back[11]) > 1e-12)) {
        scene.place[3] = 0;
        return;
    }
    // After a menu there is no camera from before.
    std::copy(scene.place[3] > 0 && scene.frame - scene.taken < 3 ? scene.camera : view,
              (scene.place[3] > 0 && scene.frame - scene.taken < 3 ? scene.camera : view) + 16, scene.lastCamera);
    std::copy(view, view + 16, scene.camera);
    for (size_t i = 0; i < 16; ++i) scene.inverse[i] = float(back[i]);
    for (size_t i = 0; i < 3; ++i) scene.place[i] = float(back[8 + i] / back[11]);
    scene.place[3] = 1;
}

void drawSunMap(Scene& scene, Program from, const Info& info) {
    SunMap& map = scene.sunMap;
    if (map.failed || info.matrix.empty() || info.sun < 0) return;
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
    std::copy(sun, sun + 3, scene.sunWay);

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

// The map of the shadows, or one that shades nothing, on its unit.
void bindShadows() {
    Scene& scene = tScene;
    const int unit = scene.firstUnit + kShadows;
    const GLuint map = shadows::texture(scene.shadows, unit, scene.frame);
    gl().activeTexture(GLenum(GL_TEXTURE0 + unit));
    gl().bindTexture(GL_TEXTURE_2D, map);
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
    std::stable_partition(drew.begin(), drew.end(),
                          [](const auto& one) { return one.second.sun >= 0 && !one.second.matrix.empty(); });
    std::stable_partition(drew.begin(), drew.end(), [](const auto& one) { return !one.second.matrix.empty(); });
    if (drew.empty()) return;
    const Own own;
    GLint viewport[4] = {};
    gl().getIntegerv(GL_VIEWPORT, viewport);
    const GLint width = viewport[2], height = viewport[3];
    // Part of a framebuffer is a split screen or a map in a corner.
    if (viewport[0] || viewport[1] || width < 16 || height < 16) {
        journal::count(journal::Count::NotWhole);
        journal::once("scene: left out, the viewport is %d %d %dx%d", viewport[0], viewport[1], width, height);
        return;
    }
    // A mirror or a map with its own, smaller camera: not while the large one is drawn.
    const bool known = scene.color && scene.depth;
    if (known && scene.frame - scene.taken < 30 &&
        (long long)width * height * 10 < (long long)scene.width * scene.height * 8) {
        journal::count(journal::Count::SmallerCamera);
        journal::once("scene: left out, %dx%d is smaller than the world's %dx%d", width, height, scene.width,
                      scene.height);
        return;
    }
    // Something of the interface drawn as the world is, a present or a map, after the world and with a camera of its
    // own. In place of the world it would leave nothing to mirror and no shadows.
    if (known && scene.frame - scene.taken < 30 &&
        (float(uses) * 1.5f <= scene.usesTaken || flatCamera(drew.front().first, drew.front().second))) {
        scene.usesTaken *= 0.98f;  // a view with less in it is the world again after some frames
        if (!scene.toldSmall)
            log(ANDROID_LOG_INFO, "scene: leaves out a small picture after the world's (%d uses, not %.0f)", uses,
                scene.usesTaken);
        scene.toldSmall = true;
        journal::count(journal::Count::SmallPicture);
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
        done = copied(width, height, GL_COLOR_BUFFER_BIT, true,
                      {GL_RGBA8, GL_RGB8, GL_RGB565, GL_RGB10_A2, GL_R11F_G11F_B10F, GL_SRGB8_ALPHA8, GL_RGBA16F},
                      scene.colorFormat, scene.color, scene.firstUnit + kColor) &&
               copied(width, height, GL_DEPTH_BUFFER_BIT, false,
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
        keepCamera(scene, drew.front().first, drew.front().second);
        ++scene.generation;
        ++scene.news;
        scene.taken = scene.frame;
        scene.usesTaken = float(uses);
        scene.fresh = true;
        journal::count(journal::Count::Pictures);
        journal::once("scene: a picture of %dx%d is taken; its camera is %s", width, height,
                      scene.place[3] > 0 ? "known" : "unknown: no shader that draws in it says //robian-camera");
        drawSunMap(scene, drew.front().first, drew.front().second);
        if (scene.sunMap.points) {
            gl().activeTexture(GLenum(GL_TEXTURE0 + scene.firstUnit + kSunMap));
            gl().bindTexture(GL_TEXTURE_2D, scene.sunMap.shades[scene.sunMap.shown]);
        }
        bindShadows();
        for (int unit = 0; unit < kUnits; ++unit) gl().bindSampler(GLuint(scene.firstUnit + unit), 0);
        passes::draw({true, scene.color, scene.colorFormat, width, height, GLuint(draw), scene.firstUnit, scene.frame});
    } else {
        scene.usable = false;
    }
    gl().activeTexture(GLenum(active));
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(read));
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(draw));
}

// Binds what the mods' own textures and passes are now to the units the game's shaders have for them.
void bindPictures() {
    Scene& scene = tScene;
    if (scene.pictures.empty()) return;
    const Own own;
    const GLint active = integer(GL_ACTIVE_TEXTURE);
    for (size_t i = 0; i < scene.pictures.size(); ++i) {
        const int unit = scene.firstUnit - 1 - int(i);
        const GLuint picture = passes::texture(scene.pictures[i], unit);
        gl().activeTexture(GLenum(GL_TEXTURE0 + unit));
        gl().bindTexture(GL_TEXTURE_2D, picture);
        gl().bindSampler(GLuint(unit), 0);
    }
    gl().activeTexture(GLenum(active));
}

// To the program in use. Called with gMutex.
void giveReady(const Ready& to) {
    const Scene& scene = tScene;
    // Without a picture too: on unit 0 they would meet the game's own, and a draw with a sampler of another type
    // there is an error.
    for (int i = 0; i < kUnits; ++i)
        if (to.samplers[i] >= 0 && scene.firstUnit > 0) gl().uniform1i(to.samplers[i], scene.firstUnit + i);
    const float size[4] = {float(scene.width), float(scene.height), scene.fresh ? 1.f : 0.f,
                           float(scene.generation % 64)};
    if (to.size >= 0) gl().uniform4fv(to.size, 1, size);
    if (gDay.on && to.sun >= 0) gl().uniform4fv(to.sun, 1, gDay.sun);
    if (gDay.on && to.light >= 0) gl().uniform4fv(to.light, 1, gDay.light);
    const float none[16] = {};
    const auto matrix = [&](GLint location, const float* value) {
        if (location >= 0) gl().uniformMatrix4fv(location, 1, GL_FALSE, scene.fresh ? value : none);
    };
    matrix(to.sunMatrix, scene.sunMap.matrix);
    if (to.shadowMatrix >= 0)
        gl().uniformMatrix4fv(to.shadowMatrix, 1, GL_FALSE,
                              scene.shadows.frame == scene.frame ? scene.shadows.matrix : none);
    matrix(to.camera, scene.camera);
    matrix(to.inverse, scene.inverse);
    matrix(to.lastCamera, scene.lastCamera);
    if (to.place >= 0) gl().uniform4fv(to.place, 1, scene.fresh ? scene.place : none);
    if (to.time >= 0) gl().uniform3fv(to.time, 1, scene.time);
}
}  // namespace

Ready readyIn(Program program) {
    const auto at = [&](const char* name) { return gl().getUniformLocation(program, name); };
    Ready found;
    for (int i = 0; i < kUnits; ++i) found.samplers[i] = at(kSamplers[i]);
    found.size = at("robian_SceneSize");
    found.sunMatrix = at("robian_SunMatrix");
    found.shadowMatrix = at("robian_ShadowMatrix");
    found.sun = at("robian_Sun");
    found.light = at("robian_Light");
    found.camera = at("robian_Camera");
    found.inverse = at("robian_CameraInverse");
    found.lastCamera = at("robian_LastCamera");
    found.place = at("robian_CameraPlace");
    found.time = at("robian_Time");
    return found;
}
void give(const Ready& to) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (const EGLContext context = gl().currentContext(); context != tScene.context) resetFor(tScene, context);
    if (to.samplers[kShadows] >= 0) tScene.asked = long(tScene.frame);
    giveReady(to);
}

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
            if (info.sun < 0 || info.matrix.empty())
                log(ANDROID_LOG_WARN, "scene: program %u has no matrix %s and direction %s for the map of the sun",
                    program, camera, sun);
        } else {
            log(ANDROID_LOG_WARN, "scene: \"%s%s\" is not a matrix, a direction and a height", kSun, line.c_str());
        }
    }
    if (const size_t at = source.find(kCamera); at != std::string::npos && info.matrix.empty()) {
        const size_t name = at + sizeof(kCamera) - 1;
        const std::string camera = source.substr(name, source.find_first_of(" \r\n", name) - name);
        info.matrix = matrixIn(program, camera);
        if (info.matrix.empty())
            log(ANDROID_LOG_WARN, "scene: program %u has no matrix %s for the camera", program, camera.c_str());
    }
    if (const size_t at = source.find(kCaster); at != std::string::npos) {
        char camera[128] = {};
        const std::string line =
            source.substr(at + sizeof(kCaster) - 1, source.find('\n', at) - at - sizeof(kCaster) + 1);
        if (std::sscanf(line.c_str(), "%127s %f", camera, &info.caster.reach) == 2 && info.caster.reach >= 1 &&
            info.caster.reach <= 500) {
            info.caster.matrix = matrixIn(program, camera);
            if (info.caster.matrix.empty())
                log(ANDROID_LOG_WARN, "shadows: program %u has no matrix %s, so it casts none", program, camera);
        } else {
            log(ANDROID_LOG_WARN, "shadows: \"%s%s\" is not a matrix and 1 to 500 metres", kCaster, line.c_str());
        }
    }
    info.ready = readyIn(program);
    if (info.ready.time >= 0) gTimed.store(true, std::memory_order_release);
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
        if (last.type == GL_SAMPLER_2D && passes::known(last.name)) {
            info.pictures.emplace_back(gl().getUniformLocation(program, last.name.c_str()), last.name);
            continue;
        }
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
    info.reads =
        info.ready.scene() || !info.last.empty() || !info.matrix.empty() || source.find(kWorld) != std::string::npos;
    info.gets = info.reads || info.ready.time >= 0 || !info.pictures.empty() || !info.caster.matrix.empty();
    if (journal::on()) {
        std::string has = info.ends ? ", ends the world" : "";
        for (int i = 0; i < kUnits; ++i)
            if (info.ready.samplers[i] >= 0) has += std::string(", reads ") + kSamplers[i];
        if (!info.matrix.empty()) has += ", says where the camera is";
        if (info.sun >= 0) has += ", says where the sun is";
        if (!info.caster.matrix.empty()) has += ", casts shadows";
        if (!info.pictures.empty()) has += ", reads textures or passes of a mod";
        journal::detail("program %u, changed by mods: %s", program,
                        has.empty() ? "nothing of the scene" : has.c_str() + 2);
    }
    std::lock_guard<std::mutex> lock(gMutex);
    if (info.ends || info.gets)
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
    tScene.casting.matrix.clear();
    const auto found = gInfos.find(program);
    if (found == gInfos.end() || !found->second.gets || !ready()) return;
    Info& info = found->second;
    Scene& scene = tScene;
    if (const EGLContext context = gl().currentContext(); context != scene.context) resetFor(scene, context);
    // Uniforms are the program's: a game that draws with it from two threads has one last frame.
    if (scene.fresh && (!scene.usable || scene.frame - scene.taken > 2)) {
        scene.fresh = false;  // a menu was in between
        ++scene.generation;
        ++scene.news;
    }
    scene.casting = info.caster;
    if (info.ready.samplers[kShadows] >= 0) scene.asked = long(scene.frame);
    if (info.reads) {
        scene.pending = scene.usable;
        ++scene.uses;
        if (scene.pending && (scene.drew.empty() || scene.drew.front() != program)) {
            scene.drew.erase(std::remove(scene.drew.begin(), scene.drew.end(), program), scene.drew.end());
            scene.drew.insert(scene.drew.begin(), program);
        }
    }
    if (info.given == scene.news + 1) return;
    info.given = scene.news + 1;
    const render_log::Mute mute;
    giveReady(info.ready);
    for (const auto& [location, name] : info.pictures) {
        auto at = std::find(scene.pictures.begin(), scene.pictures.end(), name);
        if (at == scene.pictures.end() && scene.usable && scene.pictures.size() < kPictures &&
            scene.firstUnit > int(scene.pictures.size()) + 1) {
            scene.pictures.push_back(name);
            bindPictures();
            at = scene.pictures.end() - 1;
        }
        // A unit of its own without a place too, as for the scene's.
        if (scene.firstUnit > 0)
            gl().uniform1i(location, at == scene.pictures.end()
                                         ? scene.firstUnit
                                         : scene.firstUnit - 1 - int(at - scene.pictures.begin()));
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
bool beginCast() {
    using journal::Count;
    Scene& scene = tScene;
    journal::count(Count::Draws);
    if (scene.casting.matrix.empty()) return false;
    journal::count(Count::CasterDraws);
    if (!scene.usable || !ready() || gl().currentContext() != scene.context) {
        journal::count(Count::NoPicture);
        return false;
    }
    // Nothing reads them: a setting turned them off.
    if (long(scene.frame) - scene.asked > 2) {
        journal::count(Count::NobodyReads);
        return false;
    }
    const Own own;
    // The first of a frame lays the map out, around the camera of the picture before.
    if (scene.shadows.frame != scene.frame) {
        if (!(scene.place[3] > 0)) {
            journal::count(Count::NoCamera);
            return false;
        }
        shadows::View view;
        for (int i = 0; i < 3; ++i) {
            view.eye[i] = scene.place[i];
            view.ahead[i] = scene.camera[3 + 4 * i];
            view.sun[i] = scene.sunWay[i];
        }
        {
            std::lock_guard<std::mutex> lock(gMutex);
            if (gDay.on) std::copy(gDay.light, gDay.light + 3, view.sun);
        }
        if (!shadows::begin(scene.shadows, scene.firstUnit + kShadows, view, scene.casting.reach, scene.frame)) {
            journal::count(Count::NoSun);
            journal::once("shadows: no map from the sun %.1f %.1f %.1f", view.sun[0], view.sun[1], view.sun[2]);
            return false;
        }
        if (!scene.shadows.told)
            log(ANDROID_LOG_INFO, "shadows: drawn from the sun, %.0f metres around", scene.casting.reach);
        scene.shadows.told = true;
    }
    tOnto.emplace(scene.shadows, scene.casting);
    if (*tOnto) {
        journal::count(Count::Cast);
        return true;
    }
    tOnto.reset();
    return false;
}
void endCast() {
    const Own own;
    tOnto.reset();
}
unsigned frames() { return tScene.frame; }
void bindPicturesAgain() {
    if (!tScene.pictures.empty() && ready() && gl().currentContext() == tScene.context) bindPictures();
}

void report() {
    const Scene& scene = tScene;
    std::lock_guard<std::mutex> lock(gMutex);
    journal::detail("now: %zu programs know the scene; the picture is %s; camera %s; map of the sun %s; shadows %s",
                    gInfos.size(), scene.fresh ? "there" : "not there", scene.place[3] > 0 ? "known" : "unknown",
                    scene.sunMap.matrix[15] != 0 ? "made" : "not made",
                    scene.asked >= 0 && long(scene.frame) - scene.asked <= 2 ? "read by a shader" : "read by nothing");
    if (gDay.on)
        journal::detail("now: hour %.1f, the light comes from %.2f %.2f %.2f (%s)", gDay.hour, gDay.light[0],
                        gDay.light[1], gDay.light[2], gDay.light[3] > 0 ? "sun" : "moon");
    else
        journal::detail("now: no day of a mod: the sun is the game's own %.2f %.2f %.2f", scene.sunWay[0],
                        scene.sunWay[1], scene.sunWay[2]);
}

void frameEnd() {
    leaving();
    Scene& scene = tScene;
    ++scene.frame;
    const auto now = std::chrono::steady_clock::now();
    if (scene.frame == 1) scene.began = scene.was = now;
    // An hour of them: more would leave a float no room for small steps.
    scene.time[0] = float(std::fmod(std::chrono::duration<double>(now - scene.began).count(), 3600));
    scene.time[1] = std::min(float(std::chrono::duration<double>(now - scene.was).count()), 0.25f);
    scene.time[2] = float(scene.frame % 65536);
    scene.was = now;
    bindPicturesAgain();  // a game may use every unit there is
    if (gTimed.load(std::memory_order_acquire)) ++scene.news;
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
