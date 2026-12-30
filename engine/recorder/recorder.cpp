// The recorder's settings and the life of a recording.
#include "recorder.h"
#include "audio.h"
#include "mp4.h"
#include "timeline.h"
#include "video.h"
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <unistd.h>
#include <atomic>
#include <cinttypes>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <set>
#include <thread>
#include <time.h>

#define RECORDER_LOG(level, ...) __android_log_print(level, "Recorder", __VA_ARGS__)

namespace robian::recorder {
namespace {

int64_t clockNs(clockid_t clock) {
    timespec time{};
    clock_gettime(clock, &time);
    return int64_t(time.tv_sec) * 1000000000LL + time.tv_nsec;
}

// One recording, from its session id to its "done" file.
struct Recording {
    std::string id, folder;  // folder ends with '/'
    Settings settings;
    int64_t startNs = 0;
    std::shared_ptr<Timeline> timeline;  // shared with the sound, which the taps may hold a moment longer
    std::unique_ptr<Mp4> mp4;
    std::unique_ptr<Video> video;
    std::shared_ptr<Audio> audio;  // null without the game's sound
    std::atomic<int64_t> nextSpaceCheckNs{0};
};

std::mutex gLock;
Settings gSettings;  // under gLock
std::atomic<bool> gWanted{false};
std::shared_ptr<Recording> gRecording;  // std::atomic_load/store
std::set<std::string> gSeen;            // session ids started or refused; under gLock
uint64_t gSerial = 0;                   // under gLock
std::atomic<bool> gCopiesLeft{false};   // a presenter context may still hold an ended recording's copies

// The free space below which a recording stops, so the phone is never filled.
constexpr uint64_t kLeastFreeBytes = 300ull * 1024 * 1024;

bool makeFolders(const std::string& path) {
    for (size_t at = 1; at <= path.size(); ++at) {
        if (at != path.size() && path[at] != '/') continue;
        const std::string part = path.substr(0, at);
        if (mkdir(part.c_str(), 0771) != 0 && errno != EEXIST) return false;
    }
    return true;
}

void appendMeta(const std::string& folder, const std::string& lines) {
    if (FILE* file = std::fopen((folder + "meta").c_str(), "a")) {
        std::fputs(lines.c_str(), file);
        std::fclose(file);
    }
}

// The id is the time the app asked for the recording, in ms. Only a recent one
// starts: an old one was left in the profile by a game closed while it recorded.
bool fresh(const std::string& id) {
    char* end = nullptr;
    const long long asked = std::strtoll(id.c_str(), &end, 10);
    if (end == id.c_str() || *end != '\0') return false;
    const long long age = clockNs(CLOCK_REALTIME) / 1000000LL - asked;
    return age > -10000 && age < 15000;
}

void finish(const std::shared_ptr<Recording>& recording, const char* reason) {
    // Away from the thread that stopped it: the encoders may need a moment.
    std::thread([recording, reason] {
        recording->video->finish();
        if (recording->audio) recording->audio->finish();
        recording->mp4->close();
        char lines[256];
        std::snprintf(lines, sizeof(lines),
                      "width=%d\nheight=%d\nframes_taken=%" PRIu64 "\nframes_dropped=%" PRIu64
                      "\nframes_encoded=%" PRIu64 "\nblended_to=%d\nparts=%d\nend=%s\n",
                      recording->video->width(), recording->video->height(), recording->video->framesTaken(),
                      recording->video->framesDropped(), recording->video->framesEncoded(),
                      recording->video->blendedTo(), recording->mp4->parts(), reason);
        appendMeta(recording->folder, lines);
        // The paused stretches, in microseconds since the start: the app cuts them from the microphone.
        std::string pauses;
        for (const auto& pause : recording->timeline->pauses(clockNs(CLOCK_MONOTONIC)))
            pauses += "pause=" + std::to_string(pause.first / 1000) + " " + std::to_string(pause.second / 1000) + "\n";
        if (!pauses.empty()) appendMeta(recording->folder, pauses);
        const int done = open((recording->folder + "done").c_str(), O_CREAT | O_WRONLY | O_CLOEXEC, 0644);
        if (done >= 0) close(done);
        RECORDER_LOG(ANDROID_LOG_INFO, "Recording %s ended (%s): %" PRIu64 " frames taken, %" PRIu64 " left out",
                     recording->id.c_str(), reason, recording->video->framesTaken(),
                     recording->video->framesDropped());
    }).detach();
}

// Under gLock.
void stopLocked(const char* reason) {
    std::shared_ptr<Recording> recording = std::atomic_load(&gRecording);
    if (!recording) return;
    std::atomic_store(&gRecording, std::shared_ptr<Recording>());
    setAudio(nullptr);
    gCopiesLeft = true;
    finish(recording, reason);
}

// Under gLock.
void startLocked(const Settings& settings) {
    if (!media().ok) return;
    if (settings.folder.empty()) {
        RECORDER_LOG(ANDROID_LOG_WARN, "No folder for recordings");
        return;
    }
    auto recording = std::make_shared<Recording>();
    recording->id = settings.session;
    recording->folder = settings.folder + "/" + settings.session + "/";
    recording->settings = settings;
    recording->startNs = clockNs(CLOCK_MONOTONIC);
    recording->timeline = std::make_shared<Timeline>(recording->startNs);
    if (settings.paused) recording->timeline->setPaused(true, recording->startNs);
    if (!makeFolders(recording->folder)) {
        RECORDER_LOG(ANDROID_LOG_ERROR, "Cannot make %s", recording->folder.c_str());
        return;
    }
    recording->mp4 = std::make_unique<Mp4>(recording->folder, settings.internalAudio);
    if (settings.internalAudio) {
        recording->audio = std::make_shared<Audio>(*recording->mp4, recording->timeline);
        recording->audio->setMuted(settings.muteGame);
        if (!recording->audio->start()) {
            recording->audio.reset();
            recording->mp4->withoutAudio();
        }
    }
    char lines[512];
    std::snprintf(lines, sizeof(lines),
                  "id=%s\nstart_wall_ms=%lld\nstart_ns=%" PRId64
                  "\naudio=%d\ncodec=%d\ncapture_fps=%d\nencode_limit=%d\n",
                  settings.session.c_str(), (long long)(clockNs(CLOCK_REALTIME) / 1000000LL), recording->startNs,
                  recording->audio ? 1 : 0, settings.codec, settings.captureFps, settings.encodeLimit);
    appendMeta(recording->folder, lines);
    VideoSettings video;
    video.resolution = settings.resolution;
    video.codec = settings.codec;
    video.bitrateMbps = settings.bitrateMbps;
    video.quality = settings.quality;
    video.constantBitrate = settings.constantBitrate;
    video.keyframeSeconds = settings.keyframeSeconds;
    video.captureFps = settings.captureFps;
    video.encodeLimit = settings.encodeLimit;
    recording->video = std::make_unique<Video>(video, *recording->mp4, recording->timeline, ++gSerial);
    std::atomic_store(&gRecording, recording);
    setAudio(recording->audio);
    RECORDER_LOG(ANDROID_LOG_INFO, "Recording %s into %s", settings.session.c_str(), recording->folder.c_str());
}

// Stops the recording if it reached a limit, filled the disk or lost its encoder.
void checkLimits(const std::shared_ptr<Recording>& recording) {
    const char* reason = nullptr;
    const Settings& settings = recording->settings;
    if (recording->video->failed() || recording->mp4->failed())
        reason = "error";
    else if (settings.limitMb > 0 && recording->mp4->bytes() >= uint64_t(settings.limitMb) * 1024 * 1024)
        reason = "size";
    else if (settings.limitMinutes > 0 && recording->mp4->videoUs() >= int64_t(settings.limitMinutes) * 60000000LL)
        reason = "time";
    else {
        const int64_t now = clockNs(CLOCK_MONOTONIC);
        if (now >= recording->nextSpaceCheckNs.load(std::memory_order_relaxed)) {
            recording->nextSpaceCheckNs.store(now + 2000000000LL, std::memory_order_relaxed);
            struct statvfs space{};
            if (statvfs(recording->folder.c_str(), &space) == 0 &&
                uint64_t(space.f_bavail) * uint64_t(space.f_frsize) < kLeastFreeBytes)
                reason = "space";
        }
    }
    if (!reason) return;
    std::lock_guard<std::mutex> lock(gLock);
    if (std::atomic_load(&gRecording) == recording) stopLocked(reason);
}

}  // namespace

Settings settings() {
    std::lock_guard<std::mutex> lock(gLock);
    return gSettings;
}

bool wanted() { return gWanted.load(std::memory_order_relaxed); }

bool recording() { return std::atomic_load(&gRecording) != nullptr; }

void configure(const Settings& read) {
    std::lock_guard<std::mutex> lock(gLock);
    Settings settings = read;
    if (!settings.hasSession) settings.session = gSettings.session;
    settings.hasSession = true;
    if (settings == gSettings) return;
    gSettings = settings;
    const bool engineRecords = settings.enabled && !settings.screen;
    gWanted.store(engineRecords, std::memory_order_relaxed);
    // In place before the game opens its sound, so its streams are seen from the start.
    if (engineRecords && settings.internalAudio) installAudioTaps();
    std::shared_ptr<Recording> running = std::atomic_load(&gRecording);
    if (running && running->id != settings.session) stopLocked("stopped");
    if (running && running->id == settings.session) {
        running->timeline->setPaused(settings.paused, clockNs(CLOCK_MONOTONIC));
        if (running->audio) running->audio->setMuted(settings.muteGame);
    }
    if (settings.session.empty() || gSeen.count(settings.session)) return;
    if (!fresh(settings.session)) {
        gSeen.insert(settings.session);
        RECORDER_LOG(ANDROID_LOG_INFO, "Recording %s is not recent: not started", settings.session.c_str());
        return;
    }
    // Settings can arrive before the folder is known (the profile is read before its path is
    // set), so the session is only spent once the recorder is on and has a folder to write to.
    if (!engineRecords || settings.folder.empty()) return;
    gSeen.insert(settings.session);
    startLocked(settings);
}

void captureGles(EGLDisplay display, EGLSurface surface, EGLContext context, int width, int height, int64_t dueNs) {
    std::shared_ptr<Recording> recording = std::atomic_load(&gRecording);
    if (!recording) {
        // An ended recording's copies in this context go with its next frame.
        if (gCopiesLeft.load(std::memory_order_relaxed)) {
            releaseCopies(context);
            gCopiesLeft = false;
        }
        return;
    }
    recording->video->capture(display, surface, context, width, height, dueNs);
    checkLimits(recording);
}

void releaseGles(EGLContext context) { releaseCopies(context); }

}  // namespace robian::recorder
