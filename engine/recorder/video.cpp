// The recording's picture (video.h).
#include "video.h"
#include "timeline.h"
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>
#include <poll.h>
#include <unistd.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>
#include <time.h>

#define VIDEO_LOG(level, ...) __android_log_print(level, "Recorder", __VA_ARGS__)

#ifndef EGL_RECORDABLE_ANDROID
#define EGL_RECORDABLE_ANDROID 0x3142
#endif
#ifndef EGL_NATIVE_BUFFER_ANDROID
#define EGL_NATIVE_BUFFER_ANDROID 0x3140
#endif
#ifndef EGL_SYNC_NATIVE_FENCE_ANDROID
#define EGL_SYNC_NATIVE_FENCE_ANDROID 0x3144
#endif
#ifndef EGL_SYNC_NATIVE_FENCE_FD_ANDROID
#define EGL_SYNC_NATIVE_FENCE_FD_ANDROID 0x3145
#endif
#ifndef EGL_OPENGL_ES3_BIT_KHR
#define EGL_OPENGL_ES3_BIT_KHR 0x00000040
#endif

namespace robian::recorder {
namespace {

// EGL's Android extensions, the same in every context.
struct Egl {
    EGLClientBuffer (*clientBuffer)(const Buffer*) = nullptr;  // eglGetNativeClientBufferANDROID
    EGLImageKHR (*createImage)(EGLDisplay, EGLContext, EGLenum, EGLClientBuffer, const EGLint*) = nullptr;
    EGLBoolean (*destroyImage)(EGLDisplay, EGLImageKHR) = nullptr;
    void (*imageTarget)(GLenum, GLeglImageOES) = nullptr;  // glEGLImageTargetTexture2DOES
    EGLSyncKHR (*createSync)(EGLDisplay, EGLenum, const EGLint*) = nullptr;
    EGLBoolean (*destroySync)(EGLDisplay, EGLSyncKHR) = nullptr;
    EGLint (*waitSync)(EGLDisplay, EGLSyncKHR, EGLint) = nullptr;
    EGLint (*dupFence)(EGLDisplay, EGLSyncKHR) = nullptr;
    EGLBoolean (*presentationTime)(EGLDisplay, EGLSurface, EGLnsecsANDROID) = nullptr;
    bool images = false, fences = false;
};

template <class T>
void proc(const char* name, T& target) {
    target = reinterpret_cast<T>(eglGetProcAddress(name));
}

const Egl& egl() {
    static const Egl api = [] {
        Egl e;
        proc("eglGetNativeClientBufferANDROID", e.clientBuffer);
        proc("eglCreateImageKHR", e.createImage);
        proc("eglDestroyImageKHR", e.destroyImage);
        proc("glEGLImageTargetTexture2DOES", e.imageTarget);
        proc("eglCreateSyncKHR", e.createSync);
        proc("eglDestroySyncKHR", e.destroySync);
        proc("eglWaitSyncKHR", e.waitSync);
        proc("eglDupNativeFenceFDANDROID", e.dupFence);
        proc("eglPresentationTimeANDROID", e.presentationTime);
        e.images = e.clientBuffer && e.createImage && e.destroyImage && e.imageTarget;
        e.fences = e.createSync && e.destroySync && e.waitSync && e.dupFence;
        return e;
    }();
    return api;
}

// A fence of the GPU work submitted so far in the current context, as a file
// descriptor another context can wait on; -1 without native fences. Without
// them the work is finished before this returns, unless |finish| is false: the
// game's own thread never waits for its GPU (the copy can then show torn).
int fenceNow(EGLDisplay display, bool finish = true) {
    const Egl& e = egl();
    if (e.fences) {
        EGLSyncKHR sync = e.createSync(display, EGL_SYNC_NATIVE_FENCE_ANDROID, nullptr);
        if (sync != EGL_NO_SYNC_KHR) {
            glFlush();
            const int fd = e.dupFence(display, sync);
            e.destroySync(display, sync);
            if (fd >= 0) return fd;
        }
    }
    if (finish) glFinish(); else glFlush();
    return -1;
}

// The GPU work behind |fd| is done, asked without waiting; true for no fence.
bool signaled(int fd) {
    if (fd < 0) return true;
    pollfd entry{fd, POLLIN, 0};
    return poll(&entry, 1, 0) > 0;
}

// Makes the current context's GPU work wait for |fd| (taken over).
void waitFence(EGLDisplay display, int fd) {
    if (fd < 0) return;
    const Egl& e = egl();
    if (e.fences) {
        const EGLint attributes[] = {EGL_SYNC_NATIVE_FENCE_FD_ANDROID, fd, EGL_NONE};
        EGLSyncKHR sync = e.createSync(display, EGL_SYNC_NATIVE_FENCE_ANDROID, attributes);
        if (sync != EGL_NO_SYNC_KHR) {
            e.waitSync(display, sync, 0);  // the sync owns the descriptor now
            e.destroySync(display, sync);
            return;
        }
    }
    close(fd);
}

// A texture showing |buffer|, in the current context; 0 when it cannot be made.
GLuint bindBuffer(EGLDisplay display, Buffer* buffer, EGLImageKHR& image) {
    const Egl& e = egl();
    image = EGL_NO_IMAGE_KHR;
    if (!e.images) return 0;
    EGLClientBuffer client = e.clientBuffer(buffer);
    if (!client) return 0;
    const EGLint attributes[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    image = e.createImage(display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, client, attributes);
    if (image == EGL_NO_IMAGE_KHR) return 0;
    while (glGetError() != GL_NO_ERROR) {}
    GLuint texture = 0;
    glGenTextures(1, &texture);
    glBindTexture(GL_TEXTURE_2D, texture);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    e.imageTarget(GL_TEXTURE_2D, static_cast<GLeglImageOES>(image));
    glBindTexture(GL_TEXTURE_2D, 0);
    if (glGetError() != GL_NO_ERROR) {
        glDeleteTextures(1, &texture);
        e.destroyImage(display, image);
        image = EGL_NO_IMAGE_KHR;
        return 0;
    }
    return texture;
}

// What the presenter's context holds of the recording's buffers: a texture
// and a framebuffer on each, made at its first copy into it.
struct Copies {
    uint64_t serial = 0;
    EGLDisplay display = EGL_NO_DISPLAY;
    GLuint framebuffers[Video::kSlots] = {};
    GLuint textures[Video::kSlots] = {};
    EGLImageKHR images[Video::kSlots] = {};
};
std::mutex gCopiesLock;
std::map<EGLContext, Copies> gCopies;  // under gCopiesLock

void freeCopies(Copies& copies) {
    for (int i = 0; i < Video::kSlots; ++i) {
        if (copies.framebuffers[i]) glDeleteFramebuffers(1, &copies.framebuffers[i]);
        if (copies.textures[i]) glDeleteTextures(1, &copies.textures[i]);
        if (copies.images[i] != EGL_NO_IMAGE_KHR && copies.images[i]) egl().destroyImage(copies.display, copies.images[i]);
        copies.framebuffers[i] = copies.textures[i] = 0;
        copies.images[i] = EGL_NO_IMAGE_KHR;
    }
}

int even16(double value) { return std::max(16, int(std::lround(value / 16.0)) * 16); }

const char* mimeOf(int codec) {
    switch (codec) {
        case 1: return "video/avc";
        case 2: return "video/av01";
        default: return "video/hevc";
    }
}

constexpr const char* kVertex = R"GLSL(#version 300 es
out vec2 uv;
void main() {
    // One triangle over the whole target.
    vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    uv = corner;
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}
)GLSL";

constexpr const char* kFragment = R"GLSL(#version 300 es
precision mediump float;
uniform sampler2D frame;
in vec2 uv;
out vec4 color;
void main() { color = vec4(texture(frame, uv).rgb, 1.0); }
)GLSL";

GLuint compile(GLenum type, const char* source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512] = {};
        glGetShaderInfoLog(shader, sizeof(log), nullptr, log);
        VIDEO_LOG(ANDROID_LOG_ERROR, "Shader: %s", log);
        glDeleteShader(shader);
        return 0;
    }
    return shader;
}

}  // namespace

Video::Video(const VideoSettings& settings, Mp4& mp4, std::shared_ptr<const Timeline> timeline, uint64_t serial)
    : settings_(settings), mp4_(mp4), timeline_(std::move(timeline)), serial_(serial) {}

Video::~Video() {
    finish();
    for (Slot& slot : slots_) {
        if (slot.acquireFence >= 0) close(slot.acquireFence);
        if (slot.releaseFence >= 0) close(slot.releaseFence);
        if (slot.buffer) media().release(slot.buffer);
        slot.buffer = nullptr;
    }
}

bool Video::allocate(int sourceWidth, int sourceHeight) {
    // The recorded size: the short side asked for, or a share of the game's.
    // Never larger than the game's, and in steps of 16, which every encoder takes.
    const double shortSide = std::max(1, std::min(sourceWidth, sourceHeight));
    double scale = 1.0;
    if (settings_.resolution > 0) scale = std::min(1.0, settings_.resolution / shortSide);
    if (settings_.resolution < 0) scale = -settings_.resolution / 100.0;
    const int width = even16(sourceWidth * scale), height = even16(sourceHeight * scale);
    const Media& m = media();
    for (Slot& slot : slots_) {
        BufferDesc desc{};
        desc.width = uint32_t(width);
        desc.height = uint32_t(height);
        desc.layers = 1;
        desc.format = kBufferRgba8;
        desc.usage = kUsageSampled | kUsageColorOutput;
        if (m.allocate(&desc, &slot.buffer) != 0 || !slot.buffer) {
            VIDEO_LOG(ANDROID_LOG_ERROR, "Cannot allocate a %dx%d buffer", width, height);
            failed_ = true;
            return false;
        }
    }
    width_ = width;
    height_ = height;
    if (settings_.encodeLimit > 0 && (settings_.captureFps == 0 || settings_.captureFps > settings_.encodeLimit)) {
        blendFps_ = settings_.encodeLimit;
        blendNs_ = 1000000000LL / blendFps_;
    }
    VIDEO_LOG(ANDROID_LOG_INFO, "Recording %dx%d frames as %dx%d%s", sourceWidth, sourceHeight, width, height,
              blendFps_ ? ", blended above the encoder's rate" : "");
    allocated_ = true;
    encoder_ = std::thread(&Video::encodeLoop, this);
    return true;
}

void Video::capture(EGLDisplay display, EGLSurface surface, EGLContext context, int width, int height, int64_t dueNs) {
    if (!accepting_.load(std::memory_order_relaxed) || failed_.load(std::memory_order_relaxed) || width <= 0 ||
        height <= 0)
        return;
    if (!egl().images) {
        failed_ = true;
        return;
    }
    if (timeline_->pausedAt(dueNs)) return;
    if (!allocated_.load() && !allocate(width, height)) return;
    if (settings_.captureFps > 0) {
        const int64_t period = 1000000000LL / settings_.captureFps;
        // A little early still counts, so a rate equal to the display's keeps every frame.
        if (nextCaptureNs_ && dueNs < nextCaptureNs_ - period / 4) return;
        nextCaptureNs_ = std::max(nextCaptureNs_ + period, dueNs);
        if (nextCaptureNs_ > dueNs + period) nextCaptureNs_ = dueNs + period;
    }
    ++taken_;
    int index = -1;
    for (int i = 0; i < kSlots; ++i) {
        int expected = Free;
        if (!slots_[i].state.compare_exchange_strong(expected, Filling)) continue;
        // A buffer the encoder's GPU work still reads is left for later: the game's GPU
        // queue does not wait on the encoder either.
        if (!signaled(slots_[i].releaseFence)) {
            slots_[i].state = Free;
            continue;
        }
        index = i;
        break;
    }
    if (index < 0) {
        // The encoder is behind: the frame is left out, the game never waits.
        ++dropped_;
        return;
    }
    Slot& slot = slots_[index];
    GLuint framebuffer = 0;
    {
        std::lock_guard<std::mutex> lock(gCopiesLock);
        Copies& copies = gCopies[context];
        if (copies.serial != serial_) {
            freeCopies(copies);
            copies.serial = serial_;
            copies.display = display;
        }
        if (!copies.framebuffers[index]) {
            EGLImageKHR image = EGL_NO_IMAGE_KHR;
            const GLuint texture = bindBuffer(display, slot.buffer, image);
            if (texture) {
                GLint drawn = 0;
                glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawn);
                glGenFramebuffers(1, &copies.framebuffers[index]);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, copies.framebuffers[index]);
                glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
                const bool complete = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(drawn));
                copies.textures[index] = texture;
                copies.images[index] = image;
                if (!complete) {
                    glDeleteFramebuffers(1, &copies.framebuffers[index]);
                    copies.framebuffers[index] = 0;
                }
            }
        }
        framebuffer = copies.framebuffers[index];
    }
    if (!framebuffer) {
        VIDEO_LOG(ANDROID_LOG_ERROR, "Cannot draw into the recording's buffers");
        failed_ = true;
        slot.state = Free;
        return;
    }
    // Already done (above): closed without a wait.
    if (slot.releaseFence >= 0) close(slot.releaseFence);
    slot.releaseFence = -1;
    GLint read = 0, drawn = 0;
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &read);
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &drawn);
    const GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    if (scissor) glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);  // |surface|'s back buffer, drawn and not yet swapped
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
    glBlitFramebuffer(0, 0, width, height, 0, 0, width_.load(), height_.load(), GL_COLOR_BUFFER_BIT, GL_LINEAR);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(read));
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(drawn));
    if (scissor) glEnable(GL_SCISSOR_TEST);
    (void)surface;
    slot.acquireFence = fenceNow(display, false);
    slot.ptsNs = std::max<int64_t>(0, timeline_->at(dueNs));
    slot.state = Queued;
    {
        std::lock_guard<std::mutex> lock(lock_);
        queued_.push_back(index);
    }
    wake_.notify_one();
}

bool Video::setupEncoder() {
    const Media& m = media();
    const int width = width_.load(), height = height_.load();
    const int nominal = std::clamp(settings_.captureFps > 0 ? settings_.captureFps
                                   : blendFps_ > 0          ? blendFps_
                                                            : 240,
                                   30, 480);
    const double bitsPerPixel = settings_.codec == 1 ? 0.10 : 0.07;
    const int64_t automatic = int64_t(double(width) * height * nominal * bitsPerPixel);
    const bool custom = settings_.quality <= 0.f;
    const int64_t bitrate =
        custom && settings_.bitrateMbps > 0
            ? int64_t(settings_.bitrateMbps) * 1000000
            : std::clamp<int64_t>(int64_t(double(automatic) * (custom ? 1.f : settings_.quality)), 4000000, 500000000);
    const char* mime = mimeOf(settings_.codec);
    // The rate the encoder is clocked for first; plainer formats after, for
    // encoders that refuse an operating rate above their figures.
    for (int attempt = 0; attempt < 3 && !window_; ++attempt) {
        codec_ = m.createEncoder(mime);
        if (!codec_) {
            VIDEO_LOG(ANDROID_LOG_ERROR, "No %s encoder", mime);
            return false;
        }
        Format* format = m.newFormat();
        m.setString(format, "mime", mime);
        m.setInt32(format, "width", width);
        m.setInt32(format, "height", height);
        m.setInt32(format, "color-format", kColorFormatSurface);
        m.setInt32(format, "bitrate", int32_t(std::min<int64_t>(bitrate, INT32_MAX)));
        m.setInt32(format, "bitrate-mode", settings_.constantBitrate ? 2 : 1);
        m.setInt32(format, "frame-rate", attempt < 2 ? nominal : 60);
        m.setInt32(format, "i-frame-interval", std::clamp(settings_.keyframeSeconds, 1, 10));
        if (attempt == 0) {
            m.setInt32(format, "operating-rate", nominal);
            m.setInt32(format, "priority", 0);
        }
        const bool configured = m.configure(codec_, format, nullptr, nullptr, kConfigureEncode) == 0 &&
                                m.createInputSurface(codec_, &window_) == 0 && window_ && m.start(codec_) == 0;
        m.deleteFormat(format);
        if (configured) {
            VIDEO_LOG(ANDROID_LOG_INFO, "Encoder %s %dx%d, %d fps, %lld bit/s (attempt %d)", mime, width, height,
                      nominal, (long long)bitrate, attempt + 1);
            break;
        }
        if (window_) m.releaseWindow(window_);
        window_ = nullptr;
        m.destroy(codec_);
        codec_ = nullptr;
    }
    if (!window_) {
        VIDEO_LOG(ANDROID_LOG_ERROR, "The %s encoder refused %dx%d", mime, width, height);
        return false;
    }
    drain_ = std::thread(&Video::drainLoop, this);

    display_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display_ == EGL_NO_DISPLAY || eglInitialize(display_, nullptr, nullptr) != EGL_TRUE) return false;
    const EGLint configAttributes[] = {EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                                       EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
                                       EGL_RECORDABLE_ANDROID, EGL_TRUE, EGL_NONE};
    EGLConfig config = nullptr;
    EGLint count = 0;
    if (eglChooseConfig(display_, configAttributes, &config, 1, &count) != EGL_TRUE || count < 1) {
        VIDEO_LOG(ANDROID_LOG_ERROR, "No recordable EGL config");
        return false;
    }
    if (eglBindAPI(EGL_OPENGL_ES_API) != EGL_TRUE) return false;
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context_ = eglCreateContext(display_, config, EGL_NO_CONTEXT, contextAttributes);
    if (context_ == EGL_NO_CONTEXT) return false;
    surface_ = eglCreateWindowSurface(display_, config, reinterpret_cast<EGLNativeWindowType>(window_), nullptr);
    if (surface_ == EGL_NO_SURFACE || eglMakeCurrent(display_, surface_, surface_, context_) != EGL_TRUE) {
        VIDEO_LOG(ANDROID_LOG_ERROR, "Cannot draw into the encoder (0x%x)", eglGetError());
        return false;
    }
    const GLuint vertex = compile(GL_VERTEX_SHADER, kVertex), fragment = compile(GL_FRAGMENT_SHADER, kFragment);
    if (!vertex || !fragment) return false;
    program_ = glCreateProgram();
    glAttachShader(program_, vertex);
    glAttachShader(program_, fragment);
    glLinkProgram(program_);
    glDeleteShader(vertex);
    glDeleteShader(fragment);
    GLint linked = 0;
    glGetProgramiv(program_, GL_LINK_STATUS, &linked);
    if (!linked) return false;
    textureUniform_ = glGetUniformLocation(program_, "frame");
    glGenVertexArrays(1, &vertexArray_);
    for (int i = 0; i < kSlots; ++i) {
        EGLImageKHR image = EGL_NO_IMAGE_KHR;
        textures_[i] = bindBuffer(display_, slots_[i].buffer, image);
        images_[i] = image;
        if (!textures_[i]) return false;
    }
    if (blendNs_ > 0) {
        glGenTextures(1, &accumulation_);
        glBindTexture(GL_TEXTURE_2D, accumulation_);
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, width, height);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glBindTexture(GL_TEXTURE_2D, 0);
        glGenFramebuffers(1, &accumulationTarget_);
        glBindFramebuffer(GL_FRAMEBUFFER, accumulationTarget_);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, accumulation_, 0);
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) blendNs_ = 0, blendFps_ = 0;
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
    return true;
}

void Video::teardownEncoder() {
    if (display_ != EGL_NO_DISPLAY && context_ != EGL_NO_CONTEXT) {
        for (int i = 0; i < kSlots; ++i) {
            if (textures_[i]) glDeleteTextures(1, &textures_[i]);
            if (images_[i]) egl().destroyImage(display_, static_cast<EGLImageKHR>(images_[i]));
            textures_[i] = 0;
            images_[i] = nullptr;
        }
        if (accumulationTarget_) glDeleteFramebuffers(1, &accumulationTarget_);
        if (accumulation_) glDeleteTextures(1, &accumulation_);
        if (vertexArray_) glDeleteVertexArrays(1, &vertexArray_);
        if (program_) glDeleteProgram(program_);
        eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
        eglDestroyContext(display_, context_);
        eglReleaseThread();
    }
    surface_ = EGL_NO_SURFACE;
    context_ = EGL_NO_CONTEXT;
}

void Video::drawTexture(unsigned texture, bool toAccumulation, float weight) {
    glBindFramebuffer(GL_FRAMEBUFFER, toAccumulation ? accumulationTarget_ : 0);
    glViewport(0, 0, width_.load(), height_.load());
    glUseProgram(program_);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, texture);
    glUniform1i(textureUniform_, 0);
    glBindVertexArray(vertexArray_);
    if (weight < 1.f) {
        // The running average of the period's frames: the newest with 1/n.
        glEnable(GL_BLEND);
        glBlendColor(0.f, 0.f, 0.f, weight);
        glBlendFunc(GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA);
    } else {
        glDisable(GL_BLEND);
    }
    glDrawArrays(GL_TRIANGLES, 0, 3);
    glDisable(GL_BLEND);
}

void Video::present(int64_t ptsNs) {
    // Samples must come in order: two frames due at the same time are a microsecond apart.
    if (ptsNs <= lastPtsNs_) ptsNs = lastPtsNs_ + 1000;
    lastPtsNs_ = ptsNs;
    if (egl().presentationTime) egl().presentationTime(display_, surface_, ptsNs);
    if (eglSwapBuffers(display_, surface_) == EGL_TRUE)
        ++encoded_;
    else
        VIDEO_LOG(ANDROID_LOG_WARN, "Encoder surface swap failed (0x%x)", eglGetError());
}

void Video::flushBlend() {
    if (blendCount_ == 0) return;
    drawTexture(accumulation_, false, 1.f);
    present(blendPtsNs_);
    blendCount_ = 0;
    blendIndex_ = -1;
}

void Video::draw(int index) {
    Slot& slot = slots_[index];
    waitFence(display_, slot.acquireFence);
    slot.acquireFence = -1;
    if (blendNs_ <= 0) {
        drawTexture(textures_[index], false, 1.f);
        present(slot.ptsNs);
    } else {
        // Faster than the encoder takes: the frames of each of its periods are
        // averaged into one, shown at the time of the last.
        const int64_t period = slot.ptsNs / blendNs_;
        if (blendCount_ > 0 && period != blendIndex_) flushBlend();
        blendIndex_ = period;
        ++blendCount_;
        drawTexture(textures_[index], true, 1.f / float(blendCount_));
        blendPtsNs_ = slot.ptsNs;
    }
    slot.releaseFence = fenceNow(display_);
    slot.state = Free;
}

void Video::encodeLoop() {
    if (!setupEncoder()) {
        failed_ = true;
        accepting_ = false;
        inputEnded_ = true;
        teardownEncoder();
        // Nothing reads the slots any more: they go back free.
        std::lock_guard<std::mutex> lock(lock_);
        for (int index : queued_) {
            if (slots_[index].acquireFence >= 0) close(slots_[index].acquireFence);
            slots_[index].acquireFence = -1;
            slots_[index].state = Free;
        }
        queued_.clear();
        return;
    }
    for (;;) {
        int index = -1;
        {
            std::unique_lock<std::mutex> lock(lock_);
            wake_.wait(lock, [&] { return !queued_.empty() || stopping_.load(); });
            if (queued_.empty()) break;  // stopping, and nothing waits
            index = queued_.front();
            queued_.pop_front();
        }
        slots_[index].state = Drawing;
        draw(index);
    }
    if (blendNs_ > 0) flushBlend();
    media().endOfInput(codec_);
    inputEnded_ = true;
    teardownEncoder();
}

void Video::drainLoop() {
    const Media& m = media();
    int64_t quietSinceNs = 0;
    for (;;) {
        BufferInfo info{};
        const ssize_t index = m.dequeueOutput(codec_, &info, 20000);
        if (index >= 0) {
            size_t size = 0;
            const uint8_t* data = m.outputBuffer(codec_, size_t(index), &size);
            if (data && info.size > 0 && size_t(info.offset) + size_t(info.size) <= size) mp4_.write(Mp4::Video, data, info);
            m.releaseOutput(codec_, size_t(index), false);
            if (info.flags & kFlagEndOfStream) break;
            quietSinceNs = 0;
        } else if (index == kFormatChanged) {
            mp4_.setFormat(Mp4::Video, m.outputFormat(codec_));
        } else if (index == kTryAgainLater || index == kBuffersChanged) {
            // After the end of input the encoder owes its last frames and the end
            // of the stream; one that never sends it is given up on after a while.
            if (inputEnded_.load()) {
                timespec now{};
                clock_gettime(CLOCK_MONOTONIC, &now);
                const int64_t nowNs = int64_t(now.tv_sec) * 1000000000LL + now.tv_nsec;
                if (!quietSinceNs) quietSinceNs = nowNs;
                if (nowNs - quietSinceNs > 3000000000LL) break;
            }
        } else {
            VIDEO_LOG(ANDROID_LOG_WARN, "Encoder output error %zd", index);
            failed_ = true;
            break;
        }
    }
    drained_ = true;
}

void Video::finish() {
    accepting_ = false;
    stopping_ = true;
    wake_.notify_all();
    if (encoder_.joinable()) encoder_.join();
    if (drain_.joinable()) drain_.join();
    const Media& m = media();
    if (codec_) {
        m.stop(codec_);
        m.destroy(codec_);
        codec_ = nullptr;
    }
    if (window_) {
        m.releaseWindow(window_);
        window_ = nullptr;
    }
}

void releaseCopies(EGLContext context) {
    std::lock_guard<std::mutex> lock(gCopiesLock);
    auto found = gCopies.find(context);
    if (found == gCopies.end()) return;
    freeCopies(found->second);
    gCopies.erase(found);
}

}  // namespace robian::recorder
