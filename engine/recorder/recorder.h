// The screen recorder: every frame frame generation's presenter shows or
// generates goes to a hardware encoder at the time it is due on the display.
// See README.md.
#pragma once
#include <EGL/egl.h>
#include <cstdint>
#include <string>

namespace robian::recorder {

enum Codec { CodecHevc, CodecAvc, CodecAv1 };

// What the profile says (VIRTUAL_RECORDER_*, read in screen/config.cpp).
struct Settings {
    bool enabled = false;      // VIRTUAL_RECORDER: frames pass through the presenter
    // VIRTUAL_RECORDER_MODE=screen: the app records the whole screen itself,
    // and the engine neither redirects windows nor records.
    bool screen = false;
    // VIRTUAL_RECORDER_SESSION: the recording asked for, or empty to stop it.
    // Without the key (a profile read while the app rewrote it) the session
    // stays as it was: only an empty value stops a recording.
    std::string session;
    bool hasSession = false;
    int captureFps = 0;        // 0: every frame
    int resolution = 0;        // short side in pixels; 0: the game's; negative: a percentage of it
    int codec = CodecHevc;
    int bitrateMbps = 0;       // with quality 0 (Custom): megabits a second; 0 there: chosen from the size and the rate
    float quality = 1.6f;      // VIRTUAL_RECORDER_QUALITY: a share of the bitrate the size and the rate call for; 0: Custom
    bool constantBitrate = false;
    int keyframeSeconds = 1;   // VIRTUAL_RECORDER_KEYFRAME: seconds between key frames
    int encodeLimit = 0;       // frames a second the encoder takes, 0 when not known
    bool internalAudio = true; // the game's own sound in the file
    int limitMinutes = 0, limitMb = 0;  // 0: none
    // The running recording, as the app's controls set it: nothing is taken
    // while it is paused (VIRTUAL_RECORDER_PAUSED), and the game's sound is
    // left out while it is muted (VIRTUAL_RECORDER_MUTE_GAME).
    bool paused = false, muteGame = false;
    // Where recordings go: "recordings" beside the folder of the game
    // profiles, or the game's own data in the module (screen/config.cpp).
    std::string folder;
    bool operator==(const Settings& other) const {
        return enabled == other.enabled && screen == other.screen && session == other.session && captureFps == other.captureFps &&
               resolution == other.resolution && codec == other.codec && bitrateMbps == other.bitrateMbps &&
               quality == other.quality &&
               constantBitrate == other.constantBitrate && keyframeSeconds == other.keyframeSeconds && encodeLimit == other.encodeLimit &&
               internalAudio == other.internalAudio && limitMinutes == other.limitMinutes && limitMb == other.limitMb &&
               paused == other.paused && muteGame == other.muteGame &&
               folder == other.folder;
    }
    bool operator!=(const Settings& other) const { return !(*this == other); }
};

// Applies the profile's settings: a new session id starts a recording, an
// empty or another one stops it.
void configure(const Settings& settings);
Settings settings();

// The recorder is on for this game: its windows must be redirected to the
// presenter even with frame generation off, which then shows the game's own
// frames (x1).
bool wanted();

// A recording is running and wants frames.
bool recording();

// On the presenter thread, its |context| current and |surface| (width x
// height) holding the frame due on the display at |dueNs| (CLOCK_MONOTONIC).
// Copies it on the GPU; the encoding happens on threads of the recorder's own.
void captureGles(EGLDisplay display, EGLSurface surface, EGLContext context, int width, int height, int64_t dueNs);

// With |context| current, before it is destroyed: frees what captureGles made in it.
void releaseGles(EGLContext context);

}  // namespace robian::recorder
