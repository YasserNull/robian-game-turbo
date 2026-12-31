#pragma once
#include "cpu_motion.h"
#include "framegen.h"
#include "pacing.h"
#include "../scenecapture/gles.h"
#include "../recorder/recorder.h"
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl31.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#define FRAMEGEN_LOG(level, ...) __android_log_print(level, "FrameGen", __VA_ARGS__)

struct AImageReader;
struct AImage;
struct AHardwareBuffer;

namespace framegen {

// Same layout as AImageReader_ImageListener and AHardwareBuffer_Desc. The
// API 26 entry points are resolved at run time because the module targets
// API 24.
struct ImageListener {
    void* context;
    void (*onImageAvailable)(void* context, AImageReader* reader);
};
struct BufferDesc {
    uint32_t width, height, layers, format;
    uint64_t usage;
    uint32_t stride, rfu0;
    uint64_t rfu1;
};

struct Ndk {
    int32_t (*readerNew)(int32_t, int32_t, int32_t, uint64_t, int32_t, AImageReader**) = nullptr;
    void (*readerDelete)(AImageReader*) = nullptr;
    int32_t (*readerWindow)(AImageReader*, ANativeWindow**) = nullptr;
    int32_t (*readerListener)(AImageReader*, ImageListener*) = nullptr;
    // Not AImageReader_acquireLatestImageAsync: on the frames it skips it can
    // hand back an acquire fence it has also given away as a release fence, so
    // the descriptor is closed under us (fdsan abort in the GL driver).
    int32_t (*acquireNext)(AImageReader*, AImage**, int*) = nullptr;
    void (*imageDelete)(AImage*, int) = nullptr;
    int32_t (*imageBuffer)(const AImage*, AHardwareBuffer**) = nullptr;
    int32_t (*imageTimestamp)(const AImage*, int64_t*) = nullptr;
    void (*bufferDescribe)(const AHardwareBuffer*, BufferDesc*) = nullptr;
    void (*bufferAcquire)(AHardwareBuffer*) = nullptr;
    void (*bufferRelease)(AHardwareBuffer*) = nullptr;
    int32_t (*setFrameRate)(ANativeWindow*, float, int8_t) = nullptr;  // API 30, optional
    bool ok = false;
};
const Ndk& ndk();

struct Pacing {
    int multiplier;
    float displayHz;
    int64_t sourceCapNs;
    float generatedCapFps;            // most generated frames a second, 0 = no cap
    int mode;                         // Mode in pacing.h
    bool hardwareMotion;              // setHardwareMotion
    bool force;                       // setForceGeneration
    bool ahead;                       // setGuessAhead
    int scale = 100;                  // setGeneratedScale
    float shutter = 0.f;              // setFrameBlending
    virtual_blur::ColorFilter color;  // setColorCorrection
};
Pacing pacing();
void notifyGenerated();
OutputEffect outputEffect();
OutputEffectRelease outputEffectRelease();
void markPresenterThread();
int64_t nowNs();

// The game's depth and picture without the HUD, for the frame just taken in: a
// shader storage buffer holding both without padding, top row first.
struct SceneFrame {
    GLuint buffer = 0;
    int width = 0, height = 0;
    int depthWord = 0, colorWord = 0;  // where each starts, in 32-bit words
    int depth = 0, color = 0;          // formats, see kSceneBuffer
    bool reversed = true;              // larger depth values are nearer
    bool depthKnown = true;            // false: which are nearer is not known, only the picture is used
};

// All GPU work of the presenter. Requires the presenter's context current.
class Gpu {
public:
    // Builds the copy and present programs; with |compute| also the optical
    // flow and interpolation programs. Returns false only if presenting is
    // impossible. interpolationAvailable() tells whether frames can be made.
    bool init(bool compute);
    void release();
    bool interpolationAvailable() const { return interpolation_; }

    // Copies the frame after the current one. The current pair can still be
    // drawn, unless the size is another one. False when textures cannot be
    // allocated.
    bool prepare(GLuint externalTexture, int width, int height);
    // The frame prepared becomes the current one.
    void advance();
    bool ingest(GLuint externalTexture, int width, int height);  // both
    // For the frame copied last. Pairs whose two frames both have a scene are
    // made from it. The buffer is read by commands issued here, not later.
    bool ingestScene(const SceneFrame& scene);
    // The frame copied last and the one before it, as the game showed them.
    GLuint newestColor() const { return newest() >= 0 ? frames_[newest()].color : 0; }
    GLuint beforeNewestColor() const { return beforeNewest() >= 0 ? frames_[beforeNewest()].color : 0; }
    bool hasPair() const { return previous_ >= 0 && current_ >= 0 && interpolation_ && sizeInterpolates_; }

    // The search for motion on the CPU (cpu_motion.h), for the pair the frame
    // copied last ends, while an earlier one is drawn. pack() has the GPU write
    // out what the search reads, startSearch() starts it once that is done (or
    // waits for it), analyze() takes the result. One pair at a time.
    void setCpuSearch(bool on) { cpuSearch_ = on; }
    bool canSearch() const;
    // Whether that pair is still to be packed and nothing is in the way.
    bool wantsPack() const;
    void pack();
    void startSearch();
    // Whether the current pair's motion is there.
    bool searched() const;
    // The pair on show needs none any more. One already running for the pair
    // after it goes on.
    void dropSearch();
    double searchMs() const { return motion_ ? motion_->milliseconds() : 0.0; }     // right after analyze()
    void onSearched(std::function<void()> call) { onSearched_ = std::move(call); }  // called on another thread

    // The motion between the previous and current frame, once a pair: what the
    // CPU found, or else the GPU's own search. |count|: for takeStill().
    void analyze(bool count = false);
    // Of the tiles with detail, the share that did not move in a pair analysed
    // with |count|: about 1 while the camera stands still, whatever else moves.
    // Each such pair comes once, a pair or two late, as this never waits for the
    // GPU; -1 = none ready.
    float takeStill();
    // Draws to the bound window: an in-between frame at phase t, or the real frame.
    void drawPhase(float t, int outputWidth, int outputHeight);
    void drawCurrent(int outputWidth, int outputHeight);
    void drawMix(float t, int outputWidth, int outputHeight);
    // Draws to the window after this are mixed in at |weight| over what is
    // there; 1, the default, replaces it.
    void setWeight(float weight) { weight_ = weight; }
    // With a |mode| (OutputScale), draws to the window go to a picture of
    // |width| x |height| instead, which upscale() draws over the window.
    // False when that cannot be made: draws then go to the window.
    bool setUpscale(int mode, int width, int height);
    void upscale(int outputWidth, int outputHeight);

private:
    static constexpr int kMaxLevels = 5;
    struct Frame {
        GLuint color = 0, colorFbo = 0;
        GLuint luma[kMaxLevels] = {};
        GLuint lumaFbo[kMaxLevels] = {};
        // Its own luma, not the scene's or one matched to a fade, is there: on
        // the finest level, on all of them, in motion_.
        bool plain = false, pyramid = false, onCpu = false;
        GLuint bytes = 0;  // kPack
        bool mapped = false;
        uint64_t serial = 0;
        // From ingestScene().
        GLuint sceneColor = 0, sceneDepth = 0, sceneCheck = 0;
        bool scene = false;
    };
    // Built at the first scene: most games have none.
    struct ScenePrograms {
        GLuint check = 0, color = 0, depth = 0, hud = 0;
        GLuint luma = 0, decide = 0, pick = 0, compose = 0;  // the passes of the same name, with SCENE
        bool tried = false, ok = false;
    } scene_;
    GLuint hud_ = 0;
    void prepareScene();
    void releaseScenePrograms();
    bool scenePair() const { return hasPair() && frames_[previous_].scene && frames_[current_].scene; }
    int newest() const { return next_ >= 0 ? next_ : current_; }
    int beforeNewest() const { return next_ >= 0 ? current_ : previous_; }
    void findHud();
    void bindDepth();
    bool allocate(int width, int height);
    bool allocateAnalysis();
    void freeAnalysis();
    void freeSized();
    // |scene|: the later frame of a pair with scenes, whose luma |frame| gets.
    void drawLuma(Frame& frame, const Frame* scene, bool faded);
    void buildPyramid(Frame& frame, bool faded = false);
    void matchFade();
    void estimate(int level, bool forward);
    void barrier();
    void bindWindow(int width, int height);
    void drawTriangle();
    float weight_ = 1.f;
    // Binds the camera-model texture to unit 7 of |program| and its size uniform.
    void bindCamera(GLuint program);
    // The color correction of |program|, which draws the window; none unless |correct|.
    void setColor(GLuint program, bool correct = true);

    // Qualcomm's hardware frame extensions on this GPU, read once in init()
    // (GL_QCOM_motion_estimation, GL_QCOM_frame_extrapolation).
    void readHardware();

    bool interpolation_ = false, sizeInterpolates_ = false, legacyIngest_ = false;
    bool hwMotion_ = false;
    int hwMotionBlockX_ = 0, hwMotionBlockY_ = 0;
    using ExtrapolateProc = void (*)(GLuint src1, GLuint src2, GLuint output, GLfloat scaleFactor);
    ExtrapolateProc hwExtrapolate_ = nullptr;
    // Hardware motion vectors (setHardwareMotion): both directions from
    // GL_QCOM_motion_estimation, then one refinement pass per direction.
    using EstimateProc = void (*)(GLuint ref, GLuint target, GLuint output);
    EstimateProc hwEstimate_ = nullptr;
    bool estimateHardware();
    bool ensureHwFlowTargets();
    bool hwFlowFailed_ = false, hwFlowLogged_ = false;
    GLuint flowHardware_ = 0;  // kFlow with HWPREDICT
    GLuint hwLuma_[2] = {}, hwLumaFbo_[2] = {}, hwVectors_[2] = {};
    int hwLumaWidth_ = 0, hwLumaHeight_ = 0;
    GLuint vao_ = 0, vbo_ = 0;
    GLuint ingest_ = 0, luma_ = 0, downsample_ = 0, blit_ = 0, mix_ = 0;
    // In-between frames: still tiles once per real frame; per phase the tile
    // classes, the per-block motion decision and the light final pass.
    GLuint staticTiles_ = 0, classify_ = 0, decide_ = 0, pick_ = 0, compose_ = 0;
    GLuint flowTop_ = 0, flowRefine_ = 0, median_ = 0, stats_ = 0, occlusion_ = 0, clear_ = 0, splat_ = 0, resolve_ = 0;
    // Camera model of the last pair (7x1 RGBA32F); see kCamera in shaders.h.
    GLuint camera_ = 0;
    // Brightness change of the pair (1x1 RGBA32F); see kFade in shaders.h.
    GLuint fade_ = 0, fadeTexture_ = 0;

    int width_ = 0, height_ = 0, levels_ = 0;
    int levelWidth_[kMaxLevels] = {}, levelHeight_[kMaxLevels] = {};
    int gridWidth_[kMaxLevels] = {}, gridHeight_[kMaxLevels] = {};
    Frame frames_[CpuMotion::kFrames];
    int previous_ = -1, current_ = -1, next_ = -1;
    uint64_t serial_ = 0;
    GLuint flowF_[kMaxLevels] = {}, flowB_[kMaxLevels] = {};
    // flowF_[0] / flowB_[0] end up holding the final L0 flow (median, then occlusion fix).
    GLuint smoothF_ = 0, smoothB_ = 0, fieldF_ = 0, fieldB_ = 0, statsTexture_ = 0, lastStats_ = 0;
    GLuint cameraTexture_ = 0;
    GLuint keys_[2] = {};
    // staticMask_: per 16x16 tile, unchanged between the two frames (once per
    // real frame). tiles_: per tile, still / uniform motion / complex (per
    // phase). blocks_: per 4x4-pixel block, motion and side (per phase).
    // picks_: the same per 2x2 pixels, what the final pass draws.
    GLuint staticMask_ = 0, tiles_ = 0, blocks_ = 0, picks_ = 0;
    // What kStaticTiles counts, until the CPU has read it: tiles with detail
    // and those of them that stood still.
    struct DetailCount {
        GLuint buffer = 0;
        GLsync done = nullptr;
    } counts_[4];
    int nextCount_ = 0;
    float standing_ = -1.f;  // the same from the CPU's search
    void freeCounts();
    enum class Search { None, Packed, Started } search_ = Search::None;
    uint64_t searchBefore_ = 0, searchAfter_ = 0;  // the frames of the pair, by serial
    bool cpuSearch_ = true;
    GLuint pack_ = 0;
    std::function<void()> onSearched_;
    std::unique_ptr<MotionThread> motion_;
    uint64_t motionEnd_ = 0;  // the last frame of the pair motion_ searched last
    bool canPack() const;
    bool takeSearch(bool count);
    void unmap();
    GLsizeiptr packedRow() const;
    int blockWidth_ = 0, blockHeight_ = 0;
    // In-between frames below full resolution are composed here, then scaled
    // to the window.
    GLuint composeTexture_ = 0, composeFbo_ = 0;
    int composeWidth_ = 0, composeHeight_ = 0;
    void freeCompose();
    // What the draws to the window go to while upscaling, 0 = the window.
    GLuint shownTexture_ = 0, shownFbo_ = 0, upscale_ = 0;
    int shownWidth_ = 0, shownHeight_ = 0, upscaleMode_ = 0;
    void freeUpscale();
};

// GPU time of the presenter's passes (GL_EXT_disjoint_timer_query). Results
// are read a few frames later and never waited on; a busy query slot drops
// its sample.
struct Stat {
    double sum = 0.0, max = 0.0;
    uint64_t count = 0;
    void add(double ms) {
        sum += ms;
        max = ms > max ? ms : max;
        ++count;
    }
    double mean() const { return count ? sum / double(count) : 0.0; }
    void clear() { *this = Stat{}; }
};

class GpuTimer {
public:
    enum Stage { Ingest, Analyze, Phase, Current, kStages };
    void init();
    void release();
    void begin(Stage stage);
    void end();
    // Milliseconds per sample since the last call (-1 = none); resets.
    void take(double out[kStages]);

private:
    static constexpr int kRing = 8;
    void collect();
    bool ok_ = false;
    PFNGLGETQUERYOBJECTUI64VEXTPROC result64_ = nullptr;
    GLuint queries_[kStages][kRing] = {};
    bool pending_[kStages][kRing] = {};
    int next_[kStages] = {};
    bool active_ = false;
    double sum_[kStages] = {};
    uint32_t count_[kStages] = {};
};

class Session {
public:
    Session(ANativeWindow* window, int width, int height, int readerImages);
    ~Session();
    bool start();
    void stop();
    ANativeWindow* readerWindow() const { return readerWindow_; }
    void queued();
    // Counts each frame as it reaches the reader (countArrivals in framegen.h).
    void countArrivals(void (*onArrival)());
    // Game thread: wall time its last present call and the acquire before it took.
    void gameWaits(int64_t acquireNs, int64_t presentNs);
    void setOutputScale(const OutputScale& scale);

private:
    enum class State { Starting, Running, Failed };
    struct Import {
        AHardwareBuffer* buffer;
        EGLImageKHR image;
        GLuint texture;
        uint64_t used;
    };

    struct InFlight {
        AImage* image;
        int fence;
        int64_t stamp;    // when the game queued it, 0 = unknown
        int64_t readyNs;  // when it was seen to have finished rendering, 0 = not yet
        int64_t takenNs;  // when it was taken from the reader
    };

    static void onImage(void* context, AImageReader* reader);
    void run();
    bool setupEgl();
    void teardownEgl();
    GLuint import(AHardwareBuffer* buffer);
    void dropImports();
    // A descriptor that signals when the GPU has done all asked of it so far; -1
    // when it cannot be had.
    int flushedFence();
    void releaseImage(AImage* image, int fence);
    void sizeWindow(int width, int height);
    int acquireAll();
    void takeQueued();
    // Sleeps until |untilNs| at most: until the game queues a frame, one in
    // flight has finished rendering, or the search for motion gets further.
    void rest(int64_t untilNs);
    // rest() until |untilNs|, copying the game's next frame meanwhile. |motion|:
    // or until the current pair's motion is there. False when the session is
    // stopping.
    bool waitUntil(int64_t untilNs, bool motion = false);
    void wake();
    // Copies the oldest frame in flight that has finished rendering: its buffer
    // goes back to the game and the search for its motion starts. |early|: the
    // pair before it is still on show.
    void takeNext(bool early);
    bool takeIn(const InFlight& frame, bool early);
    void startSearch();
    void packedBy(int fence);  // -1: it is known to be done
    void showNext();
    // The game has stopped, as on a menu that stands still: the picture that
    // stays is its last frame, not one guessed past it.
    void settle();
    // Shows the frame drawn, at |when| (0 = now). |refreshNs|: |when| is a
    // refresh of the display, not a time; |first| marks the first frame of a
    // batch.
    bool present(int64_t when, int64_t refreshNs = 0, bool first = false);
    void record(int64_t dueNs, int drawnWidth = 0, int drawnHeight = 0);
    // Reads back when earlier presents reached the display
    // (EGL_ANDROID_get_frame_timestamps): a refresh on the display's vsync
    // grid, and which frames came late or never.
    float displayHz(const Pacing& settings);
    void pollVsync();
    void hintFrameRate();

    ANativeWindow* window_;
    int width_, height_;
    int readerImages_;
    AImageReader* reader_ = nullptr;
    ANativeWindow* readerWindow_ = nullptr;
    ImageListener listener_{};
    std::thread thread_;

    std::mutex mutex_;
    std::condition_variable started_;
    std::atomic<bool> stopping_{false};
    State state_ = State::Starting;
    int wakeFd_ = -1;  // an eventfd, written by wake()
    std::atomic<uint64_t> queued_{0};
    std::atomic<void (*)()> onArrival_{nullptr};
    std::atomic<bool> countsArrivals_{false};
    // The game's own frame period, from its presents (game thread writes).
    // The frames the presenter takes cannot give it: while a batch is spread
    // over the period, frames the game queues meanwhile are replaced, so a
    // period measured from the frames taken matches the batch, whatever the
    // game's rate (Minecraft through Starling: the game at 41 fps, x2 locked
    // at 20 real frames a second).
    std::atomic<int64_t> gameQueuedAt_{0}, gamePeriodNs_{0};

    // Presenter thread only.
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLConfig config_ = nullptr;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    bool compute_ = false, nativeFence_ = false, surfaceLost_ = false;
    PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC nativeClientBuffer_ = nullptr;
    PFNEGLCREATEIMAGEKHRPROC createImage_ = nullptr;
    PFNEGLDESTROYIMAGEKHRPROC destroyImage_ = nullptr;
    PFNGLEGLIMAGETARGETTEXTURE2DOESPROC imageTarget_ = nullptr;
    PFNEGLCREATESYNCKHRPROC createSync_ = nullptr;
    PFNEGLDESTROYSYNCKHRPROC destroySync_ = nullptr;
    PFNEGLWAITSYNCKHRPROC waitSync_ = nullptr;
    PFNEGLCLIENTWAITSYNCKHRPROC clientWaitSync_ = nullptr;
    PFNEGLDUPNATIVEFENCEFDANDROIDPROC dupFence_ = nullptr;
    PFNEGLPRESENTATIONTIMEANDROIDPROC presentationTime_ = nullptr;
    PFNEGLGETNEXTFRAMEIDANDROIDPROC nextFrameId_ = nullptr;
    PFNEGLGETCOMPOSITORTIMINGANDROIDPROC compositorTiming_ = nullptr;
    PFNEGLGETFRAMETIMESTAMPSANDROIDPROC frameTimestamps_ = nullptr;
    bool timestamps_ = false;
    struct RealSource {
        int64_t stamp = 0, takenNs = 0;
    };
    struct Presented {
        EGLuint64KHR id;
        int64_t target;  // refresh it was queued for, 0 = none
        int64_t refreshNs;
        bool first;
        RealSource source;  // the real frame it shows, if any
        int64_t presentNs;  // when it was presented
    };
    std::deque<Presented> pendingFrames_;
    int64_t vsyncRef_ = 0;
    DisplayRate displayRate_;
    Playout playout_;
    CameraMotion cameraMotion_;
    Lead lead_;
    uint64_t pairs_ = 0, pairsGuessed_ = 0;  // since the last report
    int64_t leadNs_ = 0;                     // of all of them
    Backlog backlog_;
    GeneratedCap generatedCap_;
    int displayPhases_ = 0;  // capPhases for the display's own rate
    uint64_t framesCrossFaded_ = 0, lastQueued_ = 0;
    uint64_t framesCapped_ = 0;  // pairs the generated cap left without in-between frames
    // Frames queued for a refresh of their own that came on it, later, never.
    uint64_t framesOnTime_ = 0, framesLate_ = 0, framesLost_ = 0, framesCaughtUp_ = 0;
    std::vector<Import> imports_;
    uint64_t importClock_ = 0;
    Gpu gpu_;
    int frameWidth_ = 0, frameHeight_ = 0;
    // Mode and size asked for (any thread), and what this thread last sized
    // the window for. |upscaling_|: the frames shown go through the pass.
    std::atomic<uint64_t> outputScale_{0};
    uint64_t sizedScale_ = 0;
    bool upscaling_ = false, upscaleFailed_ = false;
    int64_t lastStamp_ = 0;
    // When the previous frame was due on the display, for the output effects.
    int64_t lastShown_ = 0;
    int64_t guessedNs_ = 0;  // refresh of the picture shown last, when it is a guess
    int drawWidth_ = 0, drawHeight_ = 0;
    double period_ = 0.0;
    float hintedHz_ = -1.f;
    uint64_t framesIn_ = 0, framesGenerated_ = 0, framesSkipped_ = 0;
    KeepUp keepUp_;
    RealOnly realOnly_;
    uint64_t keepUpQueued_ = 0;  // queued_ at the last frame taken in
    int leftOut_ = 0;            // game frames left out on purpose since then
    int64_t apartNs_ = 0;        // least time between two frames taken in, 0 = every frame
    LoadGuard loadGuard_;
    // Game first mode (pacing.h). Starts over, with a new baseline, each time
    // the mode is chosen.
    GameFirst gameFirst_;
    int lastMode_ = -1;
    uint64_t framesProbed_ = 0;      // real frames that paused generation to measure the game's own rate
    std::deque<InFlight> inflight_;  // taken in, oldest first, rendering maybe unfinished
    // The frame after the current pair, copied (Gpu::prepare).
    struct Next {
        bool taken = false;
        int64_t stamp = 0, readyNs = 0, takenNs = 0;
    } next_;
    // The real frame the next present() shows: its queue time and when it was taken in, 0 = none.
    RealSource realSource_;
    // Ms per real frame shown: queued to taken in, taken in to its present, its present to the
    // display, and all of it (EGL_ANDROID_get_frame_timestamps).
    Stat inStat_, holdStat_, showStat_, pathStat_;
    int packedFence_ = -1;      // signals when the CPU can read what Gpu::pack() asked for
    bool searchAhead_ = false;  // the last pair got in-between frames made from its motion
    CpuSearch cpuSearch_;
    int64_t reportAt_ = 0;
    GpuTimer timer_;
    // Presenter wall time per real frame: busy in total, blocked in swaps.
    int64_t busyNs_ = 0, swapNs_ = 0, fenceNs_ = 0;
    // Timed presents whose swap waited over half a refresh, since the last report: the window had
    // no free buffer for one more frame ahead.
    uint64_t swapWaits_ = 0;
    // Refreshes a frame may be queued ahead of its own at most: Playout::aheadRefreshes(), or
    // fewer once swaps wait (kSwapWaits).
    int aheadMost_ = Playout::kAheadRefreshes;
    static constexpr double kSwapWaits = 2.0;  // a second
    int64_t waitedNs_ = 0;                // of the current real frame, for its refreshes
    Stat readyStat_;                      // ms from a game frame's present to its end on the GPU, where that was seen
    Stat busyStat_, swapStat_, gapStat_;  // ms: one frame processed, one swap, between two frames processed
    // CPU ms per real frame: the buffer import, the pacing decision, GL
    // commands issued for the engine's passes, the output effect per present.
    Stat importStat_, planStat_, submitStat_, effectStat_;
    Stat searchStat_;                                   // ms of one search on the CPU
    uint64_t pairsSearched_ = 0, pairsUnsearched_ = 0;  // on the CPU: in time, and not
    int64_t submitNs_ = 0;
    int64_t lastProcessStartNs_ = 0;
    // The scene SceneCapture captured of the frames taken in.
    void takeScene(int64_t stamp);
    void returnScenes(bool all);
    uint64_t scenesTaken_ = 0, scenesUsed_ = 0;
    struct HeldScene {
        robian::scene_capture::Frame scene;
        EGLSyncKHR sync;
    };
    std::deque<HeldScene> scenesHeld_;  // the GPU may still read them
    int64_t sceneLookedAt_ = 0;
    robian::scene_capture::GlReader sceneReader_;
    std::string sceneText_;
    uint64_t phaseHistogram_[17] = {};                   // real frames by phases shown (index 16 = more)
    uint64_t framesBudgetCut_ = 0, framesGuardCut_ = 0;  // real frames with fewer phases than the cap allowed
    // Game side, written by the game's thread.
    std::atomic<int64_t> gameAcquireNs_{0}, gamePresentNs_{0}, gameFrames_{0}, gameLastNs_{0}, gameIntervalNs_{0};
    std::atomic<int64_t> gameGapSumNs_{0}, gameGapMaxNs_{0}, gameGapCount_{0};
};

}  // namespace framegen
