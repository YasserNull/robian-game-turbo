// The NDK media and hardware buffer functions the recorder uses, looked up at
// run time: the engine links none of their libraries (the module's companion
// loads the same library without them), and they are newer than the oldest
// Android the engine is built for. The types have the NDK's layouts.
#pragma once
#include <cstddef>
#include <cstdint>
#include <sys/types.h>

namespace robian::recorder {

struct MediaCodec;  // AMediaCodec
struct Format;  // AMediaFormat
struct Muxer;   // AMediaMuxer
struct Buffer;  // AHardwareBuffer
struct Window;  // ANativeWindow

// AMediaCodecBufferInfo.
struct BufferInfo {
    int32_t offset;
    int32_t size;
    int64_t presentationTimeUs;
    uint32_t flags;
};

// AHardwareBuffer_Desc.
struct BufferDesc {
    uint32_t width, height, layers, format;
    uint64_t usage;
    uint32_t stride, rfu0;
    uint64_t rfu1;
};

constexpr uint32_t kBufferRgba8 = 1;            // AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM
constexpr uint64_t kUsageSampled = 1ULL << 8;   // AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE
constexpr uint64_t kUsageColorOutput = 1ULL << 9;  // AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT

constexpr uint32_t kConfigureEncode = 1;      // AMEDIACODEC_CONFIGURE_FLAG_ENCODE
constexpr ssize_t kTryAgainLater = -1;        // AMEDIACODEC_INFO_TRY_AGAIN_LATER
constexpr ssize_t kFormatChanged = -2;        // AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED
constexpr ssize_t kBuffersChanged = -3;       // AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED
constexpr uint32_t kFlagKeyFrame = 1;         // AMEDIACODEC_BUFFER_FLAG_KEY_FRAME
constexpr uint32_t kFlagCodecConfig = 2;      // AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG
constexpr uint32_t kFlagEndOfStream = 4;      // AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM
constexpr int kMuxerMp4 = 0;                  // AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4
constexpr int32_t kColorFormatSurface = 0x7F000789;  // COLOR_FormatSurface
constexpr int32_t kColorFormatPcm16 = 2;      // kAudioEncodingPcm16bit

struct Media {
    bool ok = false;      // video: codec, muxer and buffers
    MediaCodec* (*createEncoder)(const char* mime) = nullptr;
    int (*configure)(MediaCodec*, const Format*, Window* surface, void* crypto, uint32_t flags) = nullptr;
    int (*createInputSurface)(MediaCodec*, Window** surface) = nullptr;
    int (*start)(MediaCodec*) = nullptr;
    int (*stop)(MediaCodec*) = nullptr;
    int (*destroy)(MediaCodec*) = nullptr;
    ssize_t (*dequeueInput)(MediaCodec*, int64_t timeoutUs) = nullptr;
    uint8_t* (*inputBuffer)(MediaCodec*, size_t index, size_t* size) = nullptr;
    int (*queueInput)(MediaCodec*, size_t index, long offset, size_t size, uint64_t timeUs, uint32_t flags) = nullptr;
    ssize_t (*dequeueOutput)(MediaCodec*, BufferInfo* info, int64_t timeoutUs) = nullptr;
    uint8_t* (*outputBuffer)(MediaCodec*, size_t index, size_t* size) = nullptr;
    int (*releaseOutput)(MediaCodec*, size_t index, bool render) = nullptr;
    Format* (*outputFormat)(MediaCodec*) = nullptr;
    int (*endOfInput)(MediaCodec*) = nullptr;
    Format* (*newFormat)() = nullptr;
    int (*deleteFormat)(Format*) = nullptr;
    void (*setInt32)(Format*, const char* name, int32_t value) = nullptr;
    void (*setFloat)(Format*, const char* name, float value) = nullptr;
    void (*setString)(Format*, const char* name, const char* value) = nullptr;
    Muxer* (*newMuxer)(int fd, int format) = nullptr;
    int (*deleteMuxer)(Muxer*) = nullptr;
    ssize_t (*addTrack)(Muxer*, const Format*) = nullptr;
    int (*startMuxer)(Muxer*) = nullptr;
    int (*stopMuxer)(Muxer*) = nullptr;
    int (*writeSample)(Muxer*, size_t track, const uint8_t* data, const BufferInfo* info) = nullptr;
    int (*allocate)(const BufferDesc*, Buffer**) = nullptr;
    void (*release)(Buffer*) = nullptr;
    void (*releaseWindow)(Window*) = nullptr;
};

// Looked up once; |ok| is false before Android 8.0.
const Media& media();

}  // namespace robian::recorder
