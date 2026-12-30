#include "journal.h"
#include <android/log.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <atomic>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <map>
#include <mutex>
#include <set>

namespace robian::shader_mods::journal {
namespace {
constexpr off_t kStartOver = 1 << 20;  // a longer file is emptied as a game starts
constexpr size_t kMost = 6 << 20;      // one start writes no more
constexpr size_t kSaid = 2000;         // different texts that are said once
constexpr auto kEvery = std::chrono::seconds(5);
constexpr auto kCounts = size_t(Count::kCounts);

std::atomic<int> gFile{-1};
std::atomic<size_t> gWritten{0};
std::atomic<long> gCounts[kCounts];
struct Near {
    int shaders = 0, fits = 0, have = 0, of = 0;
    std::string missing;
};
std::mutex gMutex;  // what follows
std::map<std::string, long> gTallies;
std::map<std::string, Near> gNear;
bool gNearNews = false;
std::set<std::string> gSaid;
std::chrono::steady_clock::time_point gSince;

std::string formatted(const char* format, va_list args) {
    char line[1024];
    std::vsnprintf(line, sizeof(line), format, args);
    return line;
}
void say(const std::string& line) {
    __android_log_print(ANDROID_LOG_INFO, "ShaderMods", "%s", line.c_str());
    write(ANDROID_LOG_INFO, line.c_str());
}
}  // namespace

void open(const std::string& path) {
    if (path.empty() || on()) return;
    for (size_t slash = path.find('/', 1); slash != std::string::npos; slash = path.find('/', slash + 1))
        mkdir(path.substr(0, slash).c_str(), 0700);
    struct stat found = {};
    const bool start = stat(path.c_str(), &found) == 0 && found.st_size > kStartOver;
    const int file = ::open(path.c_str(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC | (start ? O_TRUNC : 0), 0600);
    if (file < 0) {
        __android_log_print(ANDROID_LOG_WARN, "ShaderMods", "the details log cannot be opened: %s", path.c_str());
        return;
    }
    {
        std::lock_guard<std::mutex> lock(gMutex);
        gSince = std::chrono::steady_clock::now();
    }
    gFile.store(file, std::memory_order_release);
}
bool on() { return gFile.load(std::memory_order_acquire) >= 0; }

void write(int priority, const char* text) {
    const int file = gFile.load(std::memory_order_acquire);
    if (file < 0 || gWritten.load(std::memory_order_relaxed) > kMost) return;
    timespec now{};
    clock_gettime(CLOCK_REALTIME, &now);
    tm local{};
    localtime_r(&now.tv_sec, &local);
    char line[1200];
    int length = std::snprintf(line, sizeof(line), "%02d-%02d %02d:%02d:%02d.%03ld %5d %5ld %c %s\n", local.tm_mon + 1,
                               local.tm_mday, local.tm_hour, local.tm_min, local.tm_sec, now.tv_nsec / 1000000,
                               getpid(), syscall(SYS_gettid),
                               priority >= ANDROID_LOG_ERROR  ? 'E'
                               : priority == ANDROID_LOG_WARN ? 'W'
                                                              : 'I',
                               text);
    if (length < 0) return;
    if (length >= int(sizeof(line))) {
        length = sizeof(line) - 1;
        line[length - 1] = '\n';
    }
    if (gWritten.fetch_add(size_t(length), std::memory_order_relaxed) + size_t(length) > kMost) {
        static const char full[] = "the details log is full: nothing more of this start is in it\n";
        ssize_t ignored = ::write(file, full, sizeof(full) - 1);
        (void)ignored;
        return;
    }
    // One call for one line: the game's processes and threads share the file.
    ssize_t ignored = ::write(file, line, size_t(length));
    (void)ignored;
}

void detail(const char* format, ...) {
    if (!on()) return;
    va_list args;
    va_start(args, format);
    const std::string line = formatted(format, args);
    va_end(args);
    say(line);
}
void once(const char* format, ...) {
    if (!on()) return;
    va_list args;
    va_start(args, format);
    const std::string line = formatted(format, args);
    va_end(args);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        if (gSaid.size() >= kSaid || !gSaid.insert(line).second) return;
    }
    say(line);
}

void count(Count what) {
    if (on()) gCounts[size_t(what)].fetch_add(1, std::memory_order_relaxed);
}
void tally(const std::string& what) {
    if (!on()) return;
    std::lock_guard<std::mutex> lock(gMutex);
    ++gTallies[what];
}

void near(const std::string& patch, int have, int of, const std::string& missing, bool fits) {
    if (!on()) return;
    std::lock_guard<std::mutex> lock(gMutex);
    Near& one = gNear[patch];
    ++one.shaders;
    gNearNews = true;
    if (fits) ++one.fits;
    // The nearest of those it does not fit.
    else if (one.of == 0 || have > one.have) {
        one.have = have;
        one.of = of;
        one.missing = missing;
    }
}

bool frame() {
    if (!on()) return false;
    count(Count::Frames);
    {
        std::lock_guard<std::mutex> lock(gMutex);
        if (std::chrono::steady_clock::now() - gSince < kEvery) return false;
    }
    summary();
    return true;
}

void summary() {
    if (!on()) return;
    long counts[kCounts];
    for (size_t i = 0; i < kCounts; ++i) counts[i] = gCounts[i].exchange(0, std::memory_order_relaxed);
    const auto at = [&](Count what) { return counts[size_t(what)]; };
    std::map<std::string, long> tallies;
    std::map<std::string, Near> patches;
    double seconds = 0;
    {
        std::lock_guard<std::mutex> lock(gMutex);
        const auto now = std::chrono::steady_clock::now();
        seconds = std::chrono::duration<double>(now - gSince).count();
        gSince = now;
        tallies.swap(gTallies);
        if (gNearNews) patches = gNear;
        gNearNews = false;
    }
    detail("== the last %.1f s: %ld frames", seconds, at(Count::Frames));
    detail(
        "pictures of the world: %ld taken; left out: %ld of a part of a framebuffer, %ld of a smaller one, "
        "%ld of the interface drawn as the world",
        at(Count::Pictures), at(Count::NotWhole), at(Count::SmallerCamera), at(Count::SmallPicture));
    detail("draws: %ld of the game's, %ld of programs that cast shadows, %ld drawn into the map of the shadows",
           at(Count::Draws), at(Count::CasterDraws), at(Count::Cast));
    if (at(Count::Cast) < at(Count::CasterDraws))
        detail(
            "not cast: %ld no picture, %ld nothing reads the map, %ld no camera yet, %ld no sun, %ld no depth "
            "written, %ld a camera without perspective",
            at(Count::NoPicture), at(Count::NobodyReads), at(Count::NoCamera), at(Count::NoSun), at(Count::NoDepth),
            at(Count::FlatCamera));
    for (const auto& [what, times] : tallies) detail("%s: %ld", what.c_str(), times);
    for (const auto& [name, one] : patches) {
        if (one.fits)
            detail("%s: fits %d of %d shaders of its stage", name.c_str(), one.fits, one.shaders);
        else
            detail("%s: fits none of %d shaders of its stage; the nearest has %d of the %d texts it asks for: %s",
                   name.c_str(), one.shaders, one.have, one.of, one.missing.c_str());
    }
}

}  // namespace robian::shader_mods::journal
