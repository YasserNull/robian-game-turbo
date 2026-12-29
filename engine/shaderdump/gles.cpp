// ShaderDump for GLES: sources, precompiled shaders and program binaries, and which shaders a
// program was linked from.
#include "store.h"
#include "../renderlog/renderlog.h"
#include "../shader_hash.h"
#include <android/log.h>
#include <dlfcn.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
// gl32.h only for its types and enums: the Magisk build force-includes
// gl_runtime.h, which turns GL names into macros, so prototypes would expand.
#undef GL_GLES_PROTOTYPES
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl32.h>
#include <cstdlib>
#include <cstring>
#include <map>
#include <type_traits>
#include <vector>

namespace robian::shader_dump {
#include "../renderlog/generated/gles_shader_observers.inc"
namespace {
void* (*gLookup)(const char*) = nullptr;

void* systemLookup(const char* name) {
    static void* const libraries[] = {dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL),
                                      dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL),
                                      dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL)};
    for (void* library : libraries)
        if (void* symbol = library ? dlsym(library, name) : nullptr) return symbol;
    return nullptr;
}

// The driver functions called here. The Magisk build has no such names of its own, only macros.
// Every call is one that cannot fail: a GL error left behind would be the game's to find, and
// reading the error here would take away one of its own.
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
    using GetProgramBinary = void(GL_APIENTRY*)(GLuint, GLsizei, GLsizei*, GLenum*, void*);
    GetProgramBinary getProgramBinary = nullptr, getProgramBinaryOes = nullptr;
    bool complete = false;  // all but the two last

    Driver() {
        auto find = [](auto& function, const char* name) {
            void* symbol = gLookup ? gLookup(name) : systemLookup(name);
            function = reinterpret_cast<std::remove_reference_t<decltype(function)>>(symbol);
            return symbol != nullptr;
        };
        complete = find(currentContext, "eglGetCurrentContext");
        complete &= find(currentDisplay, "eglGetCurrentDisplay");
        complete &= find(queryContext, "eglQueryContext");
        complete &= find(isProgram, "glIsProgram");
        complete &= find(isShader, "glIsShader");
        complete &= find(getIntegerv, "glGetIntegerv");
        complete &= find(getString, "glGetString");
        complete &= find(getProgramiv, "glGetProgramiv");
        complete &= find(getShaderiv, "glGetShaderiv");
        complete &= find(getAttachedShaders, "glGetAttachedShaders");
        complete &= find(getShaderSource, "glGetShaderSource");
        find(getProgramBinary, "glGetProgramBinary");
        find(getProgramBinaryOes, "glGetProgramBinaryOES");
        if (!complete)
            __android_log_print(ANDROID_LOG_WARN, "ShaderDump",
                                "a GLES function is missing: no program binaries, nor the shaders of a program");
    }
};
const Driver& driver() {
    static const Driver* found = new Driver();
    return *found;
}

// What the game did with a shader's or a program's name. Names belong to a context and to those that
// share with it, which EGL does not tell: each context that used the name has its own note.
struct Shader {
    EGLContext context = EGL_NO_CONTEXT;
    GLenum type = 0;
    uint64_t hash = 0;
    bool given = false;  // |hash| is that of its source or binary
};
struct Program {
    EGLContext context = EGL_NO_CONTEXT;
    std::string shaders;  // the index's extra column
};
std::mutex gMutex;
std::map<GLuint, std::vector<Shader>> gShaders;
std::map<GLuint, std::vector<Program>> gPrograms;

// The last in a list is the last one noted. This context's own comes first, then that one.
template <class T>
T* noted(std::vector<T>& notes, EGLContext context) {
    for (T& note : notes)
        if (note.context == context) return &note;
    return notes.empty() ? nullptr : &notes.back();
}
template <class T>
void note(std::vector<T>& notes, T value) {
    for (size_t i = 0; i < notes.size(); ++i)
        if (notes[i].context == value.context) {
            notes.erase(notes.begin() + long(i));
            break;
        }
    notes.push_back(std::move(value));
}

EGLContext currentContext() {
    const Driver& gl = driver();
    return gl.complete ? gl.currentContext() : EGL_NO_CONTEXT;
}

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
std::string hashText(uint64_t hash) {
    char text[17];
    std::snprintf(text, sizeof(text), "%016llx", static_cast<unsigned long long>(hash));
    return text;
}
std::string formatEnding(GLenum format) {
    char text[24];
    std::snprintf(text, sizeof(text), ".%04x.bin", format);
    return text;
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
uint64_t source(const std::string& text, GLenum type) {
    const char* stage = stageName(type);
    Store* out = store();
    return out ? out->add(Kind::GlesSource, text.data(), text.size(), "." + std::string(stage) + ".glsl", stage) : 0;
}

// The hash of what the game gave this shader. Contexts that share nothing can use one name for two
// shaders, and contexts that share can give a deleted one's name out again: when the notes differ,
// the driver's copy of the source says which one it is.
const Shader* givenTo(GLuint name, EGLContext context) {
    auto found = gShaders.find(name);
    if (found == gShaders.end()) return nullptr;
    std::vector<Shader>& notes = found->second;
    const Shader* first = noted(notes, context);
    bool differ = false;
    for (const Shader& note : notes) differ |= note.given && note.hash != first->hash;
    if (differ && driver().isShader(name)) {
        GLint length = 0;
        driver().getShaderiv(name, GL_SHADER_SOURCE_LENGTH, &length);
        std::string text(size_t(length > 0 ? length : 0), '\0');
        GLsizei written = 0;
        if (length > 0) driver().getShaderSource(name, length, &written, &text[0]);
        const uint64_t hash = engine::shaderHash(text.data(), size_t(written > 0 ? written : 0));
        for (const Shader& note : notes)
            if (note.given && note.hash == hash) return &note;
    }
    return first->given ? first : nullptr;
}

// "hash,hash" of the shaders attached to |program|, which must be one. The driver is asked rather than
// every attachment followed: a program is linked much more rarely.
std::string attachedShaders(GLuint program, EGLContext context) {
    GLuint attached[16];
    GLsizei count = 0;
    driver().getAttachedShaders(program, 16, &count, attached);
    std::string text;
    std::lock_guard<std::mutex> lock(gMutex);
    for (GLsizei i = 0; i < count && i < 16; ++i) {
        const Shader* shader = givenTo(attached[i], context);
        text += (text.empty() ? "" : ",") + (shader ? hashText(shader->hash) : std::string("unknown"));
    }
    return text;
}

// The function that reads program binaries in this context, or null where asking for one is an error.
Driver::GetProgramBinary binaryReader(EGLContext context) {
    const Driver& gl = driver();
    EGLint version = 0;
    if (!gl.queryContext(gl.currentDisplay(), context, EGL_CONTEXT_CLIENT_VERSION, &version)) return nullptr;
    if (version >= 3) return gl.getProgramBinary;
    // GLES 2 has it as an extension, enums included.
    const char* extensions = version == 2 ? reinterpret_cast<const char*>(gl.getString(GL_EXTENSIONS)) : nullptr;
    return extensions && std::strstr(extensions, "GL_OES_get_program_binary") ? gl.getProgramBinaryOes : nullptr;
}
bool linked(GLuint program) {
    GLint status = 0;
    driver().getProgramiv(program, GL_LINK_STATUS, &status);
    return status != 0;
}
// The size of a linked program's binary, 0 when the driver has none to give.
GLint binaryLength(GLuint program) {
    GLint formats = 0, length = 0;
    driver().getIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS, &formats);
    if (formats > 0) driver().getProgramiv(program, GL_PROGRAM_BINARY_LENGTH, &length);
    return length > 0 ? length : 0;
}

void loadedProgram(GLuint program, GLenum format, const void* binary, GLint length) {
    Store* out = store();
    if (!out || !binary || length <= 0) return;
    render_log::Mute mute;
    const EGLContext context = currentContext();
    std::string shaders;
    if (context != EGL_NO_CONTEXT && driver().isProgram(program)) shaders = attachedShaders(program, context);
    out->add(Kind::GlesProgramBinary, binary, size_t(length), formatEnding(format), {}, shaders);
}

void readProgram(GLuint program, GLsizei room, const GLsizei* length, const GLenum* format, const void* binary) {
    Store* out = store();
    if (!out || !binary || !format) return;
    render_log::Mute mute;
    // The call says only through glGetError whether it filled the buffer, and that is the game's to
    // read. These are the conditions it fails under.
    const EGLContext context = currentContext();
    if (context == EGL_NO_CONTEXT || !binaryReader(context) || !driver().isProgram(program)) return;
    const GLint whole = linked(program) ? binaryLength(program) : 0;
    if (whole == 0 || room < whole) return;
    const GLsizei size = length && *length > 0 && *length <= room ? *length : whole;
    std::string shaders;
    {
        // The game may have detached them since the link.
        std::lock_guard<std::mutex> lock(gMutex);
        auto found = gPrograms.find(program);
        if (const Program* known = found == gPrograms.end() ? nullptr : noted(found->second, context))
            shaders = known->shaders;
    }
    out->add(Kind::GlesProgramBinary, binary, size_t(size), formatEnding(*format), {}, shaders);
}

void separableProgram(GLuint program, GLenum type, GLsizei count, const GLchar* const* strings) {
    const uint64_t hash = source(joined(count, strings, nullptr), type);
    if (!program) return;
    render_log::Mute mute;
    const EGLContext context = currentContext();
    std::lock_guard<std::mutex> lock(gMutex);
    note(gPrograms[program], Program{context, hashText(hash)});
}
}  // namespace

void setDriverLookup(void* (*lookup)(const char* name)) { gLookup = lookup; }

// ---- What the game hands over ----

void after_glCreateShader(GLuint shader, GLenum type) {
    if (!shader) return;
    render_log::Mute mute;
    const EGLContext context = currentContext();
    std::lock_guard<std::mutex> lock(gMutex);
    note(gShaders[shader], Shader{context, type, 0, false});
}
void before_glShaderSource(GLuint shader, GLsizei count, const GLchar* const* strings, const GLint* lengths) {
    render_log::Mute mute;
    const EGLContext context = currentContext();
    GLenum type = 0;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        auto found = gShaders.find(shader);
        if (const Shader* known = found == gShaders.end() ? nullptr : noted(found->second, context)) type = known->type;
    }
    const uint64_t hash = source(joined(count, strings, lengths), type);
    std::lock_guard<std::mutex> lock(gMutex);
    note(gShaders[shader], Shader{context, type, hash, true});
}
void before_glShaderBinary(GLsizei count, const GLuint* shaders, GLenum format, const void* binary, GLsizei length) {
    Store* out = store();
    if (!out || count <= 0 || !shaders || !binary || length <= 0) return;
    render_log::Mute mute;
    const EGLContext context = currentContext();
    const uint64_t hash = engine::shaderHash(binary, size_t(length));
    // One binary can hold several shaders: the index lists the stage of each.
    std::string stages;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        for (GLsizei i = 0; i < count; ++i) {
            auto& notes = gShaders[shaders[i]];
            const Shader* known = noted(notes, context);
            const GLenum type = known ? known->type : 0;
            stages += (i ? "," : "") + std::string(stageName(type));
            note(notes, Shader{context, type, hash, true});
        }
    }
    out->add(Kind::GlesShaderBinary, binary, size_t(length), formatEnding(format), stages);
}
void before_glProgramBinary(GLuint program, GLenum format, const void* binary, GLsizei length) {
    loadedProgram(program, format, binary, length);
}
void before_glProgramBinaryOES(GLuint program, GLenum format, const void* binary, GLint length) {
    loadedProgram(program, format, binary, length);
}
void after_glCreateShaderProgramv(GLuint program, GLenum type, GLsizei count, const GLchar* const* strings) {
    separableProgram(program, type, count, strings);
}
void after_glCreateShaderProgramvEXT(GLuint program, GLenum type, GLsizei count, const GLchar** strings) {
    separableProgram(program, type, count, strings);
}

// ---- What the driver gives back ----

void after_glGetProgramBinary(GLuint program, GLsizei room, GLsizei* length, GLenum* format, void* binary) {
    readProgram(program, room, length, format, binary);
}
void after_glGetProgramBinaryOES(GLuint program, GLsizei room, GLsizei* length, GLenum* format, void* binary) {
    readProgram(program, room, length, format, binary);
}
// The driver's own compiled program, which most games never ask for. The link is over when this returns:
// a driver that links in the background is waited for here.
void after_glLinkProgram(GLuint program) {
    Store* out = store();
    if (!out) return;
    render_log::Mute mute;
    const EGLContext context = currentContext();
    if (context == EGL_NO_CONTEXT || !driver().isProgram(program)) return;
    const std::string shaders = attachedShaders(program, context);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        note(gPrograms[program], Program{context, shaders});
    }
    if (!linked(program)) return;
    const auto read = binaryReader(context);
    const GLint length = read ? binaryLength(program) : 0;
    void* binary = length ? std::malloc(size_t(length)) : nullptr;
    GLsizei written = 0;
    GLenum format = 0;
    if (binary) read(program, length, &written, &format, binary);
    if (written > 0) {
        out->add(Kind::GlesProgramBinary, binary, size_t(written), formatEnding(format), {}, shaders);
    } else {
        out->countUnreadable();
        static std::atomic<bool> logged{false};
        if (!logged.exchange(true))
            out->log(ANDROID_LOG_INFO, "the driver gives no binary of program %u (the summary counts the others)",
                     program);
    }
    std::free(binary);
}

}  // namespace robian::shader_dump
