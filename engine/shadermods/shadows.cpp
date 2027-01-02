#include "shadows.h"
#include "journal.h"
#include "shadermods.h"
#include "state.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>

namespace robian::shader_mods::shadows {
namespace {
constexpr int kSize = 2048;  // texels a side

double dot(const double a[3], const double b[3]) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
bool unit(double v[3]) {
    const double length = std::sqrt(dot(v, v));
    if (length < 1e-6) return false;
    for (int i = 0; i < 3; ++i) v[i] /= length;
    return true;
}

// A depth texture that shaders compare with, left bound to |at|.
GLuint depths(int at, int size) {
    const GLuint made = robian::shader_mods::texture(at, GL_DEPTH_COMPONENT24, size, size, false);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    return made;
}

// A new map of |size| with its framebuffer, emptied. |framebuffer| is left bound.
bool make(int at, int size, GLuint& texture, GLuint& framebuffer) {
    texture = depths(at, size);
    gl().genFramebuffers(1, &framebuffer);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
    gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, texture, 0);
    const GLenum colour = GL_NONE;
    gl().drawBuffers(1, &colour);
    return gl().checkFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
}

void clear() {
    const float far = 1;
    const Switched scissor(GL_SCISSOR_TEST, false);
    const GLint mask = integer(GL_DEPTH_WRITEMASK);
    gl().depthMask(GL_TRUE);
    gl().clearBufferfv(GL_DEPTH, 0, &far);
    gl().depthMask(GLboolean(mask));
}
}  // namespace

bool begin(State& state, int at, const View& view, float reach, unsigned frame) {
    if (state.failed) return false;
    double sun[3] = {view.sun[0], view.sun[1], view.sun[2]};
    double ahead[3] = {view.ahead[0], 0, view.ahead[2]};
    // Under the ground there is no sun.
    if (!unit(sun) || sun[1] < 0.03) return false;
    if (!unit(ahead)) ahead[0] = ahead[1] = ahead[2] = 0;
    // Across and up in the map: two ways square to the sun.
    const bool above = sun[1] > 0.99;
    double x[3] = {above ? 0 : sun[2], above ? -sun[2] : 0, above ? sun[1] : -sun[0]};
    unit(x);
    const double y[3] = {sun[1] * x[2] - sun[2] * x[1], sun[2] * x[0] - sun[0] * x[2], sun[0] * x[1] - sun[1] * x[0]};
    // More of the map ahead of the camera than behind it
    double middle[3];
    for (int i = 0; i < 3; ++i) middle[i] = view.eye[i] + ahead[i] * reach * 0.6;
    // It moves by whole texels, so that the edges of shadows do not crawl.
    const double texel = 2.0 * reach / kSize, deep = std::max(200.0, 4.0 * reach);
    const double across = std::round(dot(x, middle) / texel) * texel, up = std::round(dot(y, middle) / texel) * texel;
    float* m = state.light;
    for (int i = 0; i < 3; ++i) {
        m[i * 4] = float(x[i] / reach);
        m[i * 4 + 1] = float(y[i] / reach);
        m[i * 4 + 2] = float(-sun[i] / deep);
        m[i * 4 + 3] = 0;
    }
    m[12] = float(-across / reach);
    m[13] = float(-up / reach);
    m[14] = float(dot(sun, middle) / deep);
    m[15] = 1;
    for (int i = 0; i < 16; ++i) state.matrix[i] = m[i] * (i % 4 == 3 ? 1.f : 0.5f);
    for (int row = 0; row < 3; ++row) state.matrix[12 + row] += 0.5f;

    const GLint drawn = integer(GL_DRAW_FRAMEBUFFER_BINDING), active = integer(GL_ACTIVE_TEXTURE);
    if (!state.map && !make(at, kSize, state.map, state.framebuffer)) {
        state.failed = true;
        log(ANDROID_LOG_ERROR, "shadows: the driver refuses a map of %d", kSize);
    } else {
        gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, state.framebuffer);
        clear();
        state.frame = frame;
    }
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(drawn));
    gl().activeTexture(GLenum(active));
    return !state.failed;
}

GLuint texture(State& state, int at, unsigned frame) {
    if (state.map && state.frame == frame) return state.map;
    if (!state.none) {
        const GLint drawn = integer(GL_DRAW_FRAMEBUFFER_BINDING);
        GLuint framebuffer = 0;
        make(at, 1, state.none, framebuffer);
        clear();
        gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(drawn));
        gl().deleteFramebuffers(1, &framebuffer);
    }
    return state.none;
}

Onto::Onto(State& state, const Caster& caster) : caster_(caster) {
    // Skies, glass and smoke write no depth: they cast nothing.
    if (!gl().isEnabled(GL_DEPTH_TEST) || !integer(GL_DEPTH_WRITEMASK) || integer(GL_TRANSFORM_FEEDBACK_ACTIVE)) {
        journal::count(journal::Count::NoDepth);
        return;
    }
    const GLuint program = GLuint(integer(GL_CURRENT_PROGRAM));
    for (size_t i = 0; i < caster.matrix.size(); ++i) gl().getUniformfv(program, caster.matrix[i], camera_ + 4 * i);
    // A camera without perspective is the interface's, or the game's own sun.
    if (camera_[3] == 0 && camera_[7] == 0 && camera_[11] == 0) {
        journal::count(journal::Count::FlatCamera);
        return;
    }
    framebuffer_ = integer(GL_DRAW_FRAMEBUFFER_BINDING);
    function_ = integer(GL_DEPTH_FUNC);
    gl().getIntegerv(GL_VIEWPORT, viewport_);
    gl().getIntegerv(GL_COLOR_WRITEMASK, mask_);
    gl().getFloatv(GL_POLYGON_OFFSET_FACTOR, &factor_);
    gl().getFloatv(GL_POLYGON_OFFSET_UNITS, &units_);
    stencil_.emplace(GL_STENCIL_TEST, false);
    scissor_.emplace(GL_SCISSOR_TEST, false);
    // A thin thing has to cast from whichever side the sun is on.
    cull_.emplace(GL_CULL_FACE, false);
    offset_.emplace(GL_POLYGON_OFFSET_FILL, true);
    gl().polygonOffset(1.5f, 4.f);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, state.framebuffer);
    gl().viewport(0, 0, kSize, kSize);
    gl().colorMask(GL_FALSE, GL_FALSE, GL_FALSE, GL_FALSE);
    gl().depthFunc(GL_LESS);
    put(state.light);
    on_ = true;
}

Onto::~Onto() {
    if (!on_) return;
    put(camera_);
    gl().depthFunc(GLenum(function_));
    gl().colorMask(GLboolean(mask_[0]), GLboolean(mask_[1]), GLboolean(mask_[2]), GLboolean(mask_[3]));
    gl().viewport(viewport_[0], viewport_[1], viewport_[2], viewport_[3]);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(framebuffer_));
    gl().polygonOffset(factor_, units_);
}

void Onto::put(const float* matrix) {
    if (caster_.matrix.size() == 1)
        gl().uniformMatrix4fv(caster_.matrix[0], 1, GL_FALSE, matrix);
    else
        for (size_t i = 0; i < caster_.matrix.size(); ++i) gl().uniform4fv(caster_.matrix[i], 1, matrix + 4 * i);
}

}  // namespace robian::shader_mods::shadows
