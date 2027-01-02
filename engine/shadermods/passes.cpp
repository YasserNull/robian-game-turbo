#include "passes.h"
#include "drawing.h"
#include "journal.h"
#include "scene.h"
#include "shadermods.h"
#include "state.h"
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <map>

namespace robian::shader_mods {
namespace passes {
namespace {
std::atomic<bool> gWorld{false}, gFrame{false};
const std::vector<Mod>* gMods = nullptr;  // from start() on

constexpr char kPicture[] = "robian_Picture", kPass[] = "robian_Pass_", kLast[] = "robian_Last_",
               kTexture[] = "robian_Texture_";
constexpr int kMostSamplers = 8;  // of one pass, without those of the scene

// The name behind |prefix|, "" for another.
std::string named(const std::string& sampler, const char* prefix) {
    const size_t length = std::strlen(prefix);
    return sampler.compare(0, length, prefix) == 0 ? sampler.substr(length) : "";
}

struct Sampler {
    enum class Kind { Picture, Pass, Last, Texture, Unknown } kind = Kind::Unknown;
    GLint location = -1;
    std::string name;
};
// One pass in one context: its program and what it draws in.
struct Made {
    bool tried = false, reads = false;  // |reads| the picture so far
    GLuint program = 0;
    scene::Ready ready;
    GLint size = -1;
    std::vector<Sampler> samplers;

    bool two = false;  // the one of the last frame is kept
    GLuint textures[2] = {}, framebuffers[2] = {};
    GLint width = 0, height = 0;
    int now = 0;
    unsigned ran = 0;  // the frame it drew in last
};
// The game's thread for drawing has one context; all of it lives and dies with it.
struct Local {
    EGLContext context = EGL_NO_CONTEXT;
    bool usable = false;
    std::map<const Pass*, Made> made;
    std::map<const Texture*, GLuint> textures;
    GLuint vertices = 0;
    GLuint between[2] = {}, betweenIn[2] = {};  // the picture on its way from one pass to the next
    GLenum betweenFormat = 0;
    GLint width = 0, height = 0;
    GLuint copy = 0, copyIn = 0;  // of the whole frame
    GLenum copyFormat = 0;
    GLint copyWidth = 0, copyHeight = 0;
    bool copyFailed = false;
    unsigned frame = 0;               // that is drawn now
    unsigned frames[2] = {~0u, ~0u};  // the last one of the frame's passes and of the world's
    // Which passes are on, as the settings were at |generation|.
    std::map<const Pass*, bool> on;
    unsigned generation = ~0u;
};
thread_local Local tLocal;

Local& local() {
    if (const EGLContext context = gl().currentContext(); context != tLocal.context) {
        tLocal = Local{};
        tLocal.context = context;
        tLocal.usable = version3();
    }
    return tLocal;
}

bool isOn(Local& local, const Mod& mod, const Pass& pass) {
    State& mods = *state();
    const unsigned now = mods.generation.load(std::memory_order_acquire);
    if (now != local.generation) {
        local.on.clear();
        local.generation = now;
    }
    const auto known = local.on.find(&pass);
    if (known != local.on.end()) return known->second;
    std::lock_guard<std::mutex> lock(mods.mutex);
    return local.on[&pass] = wantsPass(mod, pass, mods.now);
}

// The driver's words about the pass that is being made.
thread_local const std::string* tSource = nullptr;
void refused(GLuint, const std::string& words) {
    for (size_t at = 0; at < words.size();) {
        const size_t end = std::min(words.find('\n', at), words.size());
        if (end > at) log(ANDROID_LOG_ERROR, "  %s", words.substr(at, end - at).c_str());
        at = end + 1;
    }
    for (const int line : linesIn(words))
        if (const std::string place = placeOf(*tSource, line); !place.empty())
            log(ANDROID_LOG_ERROR, "  line %d is %s", line, place.c_str());
}

GLenum formatOf(const std::string& name) {
    static const std::map<std::string, GLenum> formats = {
        {"rgba8", GL_RGBA8},     {"rgb10a2", GL_RGB10_A2}, {"r8", GL_R8},     {"rg8", GL_RG8},
        {"rgba16f", GL_RGBA16F}, {"rg16f", GL_RG16F},      {"r16f", GL_R16F}, {"r11g11b10f", GL_R11F_G11F_B10F}};
    const auto found = formats.find(name);
    return found == formats.end() ? GL_RGBA8 : found->second;
}

const Pass* passOf(const Mod& mod, const std::string& output) {
    for (const Pass& pass : mod.passes)
        if (!output.empty() && pass.output == output) return &pass;
    return nullptr;
}
const Texture* textureOf(const Mod& mod, const std::string& name) {
    for (const Texture& texture : mod.textures)
        if (texture.name == name) return &texture;
    return nullptr;
}

// Whether something of |mod| samples what |pass| made a frame ago.
bool isKept(const Mod& mod, const Pass& pass) {
    // Itself, which it cannot read while it draws in it.
    if (pass.text.find(kPass + pass.output) != std::string::npos) return true;
    bool found = false;
    eachText(mod, [&](const std::string& text) { found |= text.find(kLast + pass.output) != std::string::npos; });
    return found;
}

void make(const Mod& mod, const Pass& pass, Made& made) {
    made.tried = true;
    const std::string source = passSource(mod, pass, state()->values);
    tSource = &source;
    log(ANDROID_LOG_INFO, "%s: %s draws on the %s", mod.id.c_str(), pass.name.c_str(), pass.world ? "world" : "frame");
    made.program = programOf(kWholeVertex, source.c_str(), refused);
    tSource = nullptr;
    if (!made.program) {
        log(ANDROID_LOG_ERROR, "%s: the driver refuses %s; it is left out", mod.id.c_str(), pass.name.c_str());
        return;
    }
    made.ready = scene::readyIn(made.program);
    made.size = gl().getUniformLocation(made.program, "robian_Size");
    made.two = !pass.output.empty() && isKept(mod, pass);
    GLint count = 0;
    gl().getProgramiv(made.program, GL_ACTIVE_UNIFORMS, &count);
    for (GLint i = 0; i < count; ++i) {
        char name[256] = {};
        GLint size = 0;
        GLenum type = 0;
        gl().getActiveUniform(made.program, GLuint(i), sizeof(name), nullptr, &size, &type, name);
        if (type != GL_SAMPLER_2D) continue;
        Sampler sampler;
        sampler.location = gl().getUniformLocation(made.program, name);
        if (std::find(std::begin(made.ready.samplers), std::end(made.ready.samplers), sampler.location) !=
            std::end(made.ready.samplers))
            continue;
        using Kind = Sampler::Kind;
        if (name == std::string(kPicture)) {
            sampler.kind = Kind::Picture;
            made.reads = true;
        } else if (sampler.name = named(name, kPass); passOf(mod, sampler.name)) {
            sampler.kind = Kind::Pass;
        } else if (sampler.name = named(name, kLast); passOf(mod, sampler.name)) {
            sampler.kind = Kind::Last;
        } else if (sampler.name = named(name, kTexture); textureOf(mod, sampler.name)) {
            sampler.kind = Kind::Texture;
        } else {
            log(ANDROID_LOG_WARN, "%s: %s has a sampler %s, which nothing is known of", mod.id.c_str(),
                pass.name.c_str(), name);
        }
        made.samplers.push_back(sampler);
    }
    if (made.samplers.size() > size_t(kMostSamplers)) {
        log(ANDROID_LOG_ERROR, "%s: %s has more than %d samplers; it is left out", mod.id.c_str(), pass.name.c_str(),
            kMostSamplers);
        gl().deleteProgram(made.program);
        made.program = 0;
        return;
    }
    ownProgram(made.program);
}

GLuint target(int unit, GLenum format, GLint width, GLint height, bool mipmaps, GLuint& framebuffer) {
    const GLuint made = shader_mods::texture(unit, format, width, height, mipmaps);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, mipmaps ? GL_LINEAR_MIPMAP_LINEAR : GL_LINEAR);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    gl().genFramebuffers(1, &framebuffer);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
    gl().framebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, made, 0);
    if (gl().checkFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) return made;
    gl().deleteFramebuffers(1, &framebuffer);
    gl().deleteTextures(1, &made);
    framebuffer = 0;
    return 0;
}

void clear(const Made& made) {
    const float none[4] = {};
    for (const GLuint framebuffer : made.framebuffers) {
        if (!framebuffer) continue;
        gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
        gl().clearBufferfv(GL_COLOR, 0, none);
    }
}

// Where |pass| draws, of the size for |picture|. False when the driver has no such texture.
bool sized(const Mod& mod, const Pass& pass, Made& made, const Picture& picture, int unit) {
    const auto side = [&](double asked, int whole) {
        return GLint(std::clamp(std::lround(asked <= 4 ? asked * whole : asked), 1L, 4096L));
    };
    const GLint width = side(pass.width, picture.width), height = side(pass.height, picture.height);
    if (made.textures[0] && made.width == width && made.height == height) return true;
    gl().deleteFramebuffers(2, made.framebuffers);
    gl().deleteTextures(2, made.textures);
    std::fill(made.textures, made.textures + 2, 0u);
    std::fill(made.framebuffers, made.framebuffers + 2, 0u);
    made.width = width;
    made.height = height;
    made.now = 0;
    clearErrors();
    for (int i = 0; i < (made.two ? 2 : 1); ++i) {
        GLuint& at = made.textures[i];
        at = target(unit, formatOf(pass.format), width, height, pass.mipmaps, made.framebuffers[i]);
        if (at) continue;
        if (i == 0)
            log(ANDROID_LOG_WARN, "%s: %s cannot draw in %s here; it gets rgba8", mod.id.c_str(), pass.name.c_str(),
                pass.format.c_str());
        at = target(unit, GL_RGBA8, width, height, pass.mipmaps, made.framebuffers[i]);
        if (!at) return false;
    }
    clear(made);
    return true;
}

GLuint uploaded(Local& local, const Texture& texture, int unit) {
    GLuint& made = local.textures[&texture];
    if (made) return made;
    const std::pair<GLenum, GLint> unpack[] = {
        {GL_UNPACK_ALIGNMENT, 4}, {GL_UNPACK_ROW_LENGTH, 0}, {GL_UNPACK_SKIP_ROWS, 0}, {GL_UNPACK_SKIP_PIXELS, 0}};
    GLint was[4];
    for (int i = 0; i < 4; ++i) {
        was[i] = integer(unpack[i].first);
        gl().pixelStorei(unpack[i].first, unpack[i].second);
    }
    const GLint buffer = integer(GL_PIXEL_UNPACK_BUFFER_BINDING);
    if (buffer) gl().bindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    made = shader_mods::texture(unit, GL_RGBA8, texture.width, texture.height, texture.mipmaps);
    gl().texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, texture.width, texture.height, GL_RGBA, GL_UNSIGNED_BYTE,
                       texture.pixels.data());
    if (texture.mipmaps) gl().generateMipmap(GL_TEXTURE_2D);
    const GLint filter = texture.nearest ? GL_NEAREST : GL_LINEAR, wrap = texture.clamp ? GL_CLAMP_TO_EDGE : GL_REPEAT;
    if (!texture.mipmaps) gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap);
    gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap);
    if (buffer) gl().bindBuffer(GL_PIXEL_UNPACK_BUFFER, GLuint(buffer));
    for (int i = 0; i < 4; ++i) gl().pixelStorei(unpack[i].first, was[i]);
    return made;
}

// The texture of |sampler| in a shader of |mod|.
GLuint pictureOf(Local& local, const Mod& mod, const Sampler& sampler, int unit) {
    if (sampler.kind == Sampler::Kind::Texture) return uploaded(local, *textureOf(mod, sampler.name), unit);
    const auto found = local.made.find(passOf(mod, sampler.name));
    if (found == local.made.end()) return 0;
    const Made& made = found->second;
    // Once it drew in this frame, the one before is in the other texture.
    const bool other = sampler.kind == Sampler::Kind::Last && made.two && made.ran == local.frame;
    return made.textures[other ? 1 - made.now : made.now];
}

// Draws |pass| with |from| as the picture so far, in the framebuffer that is bound.
void drawPass(Local& local, const Mod& mod, const Made& made, GLuint from, GLint width, GLint height,
              const Picture& picture) {
    if (journal::on())
        for (const Pass& pass : mod.passes)
            if (const auto found = local.made.find(&pass); found != local.made.end() && &found->second == &made)
                journal::tally(mod.id + ": " + pass.name + " drawn");
    gl().useProgram(made.program);
    scene::give(made.ready);
    const float size[4] = {float(width), float(height), 1.f / float(width), 1.f / float(height)};
    if (made.size >= 0) gl().uniform4fv(made.size, 1, size);
    int unit = picture.firstUnit - 1;
    for (const Sampler& sampler : made.samplers) {
        GLuint texture = 0;
        if (sampler.kind == Sampler::Kind::Picture)
            texture = from;
        else if (sampler.kind != Sampler::Kind::Unknown)
            texture = pictureOf(local, mod, sampler, unit);
        gl().activeTexture(GLenum(GL_TEXTURE0 + unit));
        gl().bindTexture(GL_TEXTURE_2D, texture);
        gl().bindSampler(GLuint(unit), 0);
        gl().uniform1i(sampler.location, unit--);
    }
    gl().viewport(0, 0, width, height);
    gl().drawArrays(GL_TRIANGLES, 0, 3);
}

// The game's framebuffer to draw on, only its first texture: a pass knows nothing of the others.
class Onto {
public:
    explicit Onto(GLuint framebuffer) {
        gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
        if (!framebuffer) return;
        const GLint most = std::min(integer(GL_MAX_DRAW_BUFFERS), 16);
        for (GLint i = 0; i < most; ++i) buffers_.push_back(GLenum(integer(GLenum(GL_DRAW_BUFFER0 + i))));
        while (!buffers_.empty() && buffers_.back() == GL_NONE) buffers_.pop_back();
        if (buffers_.size() < 2) {
            buffers_.clear();
            return;
        }
        std::vector<GLenum> first(buffers_.size(), GL_NONE);
        first[0] = buffers_[0];
        gl().drawBuffers(GLsizei(first.size()), first.data());
    }
    ~Onto() {
        if (!buffers_.empty()) gl().drawBuffers(GLsizei(buffers_.size()), buffers_.data());
    }
    Onto(const Onto&) = delete;
    Onto& operator=(const Onto&) = delete;

private:
    std::vector<GLenum> buffers_;
};

// A copy of the whole frame, which no one has made yet.
GLuint copyFrame(Local& local, const Picture& picture, GLenum& format) {
    if (local.copyFailed) return 0;
    const int unit = picture.firstUnit - 1;
    if (!local.copyIn) gl().genFramebuffers(1, &local.copyIn);
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, picture.framebuffer);
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, local.copyIn);
    if (local.copy && local.copyWidth == picture.width && local.copyHeight == picture.height) {
        gl().blitFramebuffer(0, 0, picture.width, picture.height, 0, 0, picture.width, picture.height,
                             GL_COLOR_BUFFER_BIT, GL_NEAREST);
    } else {
        gl().deleteTextures(1, &local.copy);
        local.copy = 0;
        local.copyWidth = picture.width;
        local.copyHeight = picture.height;
        if (!copied(picture.width, picture.height, GL_COLOR_BUFFER_BIT, false,
                    {GL_RGBA8, GL_RGB8, GL_RGB565, GL_RGB10_A2, GL_SRGB8_ALPHA8, GL_RGBA16F}, local.copyFormat,
                    local.copy, unit)) {
            log(ANDROID_LOG_ERROR, "passes: off for the frame, its picture (%dx%d) cannot be copied", picture.width,
                picture.height);
            local.copyFailed = true;
            return 0;
        }
        gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        gl().texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    }
    format = local.copyFormat;
    return local.copy;
}

// The two textures the picture goes through when more than one pass changes it.
bool makeBetween(Local& local, const Picture& picture, GLenum format) {
    if (local.between[0] && local.width == picture.width && local.height == picture.height &&
        local.betweenFormat == format)
        return true;
    gl().deleteFramebuffers(2, local.betweenIn);
    gl().deleteTextures(2, local.between);
    local.width = picture.width;
    local.height = picture.height;
    local.betweenFormat = format;
    for (int i = 0; i < 2; ++i) {
        local.between[i] =
            target(picture.firstUnit - 1, format, picture.width, picture.height, false, local.betweenIn[i]);
        if (!local.between[i])
            local.between[i] =
                target(picture.firstUnit - 1, GL_RGBA8, picture.width, picture.height, false, local.betweenIn[i]);
        if (!local.between[i]) return false;
    }
    return true;
}
}  // namespace

void start(const std::vector<Mod>& mods) {
    gMods = &mods;
    for (const Mod& mod : mods)
        for (const Pass& pass : mod.passes) (pass.world ? gWorld : gFrame).store(true, std::memory_order_release);
}
bool wantsWorld() { return gWorld.load(std::memory_order_acquire); }
bool wantsFrame() { return gFrame.load(std::memory_order_acquire); }

void draw(const Picture& picture) {
    if (!(picture.world ? wantsWorld() : wantsFrame()) || !ready()) return;
    Local& local = passes::local();
    if (!local.usable || picture.firstUnit <= kMostSamplers || picture.width < 1 || picture.height < 1) return;
    if (local.frames[picture.world] == picture.frame || integer(GL_TRANSFORM_FEEDBACK_ACTIVE)) return;
    local.frames[picture.world] = picture.frame;

    struct Turn {
        const Mod* mod;
        const Pass* pass;
        Made* made;
    };
    std::vector<Turn> turns;
    size_t left = 0;  // that change the picture
    for (const Mod& mod : *gMods)
        for (const Pass& pass : mod.passes) {
            if (pass.world != picture.world) continue;
            if (!isOn(local, mod, pass)) {
                journal::once("%s: %s is off by the setting %s", mod.id.c_str(), pass.name.c_str(),
                              pass.setting.c_str());
                continue;
            }
            Made& made = local.made[&pass];
            if (made.tried && !made.program) {
                journal::once("%s: %s is left out, see why above", mod.id.c_str(), pass.name.c_str());
                continue;
            }
            turns.push_back({&mod, &pass, &made});
        }
    if (turns.empty()) return;
    local.frame = picture.frame;

    const Own own;
    GLint viewport[4], mask[4];
    gl().getIntegerv(GL_VIEWPORT, viewport);
    gl().getIntegerv(GL_COLOR_WRITEMASK, mask);
    const GLint program = integer(GL_CURRENT_PROGRAM), vertices = integer(GL_VERTEX_ARRAY_BINDING),
                active = integer(GL_ACTIVE_TEXTURE), read = integer(GL_READ_FRAMEBUFFER_BINDING),
                drawn = integer(GL_DRAW_FRAMEBUFFER_BINDING);
    {
        const Switched depth(GL_DEPTH_TEST, false), stencil(GL_STENCIL_TEST, false), scissor(GL_SCISSOR_TEST, false),
            blend(GL_BLEND, false), cull(GL_CULL_FACE, false), discard(GL_RASTERIZER_DISCARD, false),
            coverage(GL_SAMPLE_COVERAGE, false), alpha(GL_SAMPLE_ALPHA_TO_COVERAGE, false);
        gl().colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        if (!local.vertices) gl().genVertexArrays(1, &local.vertices);
        gl().bindVertexArray(local.vertices);
        for (const Turn& turn : turns)
            if (!turn.made->tried) make(*turn.mod, *turn.pass, *turn.made);
        turns.erase(std::remove_if(turns.begin(), turns.end(), [](const Turn& turn) { return !turn.made->program; }),
                    turns.end());
        bool reads = false;
        for (const Turn& turn : turns) {
            left += turn.pass->output.empty();
            reads |= turn.made->reads;
        }
        GLuint from = picture.texture;
        GLenum format = picture.format ? picture.format : GL_RGBA8;
        if (reads && !from) from = copyFrame(local, picture, format);
        const bool possible = (from || !reads) && (left < 2 || makeBetween(local, picture, format));
        if (!possible)
            journal::once("passes: none drawn on the %s: %s", picture.world ? "world" : "frame",
                          from || !reads ? "no textures between them" : "no copy of the picture");
        int next = 0;
        for (const Turn& turn : turns) {
            if (!possible) break;
            Made& made = *turn.made;
            if (!turn.pass->output.empty()) {
                if (!sized(*turn.mod, *turn.pass, made, picture, picture.firstUnit - 1)) {
                    log(ANDROID_LOG_ERROR, "%s: the driver has no texture for %s; it is left out", turn.mod->id.c_str(),
                        turn.pass->name.c_str());
                    gl().deleteProgram(made.program);
                    made.program = 0;
                    continue;
                }
                // What was kept is of another place after a menu.
                if (made.two && picture.frame - made.ran > 3) clear(made);
                const int to = made.two ? 1 - made.now : made.now;
                gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, made.framebuffers[to]);
                drawPass(local, *turn.mod, made, from, made.width, made.height, picture);
                made.now = to;
                made.ran = local.frame;
                if (turn.pass->mipmaps) {
                    gl().activeTexture(GLenum(GL_TEXTURE0 + picture.firstUnit - 1));
                    gl().bindTexture(GL_TEXTURE_2D, made.textures[to]);
                    gl().generateMipmap(GL_TEXTURE_2D);
                }
            } else if (--left) {
                gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, local.betweenIn[next]);
                drawPass(local, *turn.mod, made, from, picture.width, picture.height, picture);
                from = local.between[next];
                next = 1 - next;
            } else {
                const Onto onto(picture.framebuffer);
                // A window whose alpha is not 1 would be seen through.
                gl().colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_FALSE);
                drawPass(local, *turn.mod, made, from, picture.width, picture.height, picture);
                gl().colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            }
        }
    }
    gl().colorMask(GLboolean(mask[0]), GLboolean(mask[1]), GLboolean(mask[2]), GLboolean(mask[3]));
    gl().useProgram(GLuint(program));
    gl().bindVertexArray(GLuint(vertices));
    gl().bindFramebuffer(GL_READ_FRAMEBUFFER, GLuint(read));
    gl().bindFramebuffer(GL_DRAW_FRAMEBUFFER, GLuint(drawn));
    gl().viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
    gl().activeTexture(GLenum(active));
    scene::bindPicturesAgain();
}

namespace {
// The first mod that has it: a game's shader can be of several mods.
const Mod* ownerOf(const std::string& name, Sampler& sampler) {
    if (!gMods) return nullptr;
    using Kind = Sampler::Kind;
    for (const Mod& mod : *gMods)
        for (const auto& [prefix, kind] :
             {std::pair{kPass, Kind::Pass}, {kLast, Kind::Last}, {kTexture, Kind::Texture}}) {
            const std::string its = named(name, prefix);
            if (its.empty() || !(kind == Kind::Texture ? textureOf(mod, its) != nullptr : passOf(mod, its) != nullptr))
                continue;
            sampler.kind = kind;
            sampler.name = its;
            return &mod;
        }
    return nullptr;
}
}  // namespace

bool known(const std::string& name) {
    Sampler sampler;
    return ownerOf(name, sampler) != nullptr;
}
unsigned texture(const std::string& name, int unit) {
    Sampler sampler;
    const Mod* mod = ownerOf(name, sampler);
    Local& local = passes::local();
    return mod && local.usable ? pictureOf(local, *mod, sampler, unit) : 0;
}
}  // namespace passes

bool wantsFrame() { return passes::wantsFrame(); }
void finish(unsigned framebuffer, int width, int height) {
    if (!passes::wantsFrame() || !ready() || !version3()) return;
    passes::Picture picture;
    picture.framebuffer = framebuffer;
    picture.width = width;
    picture.height = height;
    picture.frame = scene::frames() - 1;  // the one that ended just now
    const Own own;
    picture.firstUnit = integer(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) - scene::kUnits;
    passes::draw(picture);
}
}  // namespace robian::shader_mods
