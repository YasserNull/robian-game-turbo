#pragma once
// Frame generation.
//
// The game renders into an AImageReader that stands in for its window. A
// presenter thread with its own GLES 3.1 context owns the real window: for
// every new game frame it estimates optical flow once (hierarchical block
// matching on a luma pyramid, after AMD FidelityFX Optical Flow) and then
// presents the interpolated in-between frames followed by the real frame,
// spread over the game's frame period with eglPresentationTimeANDROID. The
// game thread only queues its frame and never waits for the presenter. See
// README.md in this directory.
#include <EGL/egl.h>
#include <android/native_window.h>
#include <cstdint>
#include <memory>
#include "../effects/color_filter.h"

namespace framegen {

class Session;

// Frames per real frame: 1 (off) to kMaxMultiplier. Applies live to running sessions.
constexpr int kMaxMultiplier = 16;
void configure(int multiplier);
int multiplier();
// Whether generation is or was on in this process. The game's new surfaces are then redirected even
// while it is off: only a redirected one can be switched on live.
bool used();

// Display ceiling in Hz (0 = unknown) and the real-frame cap period in ns
// (0 = none). The presenter derives the number of phases from these.
void setPacing(float displayHz, int64_t sourceCapNs);

// Most generated frames a second (0 = no cap; default 120). The game's own
// frames neither count nor are limited.
void setGeneratedCap(float fps);

// Frame generation mode: 0 Quality (default), 1 Game first (Mode in
// pacing.h). Applies live to running sessions.
void setMode(int mode);

// Hardware motion search: where the GPU offers GL_QCOM_motion_estimation with
// 8x8 blocks (Adreno 7xx), the motion search starts from the GPU's hardware
// motion vectors instead of our coarse levels. Off by default; applies live.
void setHardwareMotion(bool on);

// Force generation: every real frame gets the full multiplier (within the
// generated cap) even when generation slows the game, whatever the display's
// rate: the load guard and Game first's steps are skipped, and KeepUp draws all
// frames from the start and keeps them, even when game frames are lost for
// them. Past the display's rate they are seen only with frame blending on.
// Takes in fewer game frames where that makes room for more generated ones.
// Off by default; applies live.
void setForceGeneration(bool on);

// Guessing ahead (experimental): real frames are shown up to half a game frame
// sooner, and the refreshes until the next one get pictures guessed past them
// along the last motion. They overshoot when the motion stops. Off by default;
// applies live.
void setGuessAhead(bool on);

// Width and height of the in-between frames, in percent of the window (50 to
// 100). Below 100 they are composed smaller and scaled up; real frames keep
// full size. 100 by default; applies live.
void setGeneratedScale(int percent);

// Frame blending, 0 (off) to 1: the part of a refresh over which frames
// beyond the display's rate are merged into the one it shows. Off, only the
// last one drawn for a refresh is shown.
void setFrameBlending(float shutter);

// Color correction of every frame shown, real and generated: the filters of
// the active filter profile. Applied in the draws that make the frame, after
// the motion search, so frames must arrive uncorrected.
void setColorCorrection(const virtual_blur::ColorFilter& filter);

// True on the presenter thread. Every hook on EGL, GLES or ANativeWindow
// entry points must call straight through to the original when this is set.
bool onPresenterThread();

// Counts frames the presenter generated (for the FPS overlay).
void setGeneratedFrameCallback(void (*callback)());

// Post-processing of every frame the presenter shows, real and generated
// (motion blur, frame blending), on the presenter thread with its context
// current, just before the frame is queued. |intervalNs| is the time from the
// previous frame shown to this one, 0 for the first. |release| frees what
// |draw| made for the surface, before the presenter's context is destroyed.
using OutputEffect = void (*)(EGLDisplay display, EGLSurface surface, int64_t intervalNs);
using OutputEffectRelease = void (*)(EGLDisplay display, EGLSurface surface, EGLContext context);
void setOutputEffects(OutputEffect draw, OutputEffectRelease release);

// Upscaling of every frame shown, real and generated, to |width| x |height|:
// the game's frames then come in at their own size and the motion search and
// the in-between frames work on that. |mode| is virtual_blur::UpscaleMode,
// 0 for none (the compositor scales).
struct OutputScale {
    int mode = 0, width = 0, height = 0;
};
// Any thread, while the session runs; applies from the next real frame on.
void setOutputScale(const std::shared_ptr<Session>& session, const OutputScale& scale);

// Creates a redirect for |window| at the given buffer size. Returns nullptr
// when the device lacks the required APIs (Android 8.0+, GLES 3 and
// EGL_ANDROID_get_native_client_buffer) or the presenter could not start; the
// caller then renders to |window| as usual. |readerImages| 0 keeps the
// reader's default (2), enough for a game that renders into it itself; a
// producer that must always find a free buffer, as SurfaceFlinger composing a
// virtual display, asks for more (up to 6).
std::shared_ptr<Session> createSession(ANativeWindow* window, int width, int height, const OutputScale& scale = {},
                                       int readerImages = 0);

// The window the game must render into instead of the real one.
ANativeWindow* sessionWindow(const std::shared_ptr<Session>& session);

// Called on the game thread right after a frame was queued to sessionWindow().
// Counts it; never blocks.
void sourceQueued(const std::shared_ptr<Session>& session);
// For a source with no hook in the game (a virtual display the app reads): each frame counts when it
// reaches the reader, in place of sourceQueued, and |onArrival| (may be null) is called for it on
// the reader's thread. Its waits stay unknown.
void countArrivals(const std::shared_ptr<Session>& session, void (*onArrival)());
// Wall time the game's last acquire and present calls took (diagnostics).
void sourceWaits(const std::shared_ptr<Session>& session, int64_t acquireNs, int64_t presentNs);

// Stops the presenter and frees the reader. Call after the game's EGL
// surface or Vulkan surface on sessionWindow() was destroyed.
void destroySession(std::shared_ptr<Session>& session);

}  // namespace framegen
