// RenderLog for GLES: the generated wrappers, and the observers that turn
// GLES's state machine into something readable: which framebuffer each draw
// goes to and what is attached to it (depth!), shader sources, the uniforms of
// each program and their values, uniform buffer contents, and per frame the
// list of passes (framebuffer, draws, depth test, clears, invalidations).
#include "internal.h"
#include "../shadermods/gles_kept.h"
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
// gl32.h only for its types and enums: the Magisk build force-includes
// gl_runtime.h, which turns GL names into macros, so prototypes would expand.
#undef GL_GLES_PROTOTYPES
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl32.h>
#include <algorithm>
#include <cmath>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <vector>

namespace robian::shader_dump {
#include "generated/gles_shader_observers.inc"
}
namespace robian::shader_mods {
#include "generated/gles_mod_changes.inc"
}

namespace robian::render_log {
namespace gles {
namespace {
constexpr Api kApi = Api::Gles;
}
#include "generated/gles_observers.inc"
namespace {
void* gOriginals[512][kSlots];
void* gTargets[512][kExports];
void* original(int index, int slot) { return gOriginals[index][slot]; }
#include "generated/gles_calls.inc"
static_assert(kCount <= kMaxPerApi, "raise kMaxPerApi");

template <class F>
F driver(int index) {
    return reinterpret_cast<F>(anyOriginal(glesTable(), index));
}

struct Image {  // a texture's level 0 or a renderbuffer
    int width = 0, height = 0, samples = 0;
    unsigned format = 0;
};
struct Attachment {
    bool renderbuffer = false;
    unsigned id = 0;
};
struct Framebuffer {
    std::map<unsigned, Attachment> attachments;  // GL attachment point -> image
};
struct Uniform {
    std::string name;
    unsigned type = 0;
    int size = 0;
};
struct Program {
    std::map<int, Uniform> uniforms;  // location -> uniform
    std::set<int> loggedLocations;    // values logged once outside captures
};
struct Pass {
    unsigned framebuffer = 0;
    int draws = 0, depthTestedDraws = 0;
    long long vertices = 0;
    unsigned clearMask = 0;
    int viewport[4] = {};
    std::vector<unsigned> programs;
    std::vector<unsigned> invalidated;
};
struct Mapping {
    void* pointer = nullptr;
    long long offset = 0, length = 0;
    unsigned target = 0;
};

std::mutex gMutex;
std::map<unsigned, unsigned> gShaderTypes;
std::map<unsigned, Program> gPrograms;
std::map<unsigned, Image> gTextures, gRenderbuffers;
std::map<unsigned, Framebuffer> gFramebuffers;
std::map<unsigned, unsigned> gBoundBuffers;  // target -> buffer
std::map<unsigned, Mapping> gMappings;       // buffer -> mapping
std::set<unsigned> gUniformBuffers;          // buffers ever bound as uniform buffers
unsigned gActiveUnit = 0;
std::map<std::pair<unsigned, unsigned>, unsigned> gBoundTextures;  // (unit, target) -> texture
unsigned gRenderbuffer = 0;
unsigned gDrawFramebuffer = 0, gReadFramebuffer = 0;
unsigned gProgram = 0;
bool gDepthTest = false, gDepthWrite = true;
int gViewport[4] = {};
std::vector<Pass> gPasses;

const char* shaderTypeName(unsigned type) {
    switch (type) {
        case GL_VERTEX_SHADER:
            return "vertex";
        case GL_FRAGMENT_SHADER:
            return "fragment";
        case GL_COMPUTE_SHADER:
            return "compute";
        default:
            return "other";
    }
}
const char* attachmentName(unsigned point, char* buffer, size_t size) {
    switch (point) {
        case GL_DEPTH_ATTACHMENT:
            return "DEPTH";
        case GL_STENCIL_ATTACHMENT:
            return "STENCIL";
        case GL_DEPTH_STENCIL_ATTACHMENT:
            return "DEPTH_STENCIL";
        case GL_DEPTH:
            return "DEPTH";
        case GL_STENCIL:
            return "STENCIL";
        case GL_COLOR:
            return "COLOR";
        default:
            if (point >= GL_COLOR_ATTACHMENT0 && point < GL_COLOR_ATTACHMENT0 + 32) {
                std::snprintf(buffer, size, "COLOR%u", point - GL_COLOR_ATTACHMENT0);
                return buffer;
            }
            std::snprintf(buffer, size, "0x%x", point);
            return buffer;
    }
}
std::string describe(const Image* image) {
    if (!image) return "?";
    char format[16];
    char text[96];
    std::snprintf(text, sizeof(text), "%dx%d %s%s", image->width, image->height,
                  glFormatName(image->format, format, sizeof(format)),
                  image->samples > 1 ? (" x" + std::to_string(image->samples)).c_str() : "");
    return text;
}
const Image* imageOf(const Attachment& a) {
    auto& images = a.renderbuffer ? gRenderbuffers : gTextures;
    auto found = images.find(a.id);
    return found == images.end() ? nullptr : &found->second;
}
std::string describeFramebuffer(unsigned id) {
    if (id == 0) return "fbo 0 (window)";
    auto found = gFramebuffers.find(id);
    std::string text = "fbo " + std::to_string(id);
    if (found == gFramebuffers.end()) return text + " (no attachments seen)";
    for (const auto& [point, attachment] : found->second.attachments) {
        char name[16];
        text += std::string(" ") + attachmentName(point, name, sizeof(name)) + "=" +
                (attachment.renderbuffer ? "rb " : "tex ") + std::to_string(attachment.id) + " " +
                describe(imageOf(attachment));
    }
    return text;
}
bool hasDepth(unsigned id) {
    auto found = gFramebuffers.find(id);
    if (found == gFramebuffers.end()) return false;
    for (const auto& [point, attachment] : found->second.attachments)
        if (point == GL_DEPTH_ATTACHMENT || point == GL_DEPTH_STENCIL_ATTACHMENT) return true;
    return false;
}
Pass& currentPass() {
    if (gPasses.empty() || gPasses.back().framebuffer != gDrawFramebuffer) {
        gPasses.push_back({});
        gPasses.back().framebuffer = gDrawFramebuffer;
        std::copy(gViewport, gViewport + 4, gPasses.back().viewport);
    }
    return gPasses.back();
}
void draw(long long vertices) {
    std::lock_guard<std::mutex> lock(gMutex);
    Pass& pass = currentPass();
    ++pass.draws;
    if (gDepthTest) ++pass.depthTestedDraws;
    pass.vertices += vertices;
    if (std::find(pass.programs.begin(), pass.programs.end(), gProgram) == pass.programs.end() &&
        pass.programs.size() < 16)
        pass.programs.push_back(gProgram);
}
unsigned boundTexture(unsigned target) {
    auto found = gBoundTextures.find({gActiveUnit, target});
    return found == gBoundTextures.end() ? 0 : found->second;
}
unsigned framebufferFor(unsigned target) { return target == GL_READ_FRAMEBUFFER ? gReadFramebuffer : gDrawFramebuffer; }
void attach(unsigned target, unsigned point, bool renderbuffer, unsigned id) {
    std::lock_guard<std::mutex> lock(gMutex);
    const unsigned fbo = framebufferFor(target);
    auto& attachments = gFramebuffers[fbo].attachments;
    if (id == 0)
        attachments.erase(point);
    else
        attachments[point] = {renderbuffer, id};
    emitf("fbo: %s", describeFramebuffer(fbo).c_str());
}

// Floats of a uniform or a buffer, on as many lines as needed (16 a line).
void emitFloats(const char* prefix, const float* values, int count) {
    if (!values) return;
    count = std::min(count, 256);
    for (int start = 0; start < count; start += 16) {
        char line[512];
        int length = std::snprintf(line, sizeof(line), "%s[%d..]", prefix, start);
        for (int i = start; i < std::min(count, start + 16) && length < int(sizeof(line)) - 16; ++i)
            length += std::snprintf(line + length, sizeof(line) - length, " %.6g", values[i]);
        emit(line);
    }
}
// A 4x4 projection keeps w = -z: column-major m[11] = -1 and m[15] = 0.
bool looksLikeProjection(const float* m, bool transpose) {
    const float w = transpose ? m[14] : m[11];
    const float last = m[15];
    return std::fabs(std::fabs(w) - 1.f) < 1e-3f && std::fabs(last) < 1e-3f;
}
void uniform(int location, int components, int count, const float* values, bool matrix, bool transpose) {
    std::string name = "?";
    bool first = false;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto program = gPrograms.find(gProgram);
        if (program != gPrograms.end()) {
            auto found = program->second.uniforms.find(location);
            if (found != program->second.uniforms.end()) name = found->second.name;
            first = program->second.loggedLocations.insert(location).second;
        }
    }
    if (!capturing() && !first) return;
    char prefix[200];
    std::snprintf(
        prefix, sizeof(prefix), "uniform prog %u loc %d %s %s%d x%d%s%s", gProgram, location, name.c_str(),
        matrix ? "mat" : "vec", components, count, transpose ? " transposed" : "",
        matrix && components == 4 && values && looksLikeProjection(values, transpose) ? " (projection?)" : "");
    emitFloats(prefix, values, matrix ? components * components * count : components * count);
}
void bufferData(unsigned target, long long offset, long long size, const void* data) {
    if (!data || !capturing()) return;
    unsigned buffer = 0;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        buffer = gBoundBuffers[target];
        if (target == GL_UNIFORM_BUFFER) gUniformBuffers.insert(buffer);
        if (!gUniformBuffers.count(buffer)) return;
    }
    char prefix[96];
    std::snprintf(prefix, sizeof(prefix), "ubo buffer %u offset %lld size %lld floats", buffer, offset, size);
    emitFloats(prefix, static_cast<const float*>(data), int(std::min<long long>(size / 4, 256)));
}
}  // namespace

// --- observers -------------------------------------------------------------

void before_glShaderSource(GLuint shader, GLsizei count, const GLchar* const* string, const GLint* length) {
    std::string source;
    for (GLsizei i = 0; string && i < count && source.size() < 65536; ++i) {
        if (!string[i]) continue;
        if (length && length[i] >= 0)
            source.append(string[i], size_t(length[i]));
        else
            source.append(string[i]);
    }
    unsigned type = 0;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        type = gShaderTypes[shader];
    }
    emitf("shader %u %s source, %zu bytes:", shader, shaderTypeName(type), source.size());
    size_t start = 0;
    int line = 1;
    while (start < source.size()) {
        size_t end = source.find('\n', start);
        if (end == std::string::npos) end = source.size();
        emitf("shader %u | %3d %.900s", shader, line++, source.substr(start, end - start).c_str());
        start = end + 1;
    }
}
void after_glCreateShader(GLuint result, GLenum type) {
    std::lock_guard<std::mutex> lock(gMutex);
    gShaderTypes[result] = type;
}
void after_glCreateProgram(GLuint result) {
    std::lock_guard<std::mutex> lock(gMutex);
    gPrograms[result];
}
void after_glLinkProgram(GLuint program) {
    auto getProgram = driver<void (*)(GLuint, GLenum, GLint*)>(k_glGetProgramiv);
    auto getUniform =
        driver<void (*)(GLuint, GLuint, GLsizei, GLsizei*, GLint*, GLenum*, GLchar*)>(k_glGetActiveUniform);
    auto location = driver<GLint (*)(GLuint, const GLchar*)>(k_glGetUniformLocation);
    auto attached = driver<void (*)(GLuint, GLsizei, GLsizei*, GLuint*)>(k_glGetAttachedShaders);
    auto blockName = driver<void (*)(GLuint, GLuint, GLsizei, GLsizei*, GLchar*)>(k_glGetActiveUniformBlockName);
    auto blockInfo = driver<void (*)(GLuint, GLuint, GLenum, GLint*)>(k_glGetActiveUniformBlockiv);
    auto getAttribute =
        driver<void (*)(GLuint, GLuint, GLsizei, GLsizei*, GLint*, GLenum*, GLchar*)>(k_glGetActiveAttrib);
    if (!getProgram || !getUniform || !location) return;
    GLint linked = 0, uniforms = 0, blocks = 0, attributes = 0;
    getProgram(program, GL_LINK_STATUS, &linked);
    getProgram(program, GL_ACTIVE_UNIFORMS, &uniforms);
    getProgram(program, GL_ACTIVE_UNIFORM_BLOCKS, &blocks);
    getProgram(program, GL_ACTIVE_ATTRIBUTES, &attributes);
    GLuint shaders[8] = {};
    GLsizei shaderCount = 0;
    if (attached) attached(program, 8, &shaderCount, shaders);
    std::string list;
    for (GLsizei i = 0; i < shaderCount; ++i) list += " " + std::to_string(shaders[i]);
    emitf("program %u linked=%d shaders%s, %d uniforms, %d uniform blocks, %d attributes", program, linked,
          list.c_str(), uniforms, blocks, attributes);
    Program info;
    for (GLint i = 0; i < uniforms && i < 512; ++i) {
        char name[128] = {};
        GLint size = 0;
        GLenum type = 0;
        getUniform(program, GLuint(i), sizeof(name), nullptr, &size, &type, name);
        const GLint where = location(program, name);
        emitf("program %u uniform %s loc %d type 0x%x size %d", program, name, where, type, size);
        if (where >= 0) info.uniforms[where] = {name, type, size};
    }
    for (GLint i = 0; blockName && blockInfo && i < blocks && i < 64; ++i) {
        char name[128] = {};
        GLint binding = -1, bytes = 0;
        blockName(program, GLuint(i), sizeof(name), nullptr, name);
        blockInfo(program, GLuint(i), GL_UNIFORM_BLOCK_BINDING, &binding);
        blockInfo(program, GLuint(i), GL_UNIFORM_BLOCK_DATA_SIZE, &bytes);
        emitf("program %u uniform block %s binding %d size %d bytes", program, name, binding, bytes);
    }
    for (GLint i = 0; getAttribute && i < attributes && i < 32; ++i) {
        char name[128] = {};
        GLint size = 0;
        GLenum type = 0;
        getAttribute(program, GLuint(i), sizeof(name), nullptr, &size, &type, name);
        emitf("program %u attribute %s type 0x%x size %d", program, name, type, size);
    }
    std::lock_guard<std::mutex> lock(gMutex);
    gPrograms[program] = std::move(info);
}
void before_glUseProgram(GLuint program) {
    std::lock_guard<std::mutex> lock(gMutex);
    gProgram = program;
}
void before_glBindFramebuffer(GLenum target, GLuint framebuffer) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (target == GL_FRAMEBUFFER || target == GL_DRAW_FRAMEBUFFER) gDrawFramebuffer = framebuffer;
    if (target == GL_FRAMEBUFFER || target == GL_READ_FRAMEBUFFER) gReadFramebuffer = framebuffer;
}
void before_glFramebufferTexture2D(GLenum target, GLenum attachment, GLenum, GLuint texture, GLint level) {
    if (level == 0) attach(target, attachment, false, texture);
}
void before_glFramebufferRenderbuffer(GLenum target, GLenum attachment, GLenum, GLuint renderbuffer) {
    attach(target, attachment, true, renderbuffer);
}
void before_glFramebufferTextureLayer(GLenum target, GLenum attachment, GLuint texture, GLint level, GLint) {
    if (level == 0) attach(target, attachment, false, texture);
}
void before_glActiveTexture(GLenum texture) {
    std::lock_guard<std::mutex> lock(gMutex);
    gActiveUnit = texture - GL_TEXTURE0;
}
void before_glBindTexture(GLenum target, GLuint texture) {
    std::lock_guard<std::mutex> lock(gMutex);
    gBoundTextures[{gActiveUnit, target}] = texture;
}
void before_glBindRenderbuffer(GLenum, GLuint renderbuffer) {
    std::lock_guard<std::mutex> lock(gMutex);
    gRenderbuffer = renderbuffer;
}
void before_glTexStorage2D(GLenum target, GLsizei, GLenum internalformat, GLsizei width, GLsizei height) {
    std::lock_guard<std::mutex> lock(gMutex);
    const unsigned texture = boundTexture(target);
    gTextures[texture] = {width, height, 0, internalformat};
    if (glIsDepthFormat(internalformat)) emitf("depth texture %u %s", texture, describe(&gTextures[texture]).c_str());
}
void before_glTexImage2D(GLenum target, GLint level, GLint internalformat, GLsizei width, GLsizei height, GLint, GLenum,
                         GLenum, const void*) {
    if (level != 0 || target != GL_TEXTURE_2D) return;
    std::lock_guard<std::mutex> lock(gMutex);
    const unsigned texture = boundTexture(target);
    gTextures[texture] = {width, height, 0, unsigned(internalformat)};
    if (glIsDepthFormat(unsigned(internalformat)))
        emitf("depth texture %u %s", texture, describe(&gTextures[texture]).c_str());
}
void before_glRenderbufferStorage(GLenum, GLenum internalformat, GLsizei width, GLsizei height) {
    std::lock_guard<std::mutex> lock(gMutex);
    gRenderbuffers[gRenderbuffer] = {width, height, 0, internalformat};
    if (glIsDepthFormat(internalformat))
        emitf("depth renderbuffer %u %s", gRenderbuffer, describe(&gRenderbuffers[gRenderbuffer]).c_str());
}
void before_glRenderbufferStorageMultisample(GLenum, GLsizei samples, GLenum internalformat, GLsizei width,
                                             GLsizei height) {
    std::lock_guard<std::mutex> lock(gMutex);
    gRenderbuffers[gRenderbuffer] = {width, height, samples, internalformat};
    if (glIsDepthFormat(internalformat))
        emitf("depth renderbuffer %u %s", gRenderbuffer, describe(&gRenderbuffers[gRenderbuffer]).c_str());
}
void before_glRenderbufferStorageMultisampleEXT(GLenum target, GLsizei samples, GLenum internalformat, GLsizei width,
                                                GLsizei height) {
    before_glRenderbufferStorageMultisample(target, samples, internalformat, width, height);
}
void before_glEnable(GLenum cap) {
    if (cap != GL_DEPTH_TEST) return;
    std::lock_guard<std::mutex> lock(gMutex);
    gDepthTest = true;
}
void before_glDisable(GLenum cap) {
    if (cap != GL_DEPTH_TEST) return;
    std::lock_guard<std::mutex> lock(gMutex);
    gDepthTest = false;
}
void before_glDepthMask(GLboolean flag) {
    std::lock_guard<std::mutex> lock(gMutex);
    gDepthWrite = flag != GL_FALSE;
}
void before_glViewport(GLint x, GLint y, GLsizei width, GLsizei height) {
    std::lock_guard<std::mutex> lock(gMutex);
    gViewport[0] = x;
    gViewport[1] = y;
    gViewport[2] = width;
    gViewport[3] = height;
    if (!gPasses.empty() && gPasses.back().framebuffer == gDrawFramebuffer && gPasses.back().draws == 0)
        std::copy(gViewport, gViewport + 4, gPasses.back().viewport);
}
void before_glClear(GLbitfield mask) {
    std::lock_guard<std::mutex> lock(gMutex);
    currentPass().clearMask |= mask;
}
void before_glInvalidateFramebuffer(GLenum target, GLsizei count, const GLenum* attachments) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (target == GL_READ_FRAMEBUFFER) return;
    Pass& pass = currentPass();
    for (GLsizei i = 0; attachments && i < count && i < 8; ++i) pass.invalidated.push_back(attachments[i]);
}
void before_glDiscardFramebufferEXT(GLenum target, GLsizei count, const GLenum* attachments) {
    before_glInvalidateFramebuffer(target, count, attachments);
}
void before_glDrawArrays(GLenum, GLint, GLsizei count) { draw(count); }
void before_glDrawElements(GLenum, GLsizei count, GLenum, const void*) { draw(count); }
void before_glDrawArraysInstanced(GLenum, GLint, GLsizei count, GLsizei instances) {
    draw((long long)count * instances);
}
void before_glDrawElementsInstanced(GLenum, GLsizei count, GLenum, const void*, GLsizei instances) {
    draw((long long)count * instances);
}
void before_glDrawRangeElements(GLenum, GLuint, GLuint, GLsizei count, GLenum, const void*) { draw(count); }
void before_glDrawArraysIndirect(GLenum, const void*) { draw(0); }
void before_glDrawElementsIndirect(GLenum, GLenum, const void*) { draw(0); }
void before_glDrawElementsBaseVertex(GLenum, GLsizei count, GLenum, const void*, GLint) { draw(count); }
void before_glDrawRangeElementsBaseVertex(GLenum, GLuint, GLuint, GLsizei count, GLenum, const void*, GLint) {
    draw(count);
}
void before_glDrawElementsInstancedBaseVertex(GLenum, GLsizei count, GLenum, const void*, GLsizei instances, GLint) {
    draw((long long)count * instances);
}
void before_glDrawElementsBaseVertexEXT(GLenum, GLsizei count, GLenum, const void*, GLint) { draw(count); }
void before_glDrawArraysInstancedEXT(GLenum, GLint, GLsizei count, GLsizei instances) {
    draw((long long)count * instances);
}
void before_glDrawElementsInstancedEXT(GLenum, GLsizei count, GLenum, const void*, GLsizei instances) {
    draw((long long)count * instances);
}
void before_glUniform1fv(GLint location, GLsizei count, const GLfloat* value) {
    uniform(location, 1, count, value, false, false);
}
void before_glUniform2fv(GLint location, GLsizei count, const GLfloat* value) {
    uniform(location, 2, count, value, false, false);
}
void before_glUniform3fv(GLint location, GLsizei count, const GLfloat* value) {
    uniform(location, 3, count, value, false, false);
}
void before_glUniform4fv(GLint location, GLsizei count, const GLfloat* value) {
    uniform(location, 4, count, value, false, false);
}
void before_glUniform1f(GLint location, GLfloat v0) { uniform(location, 1, 1, &v0, false, false); }
void before_glUniform2f(GLint location, GLfloat v0, GLfloat v1) {
    const float v[2] = {v0, v1};
    uniform(location, 2, 1, v, false, false);
}
void before_glUniform3f(GLint location, GLfloat v0, GLfloat v1, GLfloat v2) {
    const float v[3] = {v0, v1, v2};
    uniform(location, 3, 1, v, false, false);
}
void before_glUniform4f(GLint location, GLfloat v0, GLfloat v1, GLfloat v2, GLfloat v3) {
    const float v[4] = {v0, v1, v2, v3};
    uniform(location, 4, 1, v, false, false);
}
void before_glUniformMatrix2fv(GLint location, GLsizei count, GLboolean transpose, const GLfloat* value) {
    uniform(location, 2, count, value, true, transpose != GL_FALSE);
}
void before_glUniformMatrix3fv(GLint location, GLsizei count, GLboolean transpose, const GLfloat* value) {
    uniform(location, 3, count, value, true, transpose != GL_FALSE);
}
void before_glUniformMatrix4fv(GLint location, GLsizei count, GLboolean transpose, const GLfloat* value) {
    uniform(location, 4, count, value, true, transpose != GL_FALSE);
}
void before_glBindBuffer(GLenum target, GLuint buffer) {
    std::lock_guard<std::mutex> lock(gMutex);
    gBoundBuffers[target] = buffer;
    if (target == GL_UNIFORM_BUFFER) gUniformBuffers.insert(buffer);
}
void before_glBindBufferBase(GLenum target, GLuint index, GLuint buffer) {
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gBoundBuffers[target] = buffer;
        if (target == GL_UNIFORM_BUFFER) gUniformBuffers.insert(buffer);
    }
    if (target == GL_UNIFORM_BUFFER && capturing()) emitf("ubo binding %u = buffer %u", index, buffer);
}
void before_glBindBufferRange(GLenum target, GLuint index, GLuint buffer, GLintptr offset, GLsizeiptr size) {
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gBoundBuffers[target] = buffer;
        if (target == GL_UNIFORM_BUFFER) gUniformBuffers.insert(buffer);
    }
    if (target == GL_UNIFORM_BUFFER && capturing())
        emitf("ubo binding %u = buffer %u offset %lld size %lld", index, buffer, (long long)offset, (long long)size);
}
void before_glBufferData(GLenum target, GLsizeiptr size, const void* data, GLenum) {
    bufferData(target, 0, size, data);
}
void before_glBufferSubData(GLenum target, GLintptr offset, GLsizeiptr size, const void* data) {
    bufferData(target, offset, size, data);
}
void after_glMapBufferRange(void* result, GLenum target, GLintptr offset, GLsizeiptr length, GLbitfield access) {
    if (!result || !(access & GL_MAP_WRITE_BIT)) return;
    std::lock_guard<std::mutex> lock(gMutex);
    const unsigned buffer = gBoundBuffers[target];
    gMappings[buffer] = {result, (long long)offset, (long long)length, target};
}
void after_glMapBufferOES(void* result, GLenum target, GLenum) {
    if (!result) return;
    std::lock_guard<std::mutex> lock(gMutex);
    const unsigned buffer = gBoundBuffers[target];
    gMappings[buffer] = {result, 0, 0, target};
}
void before_glUnmapBuffer(GLenum target) {
    Mapping mapping;
    unsigned buffer = 0;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        buffer = gBoundBuffers[target];
        auto found = gMappings.find(buffer);
        if (found == gMappings.end()) return;
        mapping = found->second;
        gMappings.erase(found);
        if (!gUniformBuffers.count(buffer) || !capturing() || mapping.length <= 0) return;
    }
    char prefix[112];
    std::snprintf(prefix, sizeof(prefix), "ubo buffer %u mapped offset %lld size %lld floats", buffer, mapping.offset,
                  mapping.length);
    emitFloats(prefix, static_cast<const float*>(mapping.pointer), int(std::min<long long>(mapping.length / 4, 256)));
}
void before_glUnmapBufferOES(GLenum target) { before_glUnmapBuffer(target); }

void notifyBindFramebuffer(unsigned target, unsigned framebuffer) {
    if (enabled() && !threadMuted()) before_glBindFramebuffer(target, framebuffer);
}

}  // namespace gles

const Table& glesTable() {
    static const Table table{Api::Gles, "gles", gles::kEntries, gles::kCount, gles::gOriginals, gles::gTargets};
    return table;
}

void glesFrameEnd(bool report) {
    using namespace gles;
    std::vector<Pass> passes;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        passes.swap(gPasses);
    }
    if (!report || passes.empty()) return;
    emitf("frame f%lld: %zu passes", frameNumber(), passes.size());
    bool sawDepth = false;
    for (size_t i = 0; i < passes.size(); ++i) {
        const Pass& pass = passes[i];
        std::string programs, invalidated, target;
        bool depth = false;
        {
            std::lock_guard<std::mutex> lock(gMutex);
            target = describeFramebuffer(pass.framebuffer);
            depth = hasDepth(pass.framebuffer);
        }
        for (unsigned p : pass.programs) programs += " " + std::to_string(p);
        for (unsigned a : pass.invalidated) {
            char name[16];
            invalidated += std::string(" ") + attachmentName(a, name, sizeof(name));
        }
        // A guess at where the HUD starts: draws on the window without depth
        // test after a pass that had depth.
        const char* role = depth && pass.depthTestedDraws ? " [3D scene?]"
                           : sawDepth && pass.framebuffer == 0 && pass.depthTestedDraws == 0 && pass.draws ? " [HUD?]"
                                                                                                           : "";
        sawDepth = sawDepth || (depth && pass.depthTestedDraws);
        emitf(
            "  pass %zu: %s | viewport %d,%d %dx%d | draws %d (depth test %d) vertices %lld | clear 0x%x | programs%s%s%s%s",
            i, target.c_str(), pass.viewport[0], pass.viewport[1], pass.viewport[2], pass.viewport[3], pass.draws,
            pass.depthTestedDraws, pass.vertices, pass.clearMask, programs.c_str(),
            invalidated.empty() ? "" : " | invalidate", invalidated.c_str(), role);
    }
}

}  // namespace robian::render_log
