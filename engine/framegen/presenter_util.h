#pragma once
// Constants and EGL helpers shared by the presenter thread of frame generation (Session, in presenter.cpp and the files
// next to it).
#include "internal.h"
#include "switches.h"
#include "pacing.h"
#include "../scenecapture/scenecapture.h"
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <iterator>
#include <cstring>
#include <poll.h>
#include <string>
#include <pthread.h>
#include <sys/eventfd.h>
#include <sys/resource.h>
#include <unistd.h>

namespace framegen {
namespace presenter_util {
constexpr int32_t kFormatPrivate = 0x22;           // AIMAGE_FORMAT_PRIVATE
constexpr uint64_t kUsageSampled = 1ULL << 8;      // AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE
constexpr uint64_t kUsageColorOutput = 1ULL << 9;  // AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT
// The presenter holds up to kInFlight frames whose rendering may still be
// running on the GPU and takes them in order as each finishes. The reader
// keeps two images, as before: with four, the screen turned green with
// frame generation on (Minecraft through Starling).
constexpr int32_t kReaderImages = 2;
constexpr int32_t kMaxReaderImages = 6;
constexpr size_t kInFlight = 2;
// Above about 250 fps the motion between two game frames is a pixel or two and a
// cross-fade replaces the optical flow, which costs more than such a game frame.
constexpr double kCrossFadePeriodNs = 4e6;
constexpr size_t kMaxImports = 8;
constexpr int64_t kMaxSourcePeriodNs = 250000000LL;
constexpr int64_t kIdleWaitNs = 100000000LL;
constexpr auto kStartWait = std::chrono::seconds(3);
bool hasExtension(const char* list, const char* name);

template <class T>
T proc(const char* name) {
    return reinterpret_cast<T>(eglGetProcAddress(name));
}
}  // namespace presenter_util
using namespace presenter_util;
}  // namespace framegen
