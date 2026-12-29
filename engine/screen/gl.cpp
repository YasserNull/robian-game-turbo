// GLES calls that keep the game's coordinates in a reduced window.
#include "internal.h"

namespace robian::screen {
std::shared_ptr<Window> findVk(VkSurfaceKHR surface) {
    std::lock_guard<std::mutex> lock(registry);
    auto found = vkWindows.find(surface);
    return found == vkWindows.end() ? nullptr : found->second;
}
bool rasterSize(robian::RasterSize& size) {
    if (!currentDisplay || !currentSurface) return false;
    auto window = findEgl(currentDisplay(), currentSurface(EGL_DRAW));
    if (!window || window->width <= 0) return false;
    size = {window->sourceWidth, window->sourceHeight, window->width, window->height};
    return true;
}
bool passThrough() { return internalRendering || framegen::onPresenterThread(); }
static std::map<EGLContext, int> observedViewports;
// The first full-window viewports of each game context tell its touch space.
static void observeViewport(GLint x, GLint y, GLsizei w, GLsizei h) {
    if (x != 0 || y != 0 || !raster.currentContext || !currentDisplay || !currentSurface || onHwuiRenderThread())
        return;
    EGLContext context = raster.currentContext();
    {
        std::lock_guard<std::mutex> lock(diagMutex);
        if (observedViewports[context] >= 30) return;
    }
    auto window = findEgl(currentDisplay(), currentSurface(EGL_DRAW));
    if (!window || !window->gameWindow || window->width <= 0) return;
    GLint framebuffer = 0;
    if (raster.getInteger) raster.getInteger(GL_FRAMEBUFFER_BINDING, &framebuffer);
    if (framebuffer != 0) return;
    {
        std::lock_guard<std::mutex> lock(diagMutex);
        ++observedViewports[context];
    }
    observeGameSpace(w, h, window->width, window->height, window->sourceWidth, window->sourceHeight, "GL viewport");
}
void viewport(GLint x, GLint y, GLsizei w, GLsizei h) {
    if (!viewportGl) return;
    if (passThrough()) {
        viewportGl(x, y, w, h);
        return;
    }
    observeViewport(x, y, w, h);
    raster.viewport(x, y, w, h);
    // The first few window viewports of each context: whether the game draws in
    // window (source) or reduced coordinates, and what was applied.
    if (!raster.currentContext) return;
    EGLContext context = raster.currentContext();
    {
        std::lock_guard<std::mutex> lock(diagMutex);
        if (diagViewports[context] >= 3) return;
    }
    GLint framebuffer = 0;
    if (raster.getInteger) raster.getInteger(GL_FRAMEBUFFER_BINDING, &framebuffer);
    robian::RasterSize size{};
    if (framebuffer != 0 || !rasterSize(size)) return;
    GLint applied[4] = {};
    if (raster.getInteger) raster.getInteger(GL_VIEWPORT, applied);
    {
        std::lock_guard<std::mutex> lock(diagMutex);
        ++diagViewports[context];
    }
    DIAG("GL viewport game=%d,%d %dx%d applied=%d,%d %dx%d window=%dx%d buffer=%dx%d (%s)", x, y, w, h, applied[0],
         applied[1], applied[2], applied[3], size.sourceWidth, size.sourceHeight, size.width, size.height,
         applied[2] != w || applied[3] != h ? "scaled to buffer" : "unchanged");
}
void scissor(GLint x, GLint y, GLsizei w, GLsizei h) {
    if (scissorGl) {
        if (passThrough())
            scissorGl(x, y, w, h);
        else
            raster.scissor(x, y, w, h);
    }
}
void bindFramebuffer(GLenum target, GLuint name) {
    if (!bindGl) return;
    robian::render_log::gles::notifyBindFramebuffer(target, name);
    if (passThrough()) {
        bindGl(target, name);
        return;
    }
    if (name == 0) name = redirectFramebuffer;
    robian::shader_mods::bindingFramebuffer(target, name);
    raster.bind(target, name);
}
// Whether the redirect is bound to |target| (standing in for the window there).
bool redirectBound(GLenum target) {
    if (!redirectFramebuffer || passThrough()) return false;
    GLint binding = 0;
    rawInteger(target == GL_READ_FRAMEBUFFER ? GL_READ_FRAMEBUFFER_BINDING : GL_DRAW_FRAMEBUFFER_BINDING, &binding);
    return GLuint(binding) == redirectFramebuffer;
}
// The redirect's attachment for a window buffer (GL_BACK, GL_COLOR, GL_DEPTH, GL_STENCIL).
GLenum redirectAttachment(GLenum buffer) {
    switch (buffer) {
        case GL_BACK:
        case GL_COLOR:
            return GL_COLOR_ATTACHMENT0;
        case GL_DEPTH:
            return GL_DEPTH_ATTACHMENT;
        case GL_STENCIL:
            return GL_STENCIL_ATTACHMENT;
        default:
            return buffer;
    }
}
// The game sees the window wherever the redirect stands for it.
void reportWindow(GLenum name, GLint* data) {
    if (!data || !redirectFramebuffer || passThrough()) return;
    switch (name) {
        case GL_DRAW_FRAMEBUFFER_BINDING:
        case GL_READ_FRAMEBUFFER_BINDING:
            if (GLuint(*data) == redirectFramebuffer) *data = 0;
            break;
        case GL_DRAW_BUFFER0:
            if (*data == GL_COLOR_ATTACHMENT0 && redirectBound(GL_DRAW_FRAMEBUFFER)) *data = GL_BACK;
            break;
        case GL_READ_BUFFER:
            if (*data == GL_COLOR_ATTACHMENT0 && redirectBound(GL_READ_FRAMEBUFFER)) *data = GL_BACK;
            break;
        default:
            break;
    }
}
std::mutex resolveMutex;
std::map<EGLContext, ResolveTarget> resolveTargets;
GLenum readColorFormat(GLint read) {
    GLint buffer = GL_COLOR_ATTACHMENT0, type = GL_NONE, name = 0, format = 0;
    glGetIntegerv(GL_READ_BUFFER, &buffer);
    if (read == 0 || buffer == GL_NONE) return GL_RGBA8;
    glGetFramebufferAttachmentParameteriv(GL_READ_FRAMEBUFFER, GLenum(buffer), GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE,
                                          &type);
    glGetFramebufferAttachmentParameteriv(GL_READ_FRAMEBUFFER, GLenum(buffer), GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME,
                                          &name);
    if (type != GL_RENDERBUFFER || name <= 0) return GL_RGBA8;
    GLint previous = 0;
    glGetIntegerv(GL_RENDERBUFFER_BINDING, &previous);
    glBindRenderbuffer(GL_RENDERBUFFER, GLuint(name));
    glGetRenderbufferParameteriv(GL_RENDERBUFFER, GL_RENDERBUFFER_INTERNAL_FORMAT, &format);
    glBindRenderbuffer(GL_RENDERBUFFER, GLuint(previous));
    return format ? GLenum(format) : GL_RGBA8;
}
}  // namespace robian::screen
