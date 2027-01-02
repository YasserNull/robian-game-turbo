// ShaderMods for GLES: the sources the driver gets, what happens when it refuses one, and the uniforms.
#include "gles_kept.h"
#include "journal.h"
#include "scene.h"
#include "state.h"
#include "../renderlog/driver.h"
#include "../renderlog/renderlog.h"
#include "../shader_hash.h"
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
// gl32.h only for its types and enums: the Magisk build force-includes
// gl_runtime.h, which turns GL names into macros, so prototypes would expand.
#undef GL_GLES_PROTOTYPES
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl32.h>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <set>

namespace robian::shader_mods {
#include "../renderlog/generated/gles_mod_changes.inc"
namespace {
// The driver functions called here. Every call is one that cannot fail, as in ShaderDump: a GL error left
// behind would be the game's to find.
struct Driver {
    EGLContext(EGLAPIENTRY* currentContext)() = nullptr;
    EGLDisplay(EGLAPIENTRY* currentDisplay)() = nullptr;
    EGLBoolean(EGLAPIENTRY* queryContext)(EGLDisplay, EGLContext, EGLint, EGLint*) = nullptr;
    GLboolean(GL_APIENTRY* isProgram)(GLuint) = nullptr;
    GLboolean(GL_APIENTRY* isShader)(GLuint) = nullptr;
    void(GL_APIENTRY* getIntegerv)(GLenum, GLint*) = nullptr;
    const GLubyte*(GL_APIENTRY* getString)(GLenum) = nullptr;
    void(GL_APIENTRY* getProgramiv)(GLuint, GLenum, GLint*) = nullptr;
    void(GL_APIENTRY* getShaderiv)(GLuint, GLenum, GLint*) = nullptr;
    void(GL_APIENTRY* getAttachedShaders)(GLuint, GLsizei, GLsizei*, GLuint*) = nullptr;
    void(GL_APIENTRY* getShaderSource)(GLuint, GLsizei, GLsizei*, GLchar*) = nullptr;
    void(GL_APIENTRY* getShaderInfoLog)(GLuint, GLsizei, GLsizei*, GLchar*) = nullptr;
    void(GL_APIENTRY* getProgramInfoLog)(GLuint, GLsizei, GLsizei*, GLchar*) = nullptr;
    void(GL_APIENTRY* shaderSource)(GLuint, GLsizei, const GLchar* const*, const GLint*) = nullptr;
    void(GL_APIENTRY* compileShader)(GLuint) = nullptr;
    void(GL_APIENTRY* deleteProgram)(GLuint) = nullptr;
    void(GL_APIENTRY* useProgram)(GLuint) = nullptr;
    GLint(GL_APIENTRY* getUniformLocation)(GLuint, const GLchar*) = nullptr;
    void(GL_APIENTRY* getActiveUniform)(GLuint, GLuint, GLsizei, GLsizei*, GLint*, GLenum*, GLchar*) = nullptr;
    void(GL_APIENTRY* uniform1fv)(GLint, GLsizei, const GLfloat*) = nullptr;
    void(GL_APIENTRY* uniform2fv)(GLint, GLsizei, const GLfloat*) = nullptr;
    void(GL_APIENTRY* uniform3fv)(GLint, GLsizei, const GLfloat*) = nullptr;
    void(GL_APIENTRY* uniform4fv)(GLint, GLsizei, const GLfloat*) = nullptr;
    void(GL_APIENTRY* uniform1i)(GLint, GLint) = nullptr;
    bool complete = true;

    Driver() {
        auto find = [this](auto& function, const char* name) {
            if (render_log::findDriver(function, name)) return;
            complete = false;
            log(ANDROID_LOG_ERROR, "off for GLES: the driver has no %s", name);
        };
        find(currentContext, "eglGetCurrentContext");
        find(currentDisplay, "eglGetCurrentDisplay");
        find(queryContext, "eglQueryContext");
        find(isProgram, "glIsProgram");
        find(isShader, "glIsShader");
        find(getIntegerv, "glGetIntegerv");
        find(getString, "glGetString");
        find(getProgramiv, "glGetProgramiv");
        find(getShaderiv, "glGetShaderiv");
        find(getAttachedShaders, "glGetAttachedShaders");
        find(getShaderSource, "glGetShaderSource");
        find(getShaderInfoLog, "glGetShaderInfoLog");
        find(getProgramInfoLog, "glGetProgramInfoLog");
        find(shaderSource, "glShaderSource");
        find(compileShader, "glCompileShader");
        find(deleteProgram, "glDeleteProgram");
        find(useProgram, "glUseProgram");
        find(getUniformLocation, "glGetUniformLocation");
        find(getActiveUniform, "glGetActiveUniform");
        find(uniform1fv, "glUniform1fv");
        find(uniform2fv, "glUniform2fv");
        find(uniform3fv, "glUniform3fv");
        find(uniform4fv, "glUniform4fv");
        find(uniform1i, "glUniform1i");
    }
};
const Driver& driver() {
    static const Driver* found = new Driver();
    return *found;
}
// Whether this thread can ask the driver anything.
bool ready() { return driver().complete && driver().currentContext() != EGL_NO_CONTEXT; }

const char* stageName(GLenum type) {
    switch (type) {
        case GL_VERTEX_SHADER:
            return "vertex";
        case GL_FRAGMENT_SHADER:
            return "fragment";
        case GL_COMPUTE_SHADER:
            return "compute";
        case GL_GEOMETRY_SHADER:
            return "geometry";
        case GL_TESS_CONTROL_SHADER:
            return "tess_control";
        case GL_TESS_EVALUATION_SHADER:
            return "tess_evaluation";
        default:
            return "unknown";
    }
}

// The changed shaders by the hash and stage of the game's own. The last line of each names it, and the driver
// tells the text of any shader, so no name of a shader or context has to be followed here.
struct Changed {
    std::string original, mods;
    bool refused = false;  // by the compiler: the game's own is given from then on
};
constexpr char kMark[] = "\n//robian-shader-mod ";
std::mutex gMutex;
std::map<std::string, Changed> gChanged;
std::set<GLuint> gPrograms;                // with a uniform of the mods', in whatever context
std::map<EGLContext, unsigned> gUpToDate;  // the State::generation each context's programs have

std::string keyOf(uint64_t hash, GLenum type) {
    char key[40];
    std::snprintf(key, sizeof(key), "%016llx %s", static_cast<unsigned long long>(hash), stageName(type));
    return key;
}

// The text a driver makes of the game's strings. A missing or negative length: up to the NUL.
std::string joined(GLsizei count, const GLchar* const* strings, const GLint* lengths) {
    std::string text;
    for (GLsizei i = 0; strings && i < count; ++i) {
        if (!strings[i]) continue;
        text.append(strings[i], lengths && lengths[i] >= 0 ? size_t(lengths[i]) : std::strlen(strings[i]));
    }
    return text;
}

// For the details log: what the driver is, and what of the mods would fit a shader of the game's.
void tell(const std::string& source, GLenum type, const std::string& key, const std::string& by) {
    const auto its = [](GLenum what) {
        const GLubyte* text = driver().getString(what);
        return text ? reinterpret_cast<const char*>(text) : "?";
    };
    journal::once("the driver: %s, %s", its(GL_RENDERER), its(GL_VERSION));
    for (const Nearness& one : nearness(state()->mods, stageName(type), source))
        journal::near(one.patch, one.have, one.of, one.missing, one.fits);
    journal::detail("shader gles %s, %zu bytes: %s%s", key.c_str(), source.size(),
                    by.empty() ? "left alone" : "changed by ", by.c_str());
}

// The mods' version of |source|, false when they leave it alone or it was refused before.
bool changedText(const std::string& source, GLenum type, std::string& text) {
    const uint64_t hash = engine::shaderHash(source.data(), source.size());
    const std::string key = keyOf(hash, type);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        const auto known = gChanged.find(key);
        if (known != gChanged.end() && known->second.refused) {
            journal::detail("shader gles %s: the driver refused it changed before, so it stays the game's own",
                            key.c_str());
            return false;
        }
    }
    State& mods = *state();
    text = source;
    const std::string by = changeSource(mods.mods, mods.values, hash, stageName(type), text, note);
    if (journal::on()) tell(source, type, key, by);
    if (by.empty()) return false;
    text += kMark + key + "\n";
    std::lock_guard<std::mutex> lock(gMutex);
    gChanged[key] = Changed{source, by, false};
    return true;
}

template <class Get, class Read>
std::string answer(GLuint name, Get get, GLenum lengthOf, Read read) {
    GLint length = 0;
    get(name, lengthOf, &length);
    std::string text(size_t(std::max(length, 0)), '\0');
    GLsizei written = 0;
    if (length > 0) read(name, length, &written, &text[0]);
    text.resize(size_t(std::clamp(written, 0, std::max(length, 0))));
    return text;
}

// The lines of |shader| that a driver's words are about: they count in what the mods made of the game's shader, which
// no author has seen.
void logLines(GLuint shader, const std::string& words) {
    const std::vector<int> lines = linesIn(words);
    if (lines.empty()) return;
    const std::string text = answer(shader, driver().getShaderiv, GL_SHADER_SOURCE_LENGTH, driver().getShaderSource);
    for (size_t i = 0; i < lines.size() && i < 8; ++i) {
        size_t at = 0;
        for (int line = 1; line < lines[i] && at != std::string::npos; ++line)
            at = text.find('\n', at) == std::string::npos ? std::string::npos : text.find('\n', at) + 1;
        if (at == std::string::npos) continue;
        const std::string place = placeOf(text, lines[i]);
        log(ANDROID_LOG_ERROR, "  line %d, %s: %s", lines[i], place.empty() ? "the game's own" : place.c_str(),
            text.substr(at, std::min<size_t>(text.find('\n', at) - at, 200)).c_str());
    }
}

// The driver's words, line by line: logcat cuts a long one.
void logAnswer(const std::string& text) {
    for (size_t at = 0; at < text.size();) {
        const size_t end = std::min(text.find('\n', at), text.size());
        if (end > at) log(ANDROID_LOG_ERROR, "  %s", text.substr(at, end - at).c_str());
        at = end + 1;
    }
}

// What |shader| was before the mods, false when it is no changed one. |refuse| for good.
bool originalOf(GLuint shader, Changed& found, bool refuse) {
    const std::string text = answer(shader, driver().getShaderiv, GL_SHADER_SOURCE_LENGTH, driver().getShaderSource);
    const size_t mark = text.rfind(kMark);
    if (mark == std::string::npos) return false;
    const size_t key = mark + sizeof(kMark) - 1;
    std::lock_guard<std::mutex> lock(gMutex);
    const auto known = gChanged.find(text.substr(key, text.find('\n', key) - key));
    if (known == gChanged.end()) return false;
    known->second.refused |= refuse;
    found = known->second;
    return true;
}

void giveBack(GLuint shader, const std::string& original) {
    const GLchar* text = original.c_str();
    const GLint length = GLint(original.size());
    driver().shaderSource(shader, 1, &text, &length);
    driver().compileShader(shader);
}

bool worked(GLuint program) {
    GLint status = 0;
    driver().getProgramiv(program, GL_LINK_STATUS, &status);
    return status != 0;
}

// Whether glUseProgram can go to a program and back without an error or a loss.
bool canLeave(GLuint current) {
    GLint answer = 0;
    if (current) {
        // One the game deleted while it is in use is gone as soon as another is used.
        driver().getProgramiv(current, GL_DELETE_STATUS, &answer);
        if (answer) return false;
    }
    EGLint version = 0;
    if (!driver().queryContext(driver().currentDisplay(), driver().currentContext(), EGL_CONTEXT_CLIENT_VERSION,
                               &version))
        return false;
    answer = 0;
    if (version >= 3) driver().getIntegerv(GL_TRANSFORM_FEEDBACK_ACTIVE, &answer);
    return !answer;
}

void setUniform(GLint location, GLenum type, const float value[4]) {
    switch (type) {
        case GL_FLOAT:
            return driver().uniform1fv(location, 1, value);
        case GL_FLOAT_VEC2:
            return driver().uniform2fv(location, 1, value);
        case GL_FLOAT_VEC3:
            return driver().uniform3fv(location, 1, value);
        case GL_FLOAT_VEC4:
            return driver().uniform4fv(location, 1, value);
        case GL_INT:
        case GL_BOOL:
            return driver().uniform1i(location, GLint(std::lround(value[0])));
        default:
            return;  // reported when the program was linked
    }
}
bool settable(GLenum type) {
    return type == GL_FLOAT || type == GL_FLOAT_VEC2 || type == GL_FLOAT_VEC3 || type == GL_FLOAT_VEC4 ||
           type == GL_INT || type == GL_BOOL;
}

// Gives |program| the values the uniforms have now. False when this is not the moment for it.
// |used| gets whether it has one of them at all.
bool setUniforms(GLuint program, bool linked, bool& used) {
    State& mods = *state();
    used = false;
    std::vector<Uniform> uniforms;
    {
        std::lock_guard<std::mutex> lock(mods.mutex);
        uniforms = mods.uniforms;
    }
    // The type decides which function sets one, and only the list of active uniforms tells it.
    struct Found {
        GLint location;
        GLenum type;
        const Uniform* uniform;
    };
    std::vector<Found> found;
    GLint count = 0, longest = 0;
    if (!uniforms.empty()) {
        driver().getProgramiv(program, GL_ACTIVE_UNIFORMS, &count);
        driver().getProgramiv(program, GL_ACTIVE_UNIFORM_MAX_LENGTH, &longest);
    }
    std::string name(size_t(std::max(longest, 1)), '\0');
    for (GLint i = 0; i < count; ++i) {
        GLsizei length = 0;
        GLint size = 0;
        GLenum type = 0;
        driver().getActiveUniform(program, GLuint(i), GLsizei(name.size()), &length, &size, &type, &name[0]);
        const std::string active(name.data(), size_t(std::max(length, 0)));
        for (const Uniform& uniform : uniforms) {
            if (uniform.name != active || uniform.count == 0) continue;
            const GLint location = driver().getUniformLocation(program, active.c_str());
            if (settable(type) && location >= 0)
                found.push_back({location, type, &uniform});
            else if (linked)
                log(ANDROID_LOG_WARN, "uniform %s in program %u: a setting cannot be a uniform of type 0x%x",
                    active.c_str(), program, type);
            break;  // two mods with one name: the first
        }
    }
    used = !found.empty();
    if (!used) return true;
    GLint current = 0;
    driver().getIntegerv(GL_CURRENT_PROGRAM, &current);
    const bool other = GLuint(current) != program;
    if (other && !canLeave(GLuint(current))) return false;
    if (other) driver().useProgram(program);
    for (const Found& one : found) setUniform(one.location, one.type, one.uniform->value);
    if (other) driver().useProgram(GLuint(current));
    return true;
}

void linkedProgram(GLuint program) {
    bool used = false;
    const bool done = setUniforms(program, true, used);
    if (!used) return;
    std::lock_guard<std::mutex> lock(gMutex);
    gPrograms.insert(program);
    // The next frame of every context tries again.
    if (!done) state()->generation.fetch_add(1, std::memory_order_release);
}

// Nothing of a program's binary: the game would keep the changed program, and use it when the mod is gone.
void noBinary(GLsizei room, GLsizei* length, GLenum* format, void* binary) {
    if (length) *length = 0;
    if (format) *format = 0;
    if (binary && room > 0) std::memset(binary, 0, size_t(room));
}
bool refuseBinary(GLuint program, GLsizei length) {
    if (!ready()) return false;
    render_log::Mute mute;
    // A name the driver does not know is an error it has to tell.
    if (!driver().isProgram(program)) return false;
    static std::atomic<bool> logged{false};
    if (!logged.exchange(true))
        log(ANDROID_LOG_INFO, "the programs the game kept are not used: it compiles their shaders again");
    // One that was linked before keeps working: nothing but the driver can take that back.
    if (worked(program))
        log(ANDROID_LOG_WARN, "program %u was linked already; its kept version of %d bytes is not used", program,
            length);
    return true;
}
void changeSeparable(GlesKept& kept, GLenum type, GLsizei& count, const GLchar* const*& strings) {
    if (!ready()) return;
    render_log::Mute mute;
    if (!changedText(joined(count, strings, nullptr), type, kept.text)) return;
    kept.given = strings;
    kept.count = count;
    kept.pointer = kept.text.c_str();
    strings = &kept.pointer;
    count = 1;
}
template <class Create, class Strings>
void separableMade(GlesKept& kept, Create create, GLuint& program, GLenum type, GLsizei& count, Strings& strings) {
    if (!kept.given) return;
    strings = const_cast<Strings>(kept.given);
    count = kept.count;
    if (!program || !ready()) return;
    render_log::Mute mute;
    if (worked(program)) {
        linkedProgram(program);
        return;
    }
    log(ANDROID_LOG_ERROR, "the driver refuses a changed %s shader; the game gets its own:", stageName(type));
    logAnswer(answer(program, driver().getProgramiv, GL_INFO_LOG_LENGTH, driver().getProgramInfoLog));
    driver().deleteProgram(program);
    program = create(type, count, strings);
    const std::string source = joined(count, strings, nullptr);
    std::lock_guard<std::mutex> lock(gMutex);
    gChanged[keyOf(engine::shaderHash(source.data(), source.size()), type)].refused = true;
}
}  // namespace

void change_glShaderSource(GlesKept& kept, GLuint& shader, GLsizei& count, const GLchar* const*& strings,
                           const GLint*& lengths) {
    if (!ready()) return;
    render_log::Mute mute;
    if (!driver().isShader(shader)) return;
    GLint type = 0;
    driver().getShaderiv(shader, GL_SHADER_TYPE, &type);
    if (!changedText(joined(count, strings, lengths), GLenum(type), kept.text)) return;
    kept.pointer = kept.text.c_str();
    strings = &kept.pointer;
    lengths = nullptr;
    count = 1;
}
void done_glCompileShader(GlesKept&, PFNGLCOMPILESHADERPROC, GLuint& shader) {
    if (!ready()) return;
    render_log::Mute mute;
    if (!driver().isShader(shader)) return;
    Changed changed;
    if (!originalOf(shader, changed, false)) return;
    // Waits for a driver that compiles in the background, for the changed shaders only.
    GLint status = 0;
    driver().getShaderiv(shader, GL_COMPILE_STATUS, &status);
    if (status) return;
    log(ANDROID_LOG_ERROR, "%s: the driver refuses the changed shader; the game gets its own:", changed.mods.c_str());
    const std::string words = answer(shader, driver().getShaderiv, GL_INFO_LOG_LENGTH, driver().getShaderInfoLog);
    logAnswer(words);
    logLines(shader, words);
    originalOf(shader, changed, true);
    giveBack(shader, changed.original);
}
void done_glLinkProgram(GlesKept&, PFNGLLINKPROGRAMPROC link, GLuint& program) {
    if (!ready()) return;
    render_log::Mute mute;
    if (!driver().isProgram(program)) return;
    GLuint attached[16];
    GLsizei count = 0;
    driver().getAttachedShaders(program, 16, &count, attached);
    std::vector<std::pair<GLuint, Changed>> changed;
    for (GLsizei i = 0; i < count && i < 16; ++i) {
        Changed found;
        if (originalOf(attached[i], found, false)) changed.emplace_back(attached[i], std::move(found));
    }
    if (scene::wanted()) scene::forget(program);
    if (changed.empty()) return;
    if (!worked(program)) {
        std::string mods;
        for (const auto& [shader, one] : changed)
            if (mods.find(one.mods) == std::string::npos) mods += (mods.empty() ? "" : ", ") + one.mods;
        log(ANDROID_LOG_ERROR,
            "%s: program %u does not link with the changed shaders; it gets the game's own:", mods.c_str(), program);
        logAnswer(answer(program, driver().getProgramiv, GL_INFO_LOG_LENGTH, driver().getProgramInfoLog));
        for (const auto& [shader, one] : changed) giveBack(shader, one.original);
        link(program);
        return;
    }
    linkedProgram(program);
    if (!scene::wanted()) return;
    std::string text;
    for (const auto& [shader, one] : changed)
        text += answer(shader, driver().getShaderiv, GL_SHADER_SOURCE_LENGTH, driver().getShaderSource) + "\n";
    scene::linked(program, text);
}
void change_glUseProgram(GlesKept&, GLuint& program) {
    if (scene::wanted()) scene::beforeUse(program);
}
void done_glUseProgram(GlesKept&, PFNGLUSEPROGRAMPROC, GLuint& program) {
    if (scene::wanted()) scene::used(program);
}
// The draws of a program that casts a shadow are made once more, seen from the sun.
template <class Draw>
void castAgain(Draw draw) {
    if (!scene::wanted() || !scene::beginCast()) return;
    draw();
    scene::endCast();
}
void done_glDrawArrays(GlesKept&, void (*driver)(GLenum, GLint, GLsizei), GLenum& mode, GLint& first, GLsizei& count) {
    castAgain([&] { driver(mode, first, count); });
}
void done_glDrawElements(GlesKept&, void (*driver)(GLenum, GLsizei, GLenum, const void*), GLenum& mode, GLsizei& count,
                         GLenum& type, const void*& indices) {
    castAgain([&] { driver(mode, count, type, indices); });
}
void done_glDrawRangeElements(GlesKept&, void (*driver)(GLenum, GLuint, GLuint, GLsizei, GLenum, const void*),
                              GLenum& mode, GLuint& start, GLuint& end, GLsizei& count, GLenum& type,
                              const void*& indices) {
    castAgain([&] { driver(mode, start, end, count, type, indices); });
}
void done_glDrawArraysInstanced(GlesKept&, void (*driver)(GLenum, GLint, GLsizei, GLsizei), GLenum& mode, GLint& first,
                                GLsizei& count, GLsizei& instancecount) {
    castAgain([&] { driver(mode, first, count, instancecount); });
}
void done_glDrawElementsInstanced(GlesKept&, void (*driver)(GLenum, GLsizei, GLenum, const void*, GLsizei),
                                  GLenum& mode, GLsizei& count, GLenum& type, const void*& indices,
                                  GLsizei& instancecount) {
    castAgain([&] { driver(mode, count, type, indices, instancecount); });
}
void done_glDrawElementsBaseVertex(GlesKept&, void (*driver)(GLenum, GLsizei, GLenum, const void*, GLint), GLenum& mode,
                                   GLsizei& count, GLenum& type, const void*& indices, GLint& basevertex) {
    castAgain([&] { driver(mode, count, type, indices, basevertex); });
}
void done_glDrawRangeElementsBaseVertex(GlesKept&,
                                        void (*driver)(GLenum, GLuint, GLuint, GLsizei, GLenum, const void*, GLint),
                                        GLenum& mode, GLuint& start, GLuint& end, GLsizei& count, GLenum& type,
                                        const void*& indices, GLint& basevertex) {
    castAgain([&] { driver(mode, start, end, count, type, indices, basevertex); });
}
void done_glDrawElementsInstancedBaseVertex(GlesKept&,
                                            void (*driver)(GLenum, GLsizei, GLenum, const void*, GLsizei, GLint),
                                            GLenum& mode, GLsizei& count, GLenum& type, const void*& indices,
                                            GLsizei& instancecount, GLint& basevertex) {
    castAgain([&] { driver(mode, count, type, indices, instancecount, basevertex); });
}
void done_glDrawElementsBaseVertexEXT(GlesKept&, void (*driver)(GLenum, GLsizei, GLenum, const void*, GLint),
                                      GLenum& mode, GLsizei& count, GLenum& type, const void*& indices,
                                      GLint& basevertex) {
    castAgain([&] { driver(mode, count, type, indices, basevertex); });
}
void done_glDrawArraysInstancedEXT(GlesKept&, void (*driver)(GLenum, GLint, GLsizei, GLsizei), GLenum& mode,
                                   GLint& start, GLsizei& count, GLsizei& primcount) {
    castAgain([&] { driver(mode, start, count, primcount); });
}
void done_glDrawElementsInstancedEXT(GlesKept&, void (*driver)(GLenum, GLsizei, GLenum, const void*, GLsizei),
                                     GLenum& mode, GLsizei& count, GLenum& type, const void*& indices,
                                     GLsizei& primcount) {
    castAgain([&] { driver(mode, count, type, indices, primcount); });
}
void change_glClear(GlesKept&, GLbitfield& mask) {
    if (scene::wanted() && (mask & GL_DEPTH_BUFFER_BIT)) scene::leaving();
}
void change_glCreateShaderProgramv(GlesKept& kept, GLenum& type, GLsizei& count, const GLchar* const*& strings) {
    changeSeparable(kept, type, count, strings);
}
void done_glCreateShaderProgramv(GlesKept& kept, PFNGLCREATESHADERPROGRAMVPROC create, GLuint& program, GLenum& type,
                                 GLsizei& count, const GLchar* const*& strings) {
    separableMade(kept, create, program, type, count, strings);
}
void change_glCreateShaderProgramvEXT(GlesKept& kept, GLenum& type, GLsizei& count, const GLchar**& strings) {
    const GLchar* const* given = strings;
    changeSeparable(kept, type, count, given);
    strings = const_cast<const GLchar**>(given);
}
void done_glCreateShaderProgramvEXT(GlesKept& kept, PFNGLCREATESHADERPROGRAMVEXTPROC create, GLuint& program,
                                    GLenum& type, GLsizei& count, const GLchar**& strings) {
    separableMade(kept, create, program, type, count, strings);
}

// A program the game kept from an earlier start was made without the mods, or with others. It stays an unlinked
// one, and the game compiles the shaders again, as after an update of the driver. The driver never hears of it:
// told a length of 0, an Adreno one seems to load the program all the same (its data says itself where it ends).
bool refuse_glProgramBinary(GLuint program, GLenum, const void*, GLsizei length) {
    return refuseBinary(program, length);
}
bool refuse_glProgramBinaryOES(GLuint program, GLenum, const void*, GLint length) {
    return refuseBinary(program, length);
}
void done_glGetProgramBinary(GlesKept&, PFNGLGETPROGRAMBINARYPROC, GLuint&, GLsizei& room, GLsizei*& length,
                             GLenum*& format, void*& binary) {
    noBinary(room, length, format, binary);
}
void done_glGetProgramBinaryOES(GlesKept&, PFNGLGETPROGRAMBINARYOESPROC, GLuint&, GLsizei& room, GLsizei*& length,
                                GLenum*& format, void*& binary) {
    noBinary(room, length, format, binary);
}

void ownProgram(unsigned program) { linkedProgram(program); }

void frame() {
    if (scene::wanted() || wantsFrame()) scene::frameEnd();
    if (journal::frame() && scene::wanted()) scene::report();
    State* mods = active(Api::Gles) ? state() : nullptr;
    const unsigned now = mods ? mods->generation.load(std::memory_order_acquire) : 0;
    if (!now || !ready()) return;
    const EGLContext context = driver().currentContext();
    std::vector<GLuint> programs;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        unsigned& have = gUpToDate[context];
        if (have == now) return;
        have = now;
        programs.assign(gPrograms.begin(), gPrograms.end());
    }
    render_log::Mute mute;
    bool done = true, used;
    // Another context may have made the name; a program without these uniforms is left alone.
    for (const GLuint program : programs)
        if (driver().isProgram(program) && worked(program)) done &= setUniforms(program, false, used);
    if (done) return;
    std::lock_guard<std::mutex> lock(gMutex);
    gUpToDate[context] = now - 1;
}

}  // namespace robian::shader_mods
