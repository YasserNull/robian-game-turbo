// The game's own sound for the recording (audio.h).
#include "audio.h"
#include "timeline.h"
#include "../hook.h"
#include <android/log.h>
#include <dlfcn.h>
#include <sys/mman.h>
#include <unistd.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <set>
#include <time.h>

#define AUDIO_LOG(level, ...) __android_log_print(level, "Recorder", __VA_ARGS__)

namespace robian::recorder {
namespace {

int64_t monotonicNs() {
    timespec time{};
    clock_gettime(CLOCK_MONOTONIC, &time);
    return int64_t(time.tv_sec) * 1000000000LL + time.tv_nsec;
}

std::shared_ptr<Audio> gAudio;  // std::atomic_load/store

void tap(const void* stream, const void* data, int frames, const StreamFormat& format) {
    if (!data || frames <= 0) return;
    if (std::shared_ptr<Audio> audio = std::atomic_load(&gAudio)) audio->add(stream, data, frames, format);
}

float sample(const uint8_t* at, SampleType type) {
    switch (type) {
        case SampleU8: return (float(*at) - 128.f) / 128.f;
        case SampleI16: {
            int16_t value;
            std::memcpy(&value, at, 2);
            return float(value) / 32768.f;
        }
        case SampleI24: {
            const int32_t value = int32_t(uint32_t(at[0]) << 8 | uint32_t(at[1]) << 16 | uint32_t(at[2]) << 24) >> 8;
            return float(value) / 8388608.f;
        }
        case SampleI32: {
            int32_t value;
            std::memcpy(&value, at, 4);
            return float(double(value) / 2147483648.0);
        }
        case SampleFloat: {
            float value;
            std::memcpy(&value, at, 4);
            return std::isfinite(value) ? value : 0.f;
        }
    }
    return 0.f;
}

int bytesOf(SampleType type) {
    switch (type) {
        case SampleU8: return 1;
        case SampleI16: return 2;
        case SampleI24: return 3;
        default: return 4;
    }
}

// ---- AAudio ----------------------------------------------------------------

using AAudioCallback = int32_t (*)(void* stream, void* user, void* data, int32_t frames);
struct AAudioApi {
    int32_t (*format)(void*) = nullptr;
    int32_t (*channels)(void*) = nullptr;
    int32_t (*rate)(void*) = nullptr;
    int32_t (*direction)(void*) = nullptr;
};
AAudioApi gAAudio;
void (*gSetCallback)(void*, AAudioCallback, void*) = nullptr;
int32_t (*gWrite)(void*, const void*, int32_t, int64_t) = nullptr;
int32_t (*gClose)(void*) = nullptr;

bool aaudioFormat(void* stream, StreamFormat& format) {
    if (!gAAudio.format || !gAAudio.channels || !gAAudio.rate) return false;
    if (gAAudio.direction && gAAudio.direction(stream) != 0) return false;  // an input stream
    switch (gAAudio.format(stream)) {
        case 1: format.type = SampleI16; break;
        case 2: format.type = SampleFloat; break;
        case 3: format.type = SampleI24; break;
        case 4: format.type = SampleI32; break;
        default: return false;
    }
    format.channels = gAAudio.channels(stream);
    format.rate = gAAudio.rate(stream);
    return format.channels > 0 && format.rate > 0;
}

// What the game's own callback and its data were, for the one put in its place.
struct Callback {
    AAudioCallback callback;
    void* user;
};

int32_t calledBack(void* stream, void* user, void* data, int32_t frames) {
    const Callback* original = static_cast<const Callback*>(user);
    const int32_t result = original->callback(stream, original->user, data, frames);
    if (result == 0 && std::atomic_load(&gAudio)) {  // AAUDIO_CALLBACK_RESULT_CONTINUE
        StreamFormat format;
        if (aaudioFormat(stream, format)) tap(stream, data, frames, format);
    }
    return result;
}

void setCallback(void* builder, AAudioCallback callback, void* user) {
    if (!callback) return gSetCallback(builder, callback, user);
    // Kept for the stream's life; a builder's callbacks are few.
    auto* wrapped = new Callback{callback, user};
    gSetCallback(builder, calledBack, wrapped);
}

int32_t wrote(void* stream, const void* buffer, int32_t frames, int64_t timeoutNs) {
    const int32_t written = gWrite(stream, buffer, frames, timeoutNs);
    if (written > 0 && std::atomic_load(&gAudio)) {
        StreamFormat format;
        if (aaudioFormat(stream, format)) tap(stream, buffer, written, format);
    }
    return written;
}

int32_t closed(void* stream) {
    // Its address may be reused by the next stream.
    if (std::shared_ptr<Audio> audio = std::atomic_load(&gAudio)) audio->add(stream, nullptr, 0, StreamFormat{});
    return gClose(stream);
}

void installAAudio() {
    void* library = dlopen("libaaudio.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return;
    gAAudio.format = reinterpret_cast<int32_t (*)(void*)>(dlsym(library, "AAudioStream_getFormat"));
    gAAudio.channels = reinterpret_cast<int32_t (*)(void*)>(dlsym(library, "AAudioStream_getChannelCount"));
    if (!gAAudio.channels)
        gAAudio.channels = reinterpret_cast<int32_t (*)(void*)>(dlsym(library, "AAudioStream_getSamplesPerFrame"));
    gAAudio.rate = reinterpret_cast<int32_t (*)(void*)>(dlsym(library, "AAudioStream_getSampleRate"));
    gAAudio.direction = reinterpret_cast<int32_t (*)(void*)>(dlsym(library, "AAudioStream_getDirection"));
    struct Hook {
        const char* name;
        void* replacement;
        void** original;
    } hooks[] = {
        {"AAudioStreamBuilder_setDataCallback", reinterpret_cast<void*>(setCallback), reinterpret_cast<void**>(&gSetCallback)},
        {"AAudioStream_write", reinterpret_cast<void*>(wrote), reinterpret_cast<void**>(&gWrite)},
        {"AAudioStream_close", reinterpret_cast<void*>(closed), reinterpret_cast<void**>(&gClose)},
    };
    for (const Hook& hook : hooks) {
        void* target = dlsym(library, hook.name);
        if (target && robian::engine::hookFunction(target, hook.replacement, hook.original, "recorder") != 0)
            AUDIO_LOG(ANDROID_LOG_WARN, "Cannot take the sound of %s", hook.name);
    }
}

// ---- OpenSL ES -------------------------------------------------------------
// The interfaces are tables of functions shared by every object of a kind:
// the engine's, every object's and every buffer queue's. Their entries are
// replaced in place, so objects made before work too.

using SLuint32 = uint32_t;
using SLresult = uint32_t;
struct SLInterfaceID_ {
    uint32_t timeLow;
    uint16_t timeMid, timeHiAndVersion, clockSeq;
    uint8_t node[6];
};
using SLInterfaceID = const SLInterfaceID_*;
using Itf = const void* const*;  // a pointer to an object's pointer to its table

struct DataSource {
    void* locator;
    void* format;
};
constexpr SLuint32 kLocatorBufferQueue = 0x6, kLocatorAndroidBufferQueue = 0x800007BD;
constexpr SLuint32 kFormatPcm = 0x2, kFormatPcmEx = 0x4;
constexpr SLuint32 kRepresentationFloat = 3;

// SLObjectItf_ entries.
constexpr int kObjectGetInterface = 3, kObjectDestroy = 6;
// SLEngineItf_ entries.
constexpr int kEngineCreateAudioPlayer = 2;
// SLBufferQueueItf_ and SLAndroidSimpleBufferQueueItf_.
constexpr int kQueueEnqueue = 0;

using CreateEngine = SLresult (*)(Itf*, SLuint32, const void*, SLuint32, const SLInterfaceID*, const uint32_t*);
using GetInterface = SLresult (*)(Itf, SLInterfaceID, void*);
using Destroy = void (*)(Itf);
using CreateAudioPlayer = SLresult (*)(Itf, Itf*, DataSource*, DataSource*, SLuint32, const SLInterfaceID*, const uint32_t*);
using Enqueue = SLresult (*)(Itf, const void*, SLuint32);

CreateEngine gCreateEngine = nullptr;
GetInterface gGetInterface = nullptr;
Destroy gDestroy = nullptr;
CreateAudioPlayer gCreatePlayer = nullptr;
Enqueue gEnqueue = nullptr;
SLInterfaceID gEngineId = nullptr, gQueueId = nullptr, gAndroidQueueId = nullptr;

std::mutex gSlLock;
std::map<Itf, StreamFormat> gPlayers;  // players fed by a queue, and their format; under gSlLock
std::map<Itf, Itf> gQueues;            // a queue and its player; under gSlLock
std::set<const void*> gPatched;        // tables already changed; under gSlLock

bool sameId(SLInterfaceID a, SLInterfaceID b) { return a && b && std::memcmp(a, b, sizeof(SLInterfaceID_)) == 0; }

// Replaces entry |index| of the table |table| with |replacement|; the first
// replaced function of each kind is kept in |original|. The page stays
// writable: it may share its protection with data the library writes.
template <class Fn>
void patch(const void* table, int index, Fn replacement, Fn& original) {
    void** entries = const_cast<void**>(static_cast<void* const*>(table));
    if (reinterpret_cast<void*>(replacement) == entries[index]) return;
    const long page = sysconf(_SC_PAGESIZE);
    const uintptr_t start = reinterpret_cast<uintptr_t>(&entries[index]) & ~uintptr_t(page - 1);
    if (mprotect(reinterpret_cast<void*>(start), size_t(page), PROT_READ | PROT_WRITE) != 0) {
        AUDIO_LOG(ANDROID_LOG_WARN, "Cannot change an OpenSL ES table");
        return;
    }
    if (!original) original = reinterpret_cast<Fn>(entries[index]);
    entries[index] = reinterpret_cast<void*>(replacement);
}

SLresult enqueued(Itf queue, const void* buffer, SLuint32 size) {
    if (std::atomic_load(&gAudio)) {
        StreamFormat format;
        bool known = false;
        {
            std::lock_guard<std::mutex> lock(gSlLock);
            auto found = gQueues.find(queue);
            if (found != gQueues.end()) {
                auto player = gPlayers.find(found->second);
                if (player != gPlayers.end()) {
                    format = player->second;
                    known = true;
                }
            }
        }
        if (known) {
            const int frame = bytesOf(format.type) * format.channels;
            if (frame > 0) tap(queue, buffer, int(size / SLuint32(frame)), format);
        }
    }
    return gEnqueue(queue, buffer, size);
}

SLresult createdPlayer(Itf engine, Itf* player, DataSource* source, DataSource* sink, SLuint32 count,
                       const SLInterfaceID* ids, const uint32_t* required) {
    const SLresult result = gCreatePlayer(engine, player, source, sink, count, ids, required);
    if (result != 0 || !player || !*player || !source || !source->locator || !source->format) return result;
    const SLuint32 locator = *static_cast<const SLuint32*>(source->locator);
    if (locator != kLocatorBufferQueue && locator != kLocatorAndroidBufferQueue) return result;
    // SLDataFormat_PCM, and SLAndroidDataFormat_PCM_EX with its representation after it.
    const SLuint32* pcm = static_cast<const SLuint32*>(source->format);
    if (pcm[0] != kFormatPcm && pcm[0] != kFormatPcmEx) return result;
    StreamFormat format;
    format.channels = int(pcm[1]);
    format.rate = int(pcm[2] / 1000);  // milliHertz
    const SLuint32 container = pcm[4] ? pcm[4] : pcm[3];
    const SLuint32 representation = pcm[0] == kFormatPcmEx ? pcm[7] : 0;
    if (representation == kRepresentationFloat && container == 32)
        format.type = SampleFloat;
    else if (container == 8)
        format.type = SampleU8;  // OpenSL ES 8-bit PCM is unsigned
    else if (container == 16)
        format.type = SampleI16;
    else if (container == 24)
        format.type = SampleI24;
    else if (container == 32)
        format.type = SampleI32;
    else
        return result;
    if (format.channels <= 0 || format.rate <= 0) return result;
    std::lock_guard<std::mutex> lock(gSlLock);
    gPlayers[*player] = format;
    return result;
}

SLresult gotInterface(Itf object, SLInterfaceID id, void* out) {
    const SLresult result = gGetInterface(object, id, out);
    if (result != 0 || !out) return result;
    Itf itf = *static_cast<Itf*>(out);
    if (!itf) return result;
    if (sameId(id, gEngineId)) {
        std::lock_guard<std::mutex> lock(gSlLock);
        if (gPatched.insert(*itf).second) patch(*itf, kEngineCreateAudioPlayer, &createdPlayer, gCreatePlayer);
    } else if (sameId(id, gQueueId) || sameId(id, gAndroidQueueId)) {
        std::lock_guard<std::mutex> lock(gSlLock);
        if (gPlayers.count(object)) gQueues[itf] = object;
        if (gPatched.insert(*itf).second) patch(*itf, kQueueEnqueue, &enqueued, gEnqueue);
    }
    return result;
}

void destroyed(Itf object) {
    {
        std::lock_guard<std::mutex> lock(gSlLock);
        if (gPlayers.erase(object)) {
            for (auto at = gQueues.begin(); at != gQueues.end();) at = at->second == object ? gQueues.erase(at) : std::next(at);
        }
    }
    gDestroy(object);
}

SLresult createdEngine(Itf* engine, SLuint32 options, const void* optionList, SLuint32 count, const SLInterfaceID* ids,
                       const uint32_t* required) {
    const SLresult result = gCreateEngine(engine, options, optionList, count, ids, required);
    if (result == 0 && engine && *engine) {
        std::lock_guard<std::mutex> lock(gSlLock);
        if (gPatched.insert(**engine).second) {
            patch(**engine, kObjectGetInterface, &gotInterface, gGetInterface);
            patch(**engine, kObjectDestroy, &destroyed, gDestroy);
        }
    }
    return result;
}

void installOpenSl() {
    void* library = dlopen("libOpenSLES.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return;
    auto id = [&](const char* name) {
        auto* variable = static_cast<const SLInterfaceID*>(dlsym(library, name));
        return variable ? *variable : nullptr;
    };
    gEngineId = id("SL_IID_ENGINE");
    gQueueId = id("SL_IID_BUFFERQUEUE");
    gAndroidQueueId = id("SL_IID_ANDROIDSIMPLEBUFFERQUEUE");
    void* target = dlsym(library, "slCreateEngine");
    if (!target || !gEngineId) return;
    if (robian::engine::hookFunction(target, reinterpret_cast<void*>(createdEngine),
                                     reinterpret_cast<void**>(&gCreateEngine), "recorder") != 0)
        AUDIO_LOG(ANDROID_LOG_WARN, "Cannot take the sound of OpenSL ES");
}

}  // namespace

// ---- The mix and its encoder -----------------------------------------------

Audio::Audio(Mp4& mp4, std::shared_ptr<const Timeline> timeline) : mp4_(mp4), timeline_(std::move(timeline)), ring_(size_t(kRing) * 2, 0.f) {}

Audio::~Audio() { finish(); }

bool Audio::start() {
    const Media& m = media();
    codec_ = m.createEncoder("audio/mp4a-latm");
    if (!codec_) return false;
    Format* format = m.newFormat();
    m.setString(format, "mime", "audio/mp4a-latm");
    m.setInt32(format, "sample-rate", kRate);
    m.setInt32(format, "channel-count", 2);
    m.setInt32(format, "aac-profile", 2);  // AAC LC
    m.setInt32(format, "bitrate", 256000);
    m.setInt32(format, "max-input-size", kChunk * 2 * 2 * 4);
    const bool started = m.configure(codec_, format, nullptr, nullptr, kConfigureEncode) == 0 && m.start(codec_) == 0;
    m.deleteFormat(format);
    if (!started) {
        m.destroy(codec_);
        codec_ = nullptr;
        AUDIO_LOG(ANDROID_LOG_WARN, "The AAC encoder did not start: the recording has no sound");
        return false;
    }
    thread_ = std::thread(&Audio::loop, this);
    return true;
}

void Audio::add(const void* stream, const void* data, int frames, const StreamFormat& format) {
    std::lock_guard<std::mutex> lock(lock_);
    if (!data) {
        streams_.erase(stream);
        return;
    }
    if (ended_.load(std::memory_order_relaxed) || format.rate <= 0 || format.channels <= 0) return;
    const int64_t now = monotonicNs();
    // Muted or paused: nothing is mixed, and the stream is placed anew when it is taken again.
    if (muted_.load(std::memory_order_relaxed) || timeline_->pausedAt(now)) {
        streams_.erase(stream);
        return;
    }
    Position& at = streams_[stream];
    // Placed when it is handed over: Android plays it a little later, the same
    // for every stream. A stream that paused or drifted starts again from now.
    const int64_t nowFrame = timeline_->at(now) * kRate / 1000000000LL;
    if (at.next < 0 || std::llabs(at.next - nowFrame) > kRate / 5) {
        at.next = std::max<int64_t>(nowFrame, base_);
        at.phase = 0.0;
        at.last[0] = at.last[1] = 0.f;
    }
    at.lastNs = now;
    const int bytes = bytesOf(format.type);
    const auto* samples = static_cast<const uint8_t*>(data);
    const int stride = bytes * format.channels;
    auto read = [&](int frame, float out[2]) {
        if (frame < 0) {
            out[0] = at.last[0];
            out[1] = at.last[1];
            return;
        }
        const uint8_t* first = samples + size_t(frame) * size_t(stride);
        out[0] = sample(first, format.type);
        out[1] = format.channels > 1 ? sample(first + bytes, format.type) : out[0];
    };
    // Linear resampling to 48 kHz, carried over between calls.
    const double step = double(format.rate) / kRate;
    double position = at.phase;
    while (position < double(frames - 1)) {
        const int index = int(std::floor(position));
        const float fraction = float(position - index);
        float a[2], b[2];
        read(index, a);
        read(index + 1, b);
        if (at.next >= base_ && at.next < base_ + kRing) {
            float* out = &ring_[size_t(at.next % kRing) * 2];
            out[0] += a[0] + (b[0] - a[0]) * fraction;
            out[1] += a[1] + (b[1] - a[1]) * fraction;
        }
        ++at.next;
        position += step;
    }
    at.phase = position - double(frames);
    read(frames - 1, at.last);
}

bool Audio::encode(int64_t upTo, bool last) {
    const Media& m = media();
    for (;;) {
        int64_t from = 0;
        {
            std::lock_guard<std::mutex> lock(lock_);
            if (base_ + kChunk > upTo && !(last && base_ < upTo)) return true;
            from = base_;
        }
        const ssize_t index = m.dequeueInput(codec_, 10000);
        if (index < 0) return false;  // the encoder is full: its output is drained first
        size_t capacity = 0;
        uint8_t* buffer = m.inputBuffer(codec_, size_t(index), &capacity);
        const int frames = int(std::min<size_t>(kChunk, capacity / 4));
        if (!buffer || frames <= 0) return false;
        auto* pcm = reinterpret_cast<int16_t*>(buffer);
        {
            std::lock_guard<std::mutex> lock(lock_);
            for (int i = 0; i < frames; ++i) {
                float* mixed = &ring_[size_t((from + i) % kRing) * 2];
                for (int c = 0; c < 2; ++c) {
                    pcm[i * 2 + c] = int16_t(std::lround(std::clamp(mixed[c], -1.f, 1.f) * 32767.f));
                    mixed[c] = 0.f;
                }
            }
            base_ = from + frames;
        }
        m.queueInput(codec_, size_t(index), 0, size_t(frames) * 4, uint64_t(from * 1000000LL / kRate), 0);
    }
}

void Audio::drain(int64_t timeoutUs) {
    const Media& m = media();
    for (;;) {
        BufferInfo info{};
        const ssize_t index = m.dequeueOutput(codec_, &info, timeoutUs);
        if (index >= 0) {
            size_t size = 0;
            const uint8_t* data = m.outputBuffer(codec_, size_t(index), &size);
            if (data && info.size > 0 && size_t(info.offset) + size_t(info.size) <= size) mp4_.write(Mp4::Audio, data, info);
            m.releaseOutput(codec_, size_t(index), false);
            if (info.flags & kFlagEndOfStream) {
                ended_ = true;
                return;
            }
        } else if (index == kFormatChanged) {
            mp4_.setFormat(Mp4::Audio, m.outputFormat(codec_));
        } else if (index != kBuffersChanged) {
            return;  // nothing more for now
        }
    }
}

void Audio::loop() {
    while (!stopping_.load()) {
        {
            std::unique_lock<std::mutex> lock(waitLock_);
            wake_.wait_for(lock, std::chrono::milliseconds(10), [&] { return stopping_.load(); });
        }
        const int64_t upTo = (timeline_->at(monotonicNs()) - kLatencyNs) * kRate / 1000000000LL;
        encode(upTo, false);
        drain(0);
    }
    // The rest of the mix, up to now, then the end of the stream.
    const int64_t upTo = timeline_->at(monotonicNs()) * kRate / 1000000000LL;
    for (int tries = 0; tries < 50 && !encode(upTo, true); ++tries) drain(10000);
    const Media& m = media();
    for (int tries = 0; tries < 50; ++tries) {
        const ssize_t index = m.dequeueInput(codec_, 10000);
        if (index >= 0) {
            int64_t at;
            {
                std::lock_guard<std::mutex> lock(lock_);
                at = base_;
            }
            m.queueInput(codec_, size_t(index), 0, 0, uint64_t(at * 1000000LL / kRate), kFlagEndOfStream);
            break;
        }
        drain(10000);
    }
    const int64_t until = monotonicNs() + 2000000000LL;
    while (!ended_.load() && monotonicNs() < until) drain(20000);
    ended_ = true;
}

void Audio::finish() {
    stopping_ = true;
    wake_.notify_all();
    if (thread_.joinable()) thread_.join();
    if (codec_) {
        media().stop(codec_);
        media().destroy(codec_);
        codec_ = nullptr;
    }
}

void setAudio(const std::shared_ptr<Audio>& audio) { std::atomic_store(&gAudio, audio); }

void installAudioTaps() {
    static std::once_flag once;
    std::call_once(once, [] {
        std::thread([] {
            installAAudio();
            installOpenSl();
            AUDIO_LOG(ANDROID_LOG_INFO, "Game sound taps in place");
        }).detach();
    });
}

}  // namespace robian::recorder
