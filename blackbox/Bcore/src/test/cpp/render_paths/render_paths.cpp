// Host check of the engine's effects on every render path: the same picture goes
// through GLES windows of each format, Vulkan swapchains of each format and the
// frame generation presenter, and each result is compared with the reference.
#include "effects.h"
#include "../scenecapture/vulkan.h"
#include "../renderlog/renderlog.h"
#include "internal.h"
#include <android/log.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <vulkan/vulkan.h>
#include <X11/Xlib.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <string>
#include <vector>
#include <time.h>

// What the rest of the engine provides.
void installVirtualPresentationHooks() {}
void initializeVirtualShortHooks() {}
void* virtualScreenProc(const char*, void* resolved) { return resolved; }
namespace virtual_texture {
VkResult createDevice(PFN_vkCreateDevice o, VkPhysicalDevice p, const VkDeviceCreateInfo* i, const VkAllocationCallbacks* a, VkDevice* d) { return o(p, i, a, d); }
void deviceDestroyed(VkDevice) {}
}
namespace virtual_msaa { void deviceCreated(VkPhysicalDevice, VkDevice) {} void deviceDestroyed(VkDevice) {} }
namespace robian::scene_capture {
VkResult createDevice(CreateDevice next, PFN_vkCreateDevice create, VkPhysicalDevice physical, const VkDeviceCreateInfo* info,
                      const VkAllocationCallbacks* allocator, VkDevice* out) { return next(create, physical, info, allocator, out); }
void destroySwapchain(VkSwapchainKHR) {}
void destroyDevice(VkDevice) {}
}
namespace robian::render_log { Mute::Mute() {} Mute::~Mute() {} }
framegen::Pacing gPacing{2, 60.f, 0};
namespace framegen { Pacing pacing() { return gPacing; } void notifyGenerated() {} void markPresenterThread() {}
int64_t nowNs() { return 0; } bool onPresenterThread() { return true; } }

constexpr int W = 256, H = 128;
struct Rgb { float r, g, b; };
int failures = 0;
// The engine's clock (the build wraps clock_gettime), so results do not depend on this machine's speed.
int64_t gClock = 1000000000;
extern "C" int __wrap_clock_gettime(clockid_t, timespec* t) { t->tv_sec = gClock / 1000000000; t->tv_nsec = gClock % 1000000000; return 0; }
void report(const std::string& name, double worst, double limit, const std::string& note = "") {
    const bool ok = worst <= limit;
    failures += !ok;
    printf("[%s] %-58s worst difference %6.2f / 255 (limit %.1f) %s\n", ok ? " OK " : "FAIL", name.c_str(), worst, limit, note.c_str());
    if (!ok && !stubLog().empty()) printf("       log: %s", stubLog().c_str());
    fflush(stdout);
}
// The test picture, row 0 at the top: ramps of every channel, dark ones included.
Rgb pattern(int x, int y, int shift = 0) {
    const float u = float((x + shift) % W) / float(W - 1);
    switch (y * 4 / H) {
        case 0: return {u, 0.25f, 1.f - u};
        case 1: return {u * 0.12f, u * 0.12f, u * 0.12f};   // dark: where 8-bit linear bands
        case 2: return {0.8f, u, 0.1f};
        default: return {u, u, 1.f};
    }
}
unsigned char byte(float v) { return (unsigned char)std::lround(std::clamp(v, 0.f, 1.f) * 255.f); }
std::vector<unsigned char> picture(int shift = 0) {
    std::vector<unsigned char> p(W * H * 4);
    for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
        const Rgb c = pattern(x, y, shift);
        unsigned char* o = &p[(y * W + x) * 4];
        o[0] = byte(c.r); o[1] = byte(c.g); o[2] = byte(c.b); o[3] = 255;
    }
    return p;
}
// The reference: colorCorrect() of effects/color_shaders.h, on the values the display gets.
Rgb hsl(Rgb c) {
    const float high = std::max({c.r, c.g, c.b}), low = std::min({c.r, c.g, c.b});
    const float light = (high + low) * .5f, chroma = high - low;
    if (chroma <= 0.f) return {0.f, 0.f, light};
    float hue = high == c.r ? (c.g - c.b) / chroma : high == c.g ? (c.b - c.r) / chroma + 2.f : (c.r - c.g) / chroma + 4.f;
    hue /= 6.f;
    return {hue - std::floor(hue), chroma / std::max(1.f - std::fabs(2.f * light - 1.f), 1e-4f), light};
}
Rgb rgb(Rgb h) {
    const auto one = [&](float n) {
        const float k = std::clamp(std::fabs(std::fmod(h.r * 6.f + n, 6.f) - 3.f) - 1.f, 0.f, 1.f);
        return h.b + h.g * (k - .5f) * (1.f - std::fabs(2.f * h.b - 1.f));
    };
    return {one(0.f), one(4.f), one(2.f)};
}
Rgb corrected(Rgb c, const virtual_blur::Settings& s) {
    const auto& f = s.color;
    const float* k = f.correction;
    const float* t = f.tone;
    const auto luma = [](Rgb v) { return 0.2126f * v.r + 0.7152f * v.g + 0.0722f * v.b; };
    const auto clamp01 = [](float v) { return std::clamp(v, 0.f, 1.f); };
    if (t[0] != 0.f || t[1] != 0.f || t[2] != 0.f) {
        c = {(c.r - .5f) * (1.f + t[0]) + .5f, (c.g - .5f) * (1.f + t[0]) + .5f, (c.b - .5f) * (1.f + t[0]) + .5f};
        const float l = clamp01(luma(c));
        const float lift = t[1] * .25f * (1.f - l) * (1.f - l) + t[2] * .25f * l * l;
        c = {clamp01(c.r + lift), clamp01(c.g + lift), clamp01(c.b + lift)};
    }
    if (f.bands[19] > .5f) {
        Rgb h = hsl(c);
        float hue = f.bands[18] * .5f, saturation = 0.f, lightness = 0.f;
        for (int i = 0; i < 6; ++i) {
            float away = h.r - float(i) / 6.f + .5f;
            away = std::fabs(away - std::floor(away) - .5f);
            const float share = std::max(0.f, 1.f - away * 6.f) * h.g;
            hue += share * f.bands[i] / 12.f;
            saturation += share * f.bands[i + 6];
            lightness += share * f.bands[i + 12];
        }
        hue += h.r;
        c = rgb({hue - std::floor(hue), clamp01(h.g * (1.f + saturation)), clamp01(h.b + lightness * .25f)});
    }
    float amount = k[3];
    if (t[3] != 0.f) amount *= 1.f + t[3] * (1.f - (std::max({c.r, c.g, c.b}) - std::min({c.r, c.g, c.b})));
    const float l = luma(c);
    return {clamp01((l + (c.r - l) * amount) * k[0]), clamp01((l + (c.g - l) * amount) * k[1]), clamp01((l + (c.b - l) * amount) * k[2])};
}
double compare(const std::vector<unsigned char>& got, const virtual_blur::Settings& s, bool bottomFirst, bool bgra, bool correct = true, int border = 0) {
    double worst = 0;
    for (int y = border; y < H - border; ++y) for (int x = border; x < W - border; ++x) {
        const Rgb source = pattern(x, y);
        const Rgb want = correct ? corrected({byte(source.r) / 255.f, byte(source.g) / 255.f, byte(source.b) / 255.f}, s) : source;
        const unsigned char* g = &got[((bottomFirst ? H - 1 - y : y) * W + x) * 4];
        worst = std::max({worst, std::fabs(double(g[bgra ? 2 : 0]) - want.r * 255.0), std::fabs(double(g[1]) - want.g * 255.0),
                          std::fabs(double(g[bgra ? 0 : 2]) - want.b * 255.0)});
    }
    return worst;
}
virtual_blur::Settings color() {
    virtual_blur::Settings s;
    virtual_blur::ColorFilterValues values;
    values.red = 128; values.green = 230; values.saturation = 40;
    s.color = virtual_blur::colorFilter(values);
    return s;
}
// Every filter. Unlike color() it does not commute with blending, so it is
// checked only where the correction is the last step.
virtual_blur::Settings filters() {
    virtual_blur::Settings s;
    virtual_blur::ColorFilterValues values;
    values.red = 128; values.green = 230; values.saturation = 70;
    values.exposure = 10; values.contrast = 15; values.vibrance = 20; values.temperature = -15; values.tint = 10;
    values.shadows = 20; values.highlights = -20; values.hue = 20;
    values.bands[0] = 40; values.bands[8] = -30; values.bands[16] = 25;
    s.color = virtual_blur::colorFilter(values);
    return s;
}

// ---- GLES ----
// Pbuffers on Mesa's surfaceless display; real windows, for the sRGB and
// multisampled ones pbuffers do not have, on an X server (Xvfb).
EGLDisplay display = EGL_NO_DISPLAY, pbuffers = EGL_NO_DISPLAY, windows = EGL_NO_DISPLAY;
Display* x11 = nullptr;
struct GlWindow {
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    bool open(int r, int g, int b, int a, int samples, bool srgb, int client) {
        const bool onScreen = srgb || samples > 0;
        display = onScreen ? windows : pbuffers;
        if (!display) return false;
        const EGLint want[] = {EGL_SURFACE_TYPE, onScreen ? EGL_WINDOW_BIT : EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR | EGL_OPENGL_ES2_BIT,
                               EGL_RED_SIZE, r, EGL_GREEN_SIZE, g, EGL_BLUE_SIZE, b, EGL_ALPHA_SIZE, a, EGL_SAMPLES, samples, EGL_NONE};
        EGLConfig configs[256]; EGLint count = 0;
        eglChooseConfig(display, want, configs, 256, &count);
        for (int i = 0; i < count; ++i) {
            const auto get = [&](EGLint name) { EGLint v = 0; eglGetConfigAttrib(display, configs[i], name, &v); return v; };
            if (get(EGL_RED_SIZE) != r || get(EGL_GREEN_SIZE) != g || get(EGL_BLUE_SIZE) != b || get(EGL_ALPHA_SIZE) != a || get(EGL_SAMPLES) != samples) continue;
            const EGLint size[] = {EGL_WIDTH, W, EGL_HEIGHT, H, srgb ? EGL_GL_COLORSPACE_KHR : EGL_NONE, EGL_GL_COLORSPACE_SRGB_KHR, EGL_NONE};
            surface = !onScreen ? eglCreatePbufferSurface(display, configs[i], size)
                                : eglCreateWindowSurface(display, configs[i], XCreateSimpleWindow(x11, DefaultRootWindow(x11), 0, 0, W, H, 0, 0, 0), size + 4);
            const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, client, EGL_NONE};
            context = eglCreateContext(display, configs[i], EGL_NO_CONTEXT, version);
            if (surface && context && eglMakeCurrent(display, surface, surface, context)) return true;
            close();
        }
        return false;
    }
    void close() {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface) eglDestroySurface(display, surface);
        if (context) eglDestroyContext(display, context);
        surface = EGL_NO_SURFACE; context = EGL_NO_CONTEXT;
    }
};
GLuint simpleProgram(const char* fragment) {
    const char* vertex = "#version 300 es\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.0-1.0,0,1);}";
    GLuint p = glCreateProgram();
    for (auto [kind, source] : {std::pair<GLenum, const char*>{GL_VERTEX_SHADER, vertex}, {GL_FRAGMENT_SHADER, fragment}}) {
        GLuint s = glCreateShader(kind); glShaderSource(s, 1, &source, nullptr); glCompileShader(s); glAttachShader(p, s); glDeleteShader(s);
    }
    glLinkProgram(p);
    return p;
}
// The game's frame: the picture drawn over the window. An sRGB window encodes, so its game writes linear light.
void drawPicture(bool srgb, int shift = 0) {
    static const char* fragment = "#version 300 es\nprecision highp float;uniform sampler2D t;uniform int linear;out vec4 c;"
        "uniform int shift;void main(){vec4 v=texelFetch(t,ivec2((int(gl_FragCoord.x)+shift)&255,float(textureSize(t,0).y)-gl_FragCoord.y),0);"
        "vec3 l=mix(v.rgb/12.92,pow((v.rgb+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),v.rgb));c=vec4(linear!=0?l:v.rgb,1.0);}";
    GLuint t = 0, vao = 0, p = simpleProgram(fragment);
    glGenTextures(1, &t); glBindTexture(GL_TEXTURE_2D, t);
    const auto pixels = picture();
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST); glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glGenVertexArrays(1, &vao); glBindVertexArray(vao);
    glDisable(GL_DITHER);
    glUseProgram(p); glUniform1i(glGetUniformLocation(p, "linear"), srgb); glUniform1i(glGetUniformLocation(p, "shift"), shift); glViewport(0, 0, W, H);
    glDrawArrays(GL_TRIANGLES, 0, 3);
    glUseProgram(0); glBindVertexArray(0); glBindTexture(GL_TEXTURE_2D, 0);
    glDeleteProgram(p); glDeleteVertexArrays(1, &vao); glDeleteTextures(1, &t);
}
std::vector<unsigned char> readWindow(bool tenBits, bool multisampled) {
    std::vector<unsigned char> out(W * H * 4);
    GLuint fbo = 0, rb = 0;
    if (multisampled) {
        glGenFramebuffers(1, &fbo); glGenRenderbuffers(1, &rb); glBindRenderbuffer(GL_RENDERBUFFER, rb);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, W, H); glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, rb);
        glBlitFramebuffer(0, 0, W, H, 0, 0, W, H, GL_COLOR_BUFFER_BIT, GL_NEAREST);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    }
    if (tenBits) {
        std::vector<uint32_t> raw(W * H);
        glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, raw.data());
        for (int i = 0; i < W * H; ++i) for (int k = 0; k < 3; ++k) out[i * 4 + k] = byte(float((raw[i] >> (10 * k)) & 1023) / 1023.f);
    } else glReadPixels(0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, out.data());
    if (multisampled) { glBindFramebuffer(GL_FRAMEBUFFER, 0); glDeleteFramebuffers(1, &fbo); glDeleteRenderbuffers(1, &rb); }
    return out;
}
// The game may leave anything behind; an effect must neither trip over it nor change it.
struct Leftovers {
    void make() { glEnable(GL_SCISSOR_TEST); glScissor(3, 3, 5, 5); glEnable(GL_BLEND); glColorMask(GL_TRUE, GL_FALSE, GL_TRUE, GL_TRUE); glActiveTexture(GL_TEXTURE3); glEnable(GLenum(0x7777)); }
    bool kept() {
        GLboolean mask[4]; GLint unit = 0; glGetBooleanv(GL_COLOR_WRITEMASK, mask); glGetIntegerv(GL_ACTIVE_TEXTURE, &unit);
        return glIsEnabled(GL_SCISSOR_TEST) && glIsEnabled(GL_BLEND) && !mask[1] && unit == GL_TEXTURE3;
    }
};
void glesWindow(const char* name, int r, int g, int b, int a, int samples, bool srgb, int client, double limit, bool leftovers = false,
                const virtual_blur::Settings& settings = color()) {
    stubLog().clear();
    GlWindow window;
    if (!window.open(r, g, b, a, samples, srgb, client)) { printf("[skip] %s: no such config here\n", name); return; }
    virtual_blur::configureSettings(settings);
    double worst = 0; bool kept = true;
    for (int frame = 0; frame < 3; ++frame) {
        glDisable(GL_SCISSOR_TEST); glDisable(GL_BLEND); glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE); glActiveTexture(GL_TEXTURE0);
        drawPicture(srgb);
        Leftovers state; if (leftovers) state.make();
        virtual_blur::drawColorCorrectionGles(display, window.surface, false);
        kept = kept && (!leftovers || state.kept());
        while (glGetError()) {}
        worst = std::max(worst, compare(readWindow(r == 10, samples > 0), settings, true, false));
    }
    if (!kept) { ++failures; printf("[FAIL] %s: the game's GL state was changed\n", name); }
    report(name, worst, limit);
    virtual_blur::releaseSurface(display, window.surface); virtual_blur::releaseContext(window.context);
    window.close();
}

// Every other effect, on a picture that stands still (|shift| 0: it must come out
// as it went in, or, limit -1, as from an RGBA8 window) or moves.
struct Effect { const char* name; bool blur; int scale; float blend; int antiAlias, upscale; double limit; } effects[] = {
    {"no effect", false, 1, 0.f, 0, 0, 0.0},
    {"motion blur", true, 1, 0.f, 0, 0, 1.0}, {"motion blur, history at 1/2", true, 2, 0.f, 0, 0, 1.0}, {"frame blending", false, 1, 1.f, 0, 0, 1.0},
    {"FXAA", false, 1, 0.f, 1, 0, -1}, {"SMAA", false, 1, 0.f, 2, 0, -1}, {"SGSR", false, 1, 0.f, 0, 1, -1},
    {"SGSR quality with SMAA", false, 1, 0.f, 2, 2, -1}, {"nearest with FXAA", false, 1, 0.f, 1, 3, -1}};
double difference(const std::vector<unsigned char>& a, const std::vector<unsigned char>& b) {
    double worst = 0;
    for (size_t i = 0; i < a.size(); ++i) if (i % 4 != 3) worst = std::max(worst, std::fabs(double(a[i]) - double(b[i])));
    return worst;
}
std::vector<unsigned char> runEffect(GlWindow& window, const Effect& e, bool srgb, int shift, bool tenBits, bool multisampled) {
    virtual_blur::Settings s; s.scale = e.scale; s.frameBlend = e.blend; s.displayHz = e.blend > 0.f ? 30.f : 0.f; s.antiAliasing = e.antiAlias;
    virtual_blur::configure(e.blur); virtual_blur::configureSettings(s);
    for (int frame = 0; frame < 4; ++frame) {
        drawPicture(srgb, shift * frame);
        gClock += 16666667;
        while (glGetError()) {}
        if (e.upscale && !virtual_blur::drawUpscaleGles(display, window.surface, W / 2, H / 2, e.upscale, false)) printf("upscale refused\n");
        if (e.antiAlias && !e.upscale) virtual_blur::drawAntiAliasGles(display, window.surface, false);
        virtual_blur::drawFrameBlendGles(display, window.surface, false, 8333333);
        virtual_blur::drawGles(display, window.surface, 16666667);
        if (const GLenum error = glGetError()) { ++failures; printf("[FAIL] %s left GL error 0x%x\n", e.name, error); }
    }
    auto out = readWindow(tenBits, multisampled);
    virtual_blur::releaseSurface(display, window.surface);
    virtual_blur::configure(false);
    return out;
}
void glesEffects(const char* name, int r, int g, int b, int a, int samples, bool srgb, double extra = 0.0) {
    GlWindow window;
    if (!window.open(r, g, b, a, samples, srgb, 3)) { printf("[skip] %s: no such config here\n", name); return; }
    static std::vector<std::vector<unsigned char>> plain;  // RGBA8's results
    const bool first = plain.empty();
    std::vector<unsigned char> still;
    for (size_t i = 0; i < std::size(effects); ++i) {
        const Effect& e = effects[i];
        stubLog().clear();
        const auto got = runEffect(window, e, srgb, 0, r == 10, samples > 0);
        if (first) plain.push_back(got);
        if (i == 0) still = got;
        const bool refused = stubLog().find("unavailable") != std::string::npos || stubLog().find("ailed") != std::string::npos;
        report(std::string(name) + ": still picture, " + e.name, refused ? 255.5 : difference(got, e.limit < 0 ? plain[i] : still), e.limit < 0 ? 1.0 + extra : e.limit);
    }
    window.close();
}
// Writes what each effect makes of a moving picture, to compare two versions of the engine.
void dumpVulkan(FILE* f);
void dump(const char* path) {
    FILE* f = fopen(path, "wb");
    GlWindow window;
    if (!f || !window.open(8, 8, 8, 8, 0, false, 3)) return;
    for (const Effect& e : effects) { const auto got = runEffect(window, e, false, 3, false, false); fwrite(got.data(), 1, got.size(), f); }
    window.close();
    dumpVulkan(f);
    fclose(f);
}

// ---- Frame generation presenter ----
void presenter() {
    GlWindow window;
    if (!window.open(8, 8, 8, 8, 0, false, 3)) { ++failures; printf("[FAIL] presenter: no context\n"); return; }
    virtual_blur::configureSettings(color());
    auto createImage = reinterpret_cast<PFNEGLCREATEIMAGEKHRPROC>(eglGetProcAddress("eglCreateImageKHR"));
    auto imageTexture = reinterpret_cast<PFNGLEGLIMAGETARGETTEXTURE2DOESPROC>(eglGetProcAddress("glEGLImageTargetTexture2DOES"));
    GLuint source = 0, external = 0;
    glGenTextures(1, &source); glBindTexture(GL_TEXTURE_2D, source);
    const auto pixels = picture();
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, W, H);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, W, H, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
    EGLImageKHR image = createImage(display, window.context, EGL_GL_TEXTURE_2D_KHR, reinterpret_cast<EGLClientBuffer>(uintptr_t(source)), nullptr);
    glGenTextures(1, &external); glBindTexture(GL_TEXTURE_EXTERNAL_OES, external); imageTexture(GL_TEXTURE_EXTERNAL_OES, image);
    glFinish();
    framegen::Gpu gpu;
    if (!gpu.init(true)) { ++failures; printf("[FAIL] presenter: init\n"); return; }
    gpu.ingest(external, W, H); gpu.ingest(external, W, H);
    gpu.analyze();
    // Each draw with the correction against the same draw without it, corrected here.
    const auto show = [&](const char* name, const std::function<void()>& draw, double limit = 1.0, const virtual_blur::Settings& s = color()) {
        stubLog().clear();
        gPacing.color = {}; draw(); const auto plain = readWindow(false, false);
        gPacing.color = s.color; draw(); const auto got = readWindow(false, false);
        gPacing.color = {};
        double worst = 0;
        for (int i = 0; i < W * H * 4; i += 4) {
            const Rgb want = corrected({plain[i] / 255.f, plain[i + 1] / 255.f, plain[i + 2] / 255.f}, s);
            worst = std::max({worst, std::fabs(got[i] - want.r * 255.0), std::fabs(got[i + 1] - want.g * 255.0), std::fabs(got[i + 2] - want.b * 255.0)});
        }
        report(name, worst, limit);
        return plain;
    };
    const auto real = [&] { gpu.drawCurrent(W, H); };
    report("frame generation: real frame, no correction", compare(show("frame generation: real frame", real), {}, true, false), 0.51);
    show("frame generation: real frame, every filter", real, 1.5, filters());  // half precision
    show("frame generation: in-between frame", [&] { gpu.drawPhase(0.5f, W, H); });
    show("frame generation: cross-fade", [&] { gpu.drawMix(0.5f, W, H); });
    gPacing.scale = 99;
    show("frame generation: in-between frame, composed smaller", [&] { gpu.drawPhase(0.5f, W, H); }, 2.0);  // rounded to 8 bits twice
    show("frame generation: merged frames", [&] { gpu.drawCurrent(W, H); gpu.setWeight(0.5f); gpu.drawPhase(0.5f, W, H); gpu.setWeight(1.f); }, 2.0);
    gPacing.scale = 100;
    gpu.release();
    virtual_blur::releaseSurface(display, window.surface); virtual_blur::releaseContext(window.context);
    window.close();
}

// ---- Vulkan ----
template<class T> T proc(VkInstance i, const char* name) { return reinterpret_cast<T>(vkGetInstanceProcAddr(i, name)); }
struct Vulkan {
    VkInstance instance = VK_NULL_HANDLE; VkPhysicalDevice physical = VK_NULL_HANDLE; VkDevice device = VK_NULL_HANDLE; VkQueue queue = VK_NULL_HANDLE;
    VkSurfaceKHR surface = VK_NULL_HANDLE; VkCommandPool pool = VK_NULL_HANDLE; VkBuffer buffer = VK_NULL_HANDLE; VkDeviceMemory memory = VK_NULL_HANDLE; unsigned char* mapped = nullptr;
    uint32_t family = 0;
    bool open() {
        const char* extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_EXT_HEADLESS_SURFACE_EXTENSION_NAME, VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME};
        const char* layers[] = {"VK_LAYER_KHRONOS_validation"};
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO}; app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO}; info.pApplicationInfo = &app;
        info.enabledExtensionCount = 3; info.ppEnabledExtensionNames = extensions;
        if (getenv("VALIDATE")) { info.enabledLayerCount = 1; info.ppEnabledLayerNames = layers; }
        if (vkCreateInstance(&info, nullptr, &instance) != VK_SUCCESS) return false;
        uint32_t count = 1; vkEnumeratePhysicalDevices(instance, &count, &physical); if (!count) return false;
        VkHeadlessSurfaceCreateInfoEXT headless{VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT};
        if (proc<PFN_vkCreateHeadlessSurfaceEXT>(instance, "vkCreateHeadlessSurfaceEXT")(instance, &headless, nullptr, &surface) != VK_SUCCESS) return false;
        virtual_blur::installVulkan();
        const float priority = 1.f; const char* swapchain[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME, VK_KHR_INCREMENTAL_PRESENT_EXTENSION_NAME};
        VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO}; q.queueCount = 1; q.pQueuePriorities = &priority;
        VkDeviceCreateInfo d{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO}; d.queueCreateInfoCount = 1; d.pQueueCreateInfos = &q; d.enabledExtensionCount = 1; d.ppEnabledExtensionNames = swapchain;
        auto create = reinterpret_cast<PFN_vkCreateDevice>(virtual_blur::routeVulkan("vkCreateDevice", reinterpret_cast<void*>(vkCreateDevice)));
        if (create(physical, &d, nullptr, &device) != VK_SUCCESS) return false;
        reinterpret_cast<PFN_vkGetDeviceQueue>(virtual_blur::routeVulkan("vkGetDeviceQueue", reinterpret_cast<void*>(vkGetDeviceQueue)))(device, 0, 0, &queue);
        VkCommandPoolCreateInfo p{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO}; p.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT; vkCreateCommandPool(device, &p, nullptr, &pool);
        VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO}; b.size = W * H * 8 * 2; b.usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        vkCreateBuffer(device, &b, nullptr, &buffer);
        VkMemoryRequirements need; vkGetBufferMemoryRequirements(device, buffer, &need);
        VkPhysicalDeviceMemoryProperties types; vkGetPhysicalDeviceMemoryProperties(physical, &types);
        VkMemoryAllocateInfo m{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO}; m.allocationSize = need.size;
        const auto visible = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        for (uint32_t i = 0; i < types.memoryTypeCount; ++i) if ((need.memoryTypeBits >> i & 1) && (types.memoryTypes[i].propertyFlags & visible) == visible) { m.memoryTypeIndex = i; break; }
        vkAllocateMemory(device, &m, nullptr, &memory); vkBindBufferMemory(device, buffer, memory, 0); vkMapMemory(device, memory, 0, VK_WHOLE_SIZE, 0, reinterpret_cast<void**>(&mapped));
        return true;
    }
    void close() {
        if (device) {
            vkDeviceWaitIdle(device); vkDestroyBuffer(device, buffer, nullptr); vkFreeMemory(device, memory, nullptr); vkDestroyCommandPool(device, pool, nullptr);
            reinterpret_cast<PFN_vkDestroyDevice>(virtual_blur::routeVulkan("vkDestroyDevice", reinterpret_cast<void*>(vkDestroyDevice)))(device, nullptr);
        }
        if (surface) vkDestroySurfaceKHR(instance, surface, nullptr);
        if (instance) vkDestroyInstance(instance, nullptr);
    }
    // Copies between an image and the buffer (|out|: image to buffer, from the second half on).
    void copy(VkImage image, bool out, VkSemaphore wait, VkSemaphore signal) {
        VkCommandBufferAllocateInfo a{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO}; a.commandPool = pool; a.commandBufferCount = 1; a.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        VkCommandBuffer cmd; vkAllocateCommandBuffers(device, &a, &cmd);
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO}; begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT; vkBeginCommandBuffer(cmd, &begin);
        const VkImageLayout layout = out ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        const auto move = [&](VkImageLayout from, VkImageLayout to) {
            VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER}; b.oldLayout = from; b.newLayout = to; b.srcAccessMask = b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
            b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED; b.image = image; b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0, nullptr, 1, &b);
        };
        move(out ? VK_IMAGE_LAYOUT_PRESENT_SRC_KHR : VK_IMAGE_LAYOUT_UNDEFINED, layout);
        VkBufferImageCopy region{}; region.bufferOffset = out ? W * H * 8 : 0; region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1}; region.imageExtent = {W, H, 1};
        if (out) vkCmdCopyImageToBuffer(cmd, image, layout, buffer, 1, &region); else vkCmdCopyBufferToImage(cmd, buffer, image, layout, 1, &region);
        move(layout, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
        vkEndCommandBuffer(cmd);
        const VkPipelineStageFlags stage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        VkSubmitInfo s{VK_STRUCTURE_TYPE_SUBMIT_INFO}; s.commandBufferCount = 1; s.pCommandBuffers = &cmd;
        if (wait) { s.waitSemaphoreCount = 1; s.pWaitSemaphores = &wait; s.pWaitDstStageMask = &stage; }
        if (signal) { s.signalSemaphoreCount = 1; s.pSignalSemaphores = &signal; }
        vkQueueSubmit(queue, 1, &s, VK_NULL_HANDLE); vkQueueWaitIdle(queue); vkFreeCommandBuffers(device, pool, 1, &cmd);
    }
} vk;
std::vector<VkImage> images;
VkSemaphore shown = VK_NULL_HANDLE;
// Stands in for the driver's vkQueuePresentKHR: reads what would be shown, then presents it.
VKAPI_ATTR VkResult VKAPI_CALL capture(VkQueue queue, const VkPresentInfoKHR* info) {
    vk.copy(images[info->pImageIndices[0]], true, info->waitSemaphoreCount ? info->pWaitSemaphores[0] : VK_NULL_HANDLE, shown);
    VkPresentInfoKHR present = *info; present.waitSemaphoreCount = 1; present.pWaitSemaphores = &shown; present.pNext = nullptr;
    return vkQueuePresentKHR(queue, &present);
}
// A swapchain format: how a picture's pixel is stored in it, and read back.
struct Format { const char* name; VkFormat format; int bytes; double limit; bool encoded8; };
const Format formats[] = {
    {"R8G8B8A8_UNORM", VK_FORMAT_R8G8B8A8_UNORM, 4, 0.0, true}, {"B8G8R8A8_UNORM", VK_FORMAT_B8G8R8A8_UNORM, 4, 0.0, true},
    {"R8G8B8A8_SRGB", VK_FORMAT_R8G8B8A8_SRGB, 4, 0.0, true}, {"B8G8R8A8_SRGB", VK_FORMAT_B8G8R8A8_SRGB, 4, 0.0, true},
    {"A2B10G10R10_UNORM", VK_FORMAT_A2B10G10R10_UNORM_PACK32, 4, 0.5, false}, {"R5G6B5_UNORM", VK_FORMAT_R5G6B5_UNORM_PACK16, 2, 9.0, false},
    {"R16G16B16A16_SFLOAT", VK_FORMAT_R16G16B16A16_SFLOAT, 8, 0.5, false}};
uint16_t half(float v) {
    if (v < 1.f / 16384.f) return uint16_t(std::lround(v * 16777216.f));
    int e; const float m = std::frexp(v, &e);
    return uint16_t(((e + 14) << 10) + std::lround((m * 2.f - 1.f) * 1024.f));
}
float whole(uint16_t h) { const int e = h >> 10 & 31, m = h & 1023; return e ? std::ldexp(1.f + m / 1024.f, e - 15) : std::ldexp(float(m), -24); }
bool swapped(VkFormat f) { return f == VK_FORMAT_B8G8R8A8_UNORM || f == VK_FORMAT_B8G8R8A8_SRGB; }
void store(VkFormat f, const std::vector<unsigned char>& rgba, unsigned char* to) {
    for (int i = 0; i < W * H; ++i) {
        const unsigned char* c = &rgba[i * 4];
        if (f == VK_FORMAT_A2B10G10R10_UNORM_PACK32) {
            const auto wide = [&](int k) { return uint32_t(std::lround(c[k] / 255.f * 1023.f)); };
            reinterpret_cast<uint32_t*>(to)[i] = wide(0) | wide(1) << 10 | wide(2) << 20 | 3u << 30;
        } else if (f == VK_FORMAT_R5G6B5_UNORM_PACK16) {
            reinterpret_cast<uint16_t*>(to)[i] = uint16_t(std::lround(c[0] / 255.f * 31.f) << 11 | std::lround(c[1] / 255.f * 63.f) << 5 | std::lround(c[2] / 255.f * 31.f));
        } else if (f == VK_FORMAT_R16G16B16A16_SFLOAT) {
            for (int k = 0; k < 4; ++k) reinterpret_cast<uint16_t*>(to)[i * 4 + k] = half(c[k] / 255.f);
        } else for (int k = 0; k < 4; ++k) to[i * 4 + k] = c[swapped(f) && k < 3 ? 2 - k : k];
    }
}
std::vector<unsigned char> load(VkFormat f, const unsigned char* from) {
    std::vector<unsigned char> out(W * H * 4, 255);
    for (int i = 0; i < W * H; ++i) for (int k = 0; k < 3; ++k) {
        unsigned char& o = out[i * 4 + k];
        if (f == VK_FORMAT_A2B10G10R10_UNORM_PACK32) o = byte(float(reinterpret_cast<const uint32_t*>(from)[i] >> (10 * k) & 1023) / 1023.f);
        else if (f == VK_FORMAT_R5G6B5_UNORM_PACK16) o = byte(float(reinterpret_cast<const uint16_t*>(from)[i] >> (k == 0 ? 11 : k == 1 ? 5 : 0) & (k == 1 ? 63 : 31)) / (k == 1 ? 63.f : 31.f));
        else if (f == VK_FORMAT_R16G16B16A16_SFLOAT) o = byte(whole(reinterpret_cast<const uint16_t*>(from)[i * 4 + k]));
        else o = from[i * 4 + (swapped(f) ? 2 - k : k)];
    }
    return out;
}
struct VulkanRun {
    int frames = 7, shift = 0, upscale = virtual_blur::UpscaleOff;
    bool effects = true, regions = false, behind = false;
    std::function<void(int)> before;  // each frame
};
std::vector<unsigned char> vulkanWindow(const Format& f, const VulkanRun& run) {
    VkSwapchainCreateInfoKHR info{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
    const bool upscale = run.upscale != virtual_blur::UpscaleOff;
    info.surface = vk.surface; info.minImageCount = 4; info.imageFormat = f.format; info.imageColorSpace = VK_COLOR_SPACE_SRGB_NONLINEAR_KHR; info.imageArrayLayers = 1;
    info.imageExtent = upscale ? VkExtent2D{W / 2, H / 2} : VkExtent2D{W, H};
    info.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT; info.preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    info.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR; info.presentMode = VK_PRESENT_MODE_FIFO_KHR;
    VkSwapchainKHR chain = VK_NULL_HANDLE; bool upscaled = false;
    if (virtual_blur::createSwapchain(vk.device, &info, nullptr, &chain, vkCreateSwapchainKHR, upscale ? VkExtent2D{W, H} : VkExtent2D{0, 0}, &upscaled) != VK_SUCCESS) return {};
    const auto destroy = reinterpret_cast<PFN_vkDestroySwapchainKHR>(virtual_blur::routeVulkan("vkDestroySwapchainKHR", reinterpret_cast<void*>(vkDestroySwapchainKHR)));
    if (upscaled != upscale) { destroy(vk.device, chain, nullptr); return {}; }
    uint32_t count = 0; vkGetSwapchainImagesKHR(vk.device, chain, &count, nullptr); images.resize(count); vkGetSwapchainImagesKHR(vk.device, chain, &count, images.data());
    VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO}; VkSemaphore acquired, rendered;
    vkCreateSemaphore(vk.device, &sem, nullptr, &acquired); vkCreateSemaphore(vk.device, &sem, nullptr, &rendered); vkCreateSemaphore(vk.device, &sem, nullptr, &shown);
    bool okay = true;
    for (int frame = 0; okay && frame < run.frames; ++frame) {
        gClock += 16666667;
        if (run.before) run.before(frame);
        uint32_t index = 0;
        okay = vkAcquireNextImageKHR(vk.device, chain, UINT64_MAX, acquired, VK_NULL_HANDLE, &index) == VK_SUCCESS;
        if (!okay) break;
        store(f.format, picture(run.shift * frame), vk.mapped);
        vk.copy(images[index], false, acquired, rendered);
        VkRectLayerKHR rect{{0, 0}, {W, H}, 0}; VkPresentRegionKHR one{1, &rect};
        VkPresentRegionsKHR damage{VK_STRUCTURE_TYPE_PRESENT_REGIONS_KHR, nullptr, 1, &one};
        // Some other struct in front of the damage regions.
        uint32_t mask = 1; VkDeviceGroupPresentInfoKHR other{VK_STRUCTURE_TYPE_DEVICE_GROUP_PRESENT_INFO_KHR, &damage, 1, &mask, VK_DEVICE_GROUP_PRESENT_MODE_LOCAL_BIT_KHR};
        VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR}; present.waitSemaphoreCount = 1; present.pWaitSemaphores = &rendered; present.swapchainCount = 1; present.pSwapchains = &chain; present.pImageIndices = &index;
        if (run.regions) present.pNext = &damage;
        if (run.behind) present.pNext = &other;
        okay = virtual_blur::present(vk.queue, &present, capture, run.upscale, run.effects) == VK_SUCCESS &&
               other.pNext == &damage && present.pWaitSemaphores == &rendered && (!run.behind || present.pNext == &other);
    }
    vkDeviceWaitIdle(vk.device);
    auto out = load(f.format, vk.mapped + W * H * 8);
    vkDestroySemaphore(vk.device, acquired, nullptr); vkDestroySemaphore(vk.device, rendered, nullptr); vkDestroySemaphore(vk.device, shown, nullptr);
    destroy(vk.device, chain, nullptr);
    return okay ? out : std::vector<unsigned char>{};
}
std::vector<unsigned char> vulkanEffect(const Format& f, const Effect& e, int shift, const virtual_blur::Settings& base = {}) {
    virtual_blur::Settings s = base; s.scale = e.scale; s.frameBlend = e.blend; s.displayHz = e.blend > 0.f ? 30.f : 0.f; s.antiAliasing = e.antiAlias;
    virtual_blur::configure(e.blur); virtual_blur::configureSettings(s);
    VulkanRun run; run.shift = shift; run.upscale = e.upscale;
    return vulkanWindow(f, run);
}
void vulkan() {
    if (!vk.open()) { ++failures; printf("[FAIL] Vulkan did not start\n"); return; }
    std::vector<std::vector<unsigned char>> plain;  // RGBA8's results
    for (const Format& f : formats) {
        const std::string name = "Vulkan " + std::string(f.name) + ": ";
        const auto run = [&](const char* what, const virtual_blur::Settings& s, bool blur, double limit, const VulkanRun& options = {}) {
            stubLog().clear(); virtual_blur::configure(blur); virtual_blur::configureSettings(s);
            const auto got = vulkanWindow(f, options);
            report(name + what, got.empty() ? 255.5 : compare(got, s, false, false), limit + f.limit);
        };
        VulkanRun regions; regions.regions = true;
        VulkanRun behind; behind.behind = true;
        run("color", color(), false, 1.0);
        // Contrast and exposure enlarge the rounding of a narrow channel.
        run("every filter", filters(), false, 1.0 + f.limit * .5);
        run("color, damage regions", color(), false, 1.0, regions);
        run("color, damage regions behind another struct", color(), false, 1.0, behind);
        run("color with motion blur", color(), true, 1.5);
        auto half = color(); half.scale = 2;
        run("color with motion blur, history at 1/2", half, true, 1.5);
        auto small = color(); small.memoryMb = 0;
        run("color with motion blur that has no memory", small, true, 1.0);
        auto blend = color(); blend.frameBlend = 1.f; blend.displayHz = 30.f;
        run("color with frame blending", blend, false, 1.5);
        run("color with frame blending and motion blur", blend, true, 2.0);
        // Everything switched while the swapchain lives, back to color alone.
        VulkanRun live; live.frames = 24;
        live.before = [](int frame) {
            auto s = color(); s.scale = 1 + frame / 4 % 2; s.memoryMb = frame / 6 % 2 ? 64 : 128;
            if (frame % 5 == 4) s.color.correction[0] = 1.f - 0.02f * frame;
            s.antiAliasing = frame < 20 ? frame / 3 % 3 : 0;
            if (frame > 8 && frame < 16) { s.frameBlend = 1.f; s.displayHz = 30.f; }
            if (frame >= 20) s = color();
            virtual_blur::configureSettings(s); virtual_blur::configure(frame > 2 && frame < 22);
        };
        run("settings changed live", color(), false, 1.0, live);
        std::vector<unsigned char> still;
        for (size_t i = 0; i < std::size(effects); ++i) {
            const Effect& e = effects[i];
            for (int shift : {0, 3}) {
                stubLog().clear();
                const bool possible = !e.upscale || f.encoded8;  // the upscaler takes the 8-bit formats only
                const auto got = vulkanEffect(f, e, shift);
                if (!possible) { if (!shift) report(name + e.name + " is refused", got.empty() ? 0 : 255, 0); if (&f == formats) plain.push_back(got); continue; }
                if (&f == formats) plain.push_back(got);
                if (!i && !shift) still = got;
                const auto& want = plain[i * 2 + (shift != 0)];
                // The same bits in any 8-bit format; elsewhere filters see other steps, and motion estimation too.
                if (got.empty()) report(name + e.name, 255.5, 0);
                else if (!shift && e.limit >= 0) report(name + "still picture, " + e.name, difference(got, still), e.limit + f.limit);
                else if (f.encoded8 || !shift) report(name + (shift ? "moving picture, " : "still picture, ") + e.name, difference(got, want), f.encoded8 ? 1.0 : 40.0);
            }
        }
    }
    virtual_blur::configure(false);
    vk.close();
}
void dumpVulkan(FILE* f) {
    if (!vk.open()) return;
    virtual_blur::Settings color_ = color();
    for (const Format& format : formats) for (const Effect& e : effects) for (bool correct : {false, true}) {
        auto got = vulkanEffect(format, e, 3, correct ? color_ : virtual_blur::Settings{});
        got.resize(W * H * 4); fwrite(got.data(), 1, got.size(), f);
    }
    virtual_blur::configure(false);
    vk.close();
}

void gles() {
    glesWindow("GLES RGBA8", 8, 8, 8, 8, 0, false, 3, 1.0);
    glesWindow("GLES RGBA8, the game's state and errors left behind", 8, 8, 8, 8, 0, false, 3, 1.0, true);
    glesWindow("GLES RGBA8, ES 2 context", 8, 8, 8, 8, 0, false, 2, 1.0);
    glesWindow("GLES RGBX8", 8, 8, 8, 0, 0, false, 3, 1.0);
    glesWindow("GLES RGB565", 5, 6, 5, 0, 0, false, 3, 10.0);
    glesWindow("GLES RGB10A2", 10, 10, 10, 2, 0, false, 3, 1.0);
    glesWindow("GLES sRGB", 8, 8, 8, 8, 0, true, 3, 1.5);
    glesWindow("GLES sRGB, no alpha", 8, 8, 8, 0, 0, true, 3, 1.5);
    glesWindow("GLES RGBA8, 4 samples", 8, 8, 8, 8, 4, false, 3, 1.0);
    glesWindow("GLES RGBA8, every filter", 8, 8, 8, 8, 0, false, 3, 1.0, false, filters());
    glesWindow("GLES sRGB, every filter", 8, 8, 8, 8, 0, true, 3, 1.5, false, filters());
    glesEffects("GLES RGBA8", 8, 8, 8, 8, 0, false);
    glesEffects("GLES RGBX8", 8, 8, 8, 0, 0, false);
    glesEffects("GLES RGB565", 5, 6, 5, 0, 0, false, 24.0);
    glesEffects("GLES RGB10A2", 10, 10, 10, 2, 0, false, 17.0);  // FXAA thresholds see finer steps
    // Filters work in linear light there: only that they run is checked.
    glesEffects("GLES sRGB", 8, 8, 8, 8, 0, true, 100.0);
    glesEffects("GLES sRGB, no alpha", 8, 8, 8, 0, 0, true, 100.0);
    glesEffects("GLES RGBA8, 4 samples", 8, 8, 8, 8, 4, false);
    glesEffects("GLES sRGB, 4 samples", 8, 8, 8, 8, 4, true, 100.0);
    presenter();
}

int main(int argc, char** argv) {
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (auto platform = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(eglGetProcAddress("eglGetPlatformDisplayEXT")))
        display = platform(EGL_PLATFORM_SURFACELESS_MESA, EGL_DEFAULT_DISPLAY, nullptr);
    if (!eglInitialize(display, nullptr, nullptr)) { printf("no EGL\n"); return 1; }
    pbuffers = display;
    if ((x11 = XOpenDisplay(nullptr))) {
        windows = eglGetDisplay(reinterpret_cast<EGLNativeDisplayType>(x11));
        if (!eglInitialize(windows, nullptr, nullptr)) windows = EGL_NO_DISPLAY;
    }
    eglBindAPI(EGL_OPENGL_ES_API);
    // render_paths [gles|vulkan]: one half. render_paths dump <file>: see dump().
    const std::string part = argc > 1 ? argv[1] : "";
    if (part == "dump" && argc > 2) { dump(argv[2]); return 0; }
    if (part != "vulkan") gles();
    if (part != "gles") vulkan();
    printf("%d failed\n", failures);
    return failures ? 1 : 0;
}
