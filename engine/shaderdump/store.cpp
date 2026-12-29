#include "store.h"
#include "../shader_hash.h"
#include <android/log.h>
#include <fcntl.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cerrno>
#include <chrono>
#include <cinttypes>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace robian::shader_dump {
namespace {
using Clock = std::chrono::steady_clock;

struct Names {
    const char *api, *kind;  // the folders of a kind, and its columns in the index
};
constexpr Names kNames[kKinds] = {
    {"gles", "source"},          {"gles", "shader_binary"},     {"gles", "program_binary"},   {"vulkan", "spirv"},
    {"vulkan", "shader_object"}, {"vulkan", "pipeline_binary"}, {"vulkan", "pipeline_cache"},
};
const Names& names(Kind kind) { return kNames[int(kind)]; }

// A full disk fails every item: the summary counts them all, the log names the first ones.
constexpr uint64_t kLoggedFailures = 10;

std::string hex(uint64_t hash) {
    char text[17];
    std::snprintf(text, sizeof(text), "%016" PRIx64, hash);
    return text;
}
const char* column(const std::string& text) { return text.empty() ? "-" : text.c_str(); }

bool makeFolder(const std::string& path) { return mkdir(path.c_str(), 0775) == 0 || errno == EEXIST; }
bool makeFolders(const std::string& path) {
    for (size_t slash = path.find('/', 1); slash != std::string::npos; slash = path.find('/', slash + 1))
        makeFolder(path.substr(0, slash));  // one above may exist and not be ours; the last one decides
    return makeFolder(path);
}
bool writeAll(int file, const void* data, size_t size) {
    const char* bytes = static_cast<const char*>(data);
    while (size) {
        const ssize_t written = write(file, bytes, size);
        if (written < 0 && errno == EINTR) continue;
        if (written <= 0) return false;
        bytes += written;
        size -= size_t(written);
    }
    return true;
}
}  // namespace

Store::Store(const Options& options) : options_(options), folder_(options.root + "/" + options.package) {
    log(ANDROID_LOG_INFO, "on: %s, a queue of %zu bytes", folder_.c_str(), options_.queueBytes);
}

Store::~Store() {
    bool started;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        stopping_ = true;
        started = started_;
    }
    ready_.notify_all();
    if (started) pthread_join(thread_, nullptr);
    if (index_ >= 0) close(index_);
}

void Store::log(int priority, const char* format, ...) {
    char line[1024];
    va_list args;
    va_start(args, format);
    std::vsnprintf(line, sizeof(line), format, args);
    va_end(args);
    __android_log_print(priority, "ShaderDump", "%s", line);
    if (options_.sink) options_.sink(line);
}

uint64_t Store::add(Kind kind, const void* data, size_t size, const std::string& ending, const std::string& stage,
                    const std::string& extra) {
    if (!data) return 0;  // the driver's to refuse, whatever the size says
    const uint64_t hash = engine::shaderHash(data, size);
    if (size) enqueue({kind, hash, true, nullptr, size, ending, stage, extra, time(nullptr)}, data);
    return hash;
}

void Store::addUnhashed(Kind kind, const void* data, size_t size, const std::string& ending) {
    if (data && size) enqueue({kind, 0, false, nullptr, size, ending, {}, {}, time(nullptr)}, data);
}

void Store::enqueue(Item item, const void* data) {
    const Key key{item.kind, item.hash};
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!open()) return;
        ++stats_.kinds[int(item.kind)].seen;
        if (item.hashed && taken_.count(key)) return;
        if (item.size > options_.queueBytes - queuedBytes_) {
            ++stats_.dropped;  // not in |taken_|: the game may bring it again
            return;
        }
        if (item.hashed) taken_.insert(key);
        queuedBytes_ += item.size;
    }
    // Copied outside the lock: the writer and the game's other threads go on.
    item.data = std::malloc(item.size);
    if (item.data) std::memcpy(item.data, data, item.size);
    std::lock_guard<std::mutex> lock(mutex_);
    const bool dropped = !item.data;
    if (dropped || !open()) {
        std::free(item.data);
        queuedBytes_ -= item.size;
        if (dropped) ++stats_.dropped;
        if (item.hashed) taken_.erase(key);
        idle_.notify_all();
        return;
    }
    queue_.push_back(std::move(item));
    // Started by the first shader: a process that draws nothing gets no thread and no folder.
    if (!started_) {
        const int error = pthread_create(
            &thread_, nullptr,
            [](void* self) -> void* {
                static_cast<Store*>(self)->run();
                return nullptr;
            },
            this);
        if (error) {
            open_.store(false, std::memory_order_release);
            std::free(queue_.back().data);
            queuedBytes_ -= queue_.back().size;
            queue_.clear();  // it held this one item: every one before it tried to start the thread too
            idle_.notify_all();
            log(ANDROID_LOG_ERROR, "off: no writer thread: %s", std::strerror(error));
            return;
        }
        started_ = true;
    }
    ready_.notify_one();
}

void Store::flush() {
    std::unique_lock<std::mutex> lock(mutex_);
    idle_.wait(lock, [this] { return queuedBytes_ == 0; });
}

Stats Store::stats() {
    std::lock_guard<std::mutex> lock(mutex_);
    Stats stats = stats_;
    stats.identifiers = identifiers_.load(std::memory_order_relaxed);
    stats.unreadable = unreadable_.load(std::memory_order_relaxed);
    return stats;
}

void Store::run() {
    prctl(PR_SET_NAME, "ShaderDump", 0, 0, 0);
    setpriority(PRIO_PROCESS, 0, 10);  // this thread only: behind everything that draws
    if (!prepare()) {
        const int error = errno;
        std::lock_guard<std::mutex> lock(mutex_);
        open_.store(false, std::memory_order_release);
        for (Item& item : queue_) {
            std::free(item.data);
            queuedBytes_ -= item.size;
        }
        queue_.clear();
        idle_.notify_all();
        log(ANDROID_LOG_ERROR, "off: cannot write in %s: %s; no shader of this run is saved", folder_.c_str(),
            std::strerror(error));
        return;
    }
    const auto every = std::chrono::milliseconds(options_.summaryMs);
    auto nextSummary = Clock::now() + every;
    std::unique_lock<std::mutex> lock(mutex_);
    for (;;) {
        ready_.wait_until(lock, nextSummary, [this] { return stopping_ || !queue_.empty(); });
        if (!queue_.empty()) {
            Item item = std::move(queue_.front());
            queue_.pop_front();
            lock.unlock();
            save(item);
            std::free(item.data);
            lock.lock();
            queuedBytes_ -= item.size;
            if (queuedBytes_ == 0) idle_.notify_all();
        } else if (stopping_) {
            return;
        }
        if (Clock::now() >= nextSummary) {
            lock.unlock();
            summary();
            lock.lock();
            nextSummary = Clock::now() + every;
        }
    }
}

bool Store::prepare() {
    if (!makeFolders(folder_)) return false;
    index_ = ::open((folder_ + "/index.tsv").c_str(), O_RDWR | O_CREAT | O_APPEND | O_CLOEXEC, 0664);
    if (index_ < 0) return false;
    readIndex();
    return true;
}

// The items earlier runs listed, so that an item has one line however often the game starts.
void Store::readIndex() {
    std::string text;
    char buffer[16384];
    for (ssize_t n; (n = read(index_, buffer, sizeof(buffer))) > 0 || (n < 0 && errno == EINTR);)
        if (n > 0) text.append(buffer, size_t(n));
    for (size_t start = 0; start < text.size();) {
        size_t end = text.find('\n', start);
        if (end == std::string::npos) end = text.size();
        // time, api, kind, hash, ...
        const std::string line = text.substr(start, end - start);
        start = end + 1;
        char api[16], kind[32];
        uint64_t hash;
        if (std::sscanf(line.c_str(), "%*[^\t]\t%15[^\t]\t%31[^\t]\t%16" SCNx64 "\t", api, kind, &hash) != 3) continue;
        for (int i = 0; i < kKinds; ++i)
            if (!std::strcmp(api, kNames[i].api) && !std::strcmp(kind, kNames[i].kind))
                indexed_.insert({Kind(i), hash});
    }
    // A line cut short when the game was killed: the next one must not continue it.
    if (!text.empty() && text.back() != '\n' && !writeAll(index_, "\n", 1)) failed(folder_ + "/index.tsv", errno);
}

// An item that fails stays in |taken_|: on a full disk every repeat would fail again.
void Store::save(Item& item) {
    const Key key{item.kind, item.hashed ? item.hash : engine::shaderHash(item.data, item.size)};
    if (!item.hashed) {
        item.hash = key.second;
        std::lock_guard<std::mutex> lock(mutex_);
        if (!taken_.insert(key).second) return;
    }
    const Names& name = names(item.kind);
    const std::string folder = folder_ + "/" + name.api + "/" + name.kind;
    const std::string path = folder + "/" + hex(item.hash) + item.ending;
    bool& made = madeFolder_[int(item.kind)];
    if (!made && !(made = makeFolders(folder))) return failed(folder, errno);
    // One of another size is no copy of this: a phone that lost power can leave an empty file.
    struct stat info;
    const bool there = stat(path.c_str(), &info) == 0 && uint64_t(info.st_size) == item.size;
    if (!there && !writeFile(path, item.data, item.size)) return failed(path, errno);
    if (!indexed_.count(key)) {
        if (!appendIndex(item)) return failed(folder_ + "/index.tsv", errno);
        indexed_.insert(key);
    }
    {
        std::lock_guard<std::mutex> lock(mutex_);
        auto& counts = stats_.kinds[int(item.kind)];
        ++(there ? counts.known : counts.saved);
        if (!there) stats_.bytesWritten += item.size;
    }
    log(ANDROID_LOG_INFO, "%s %s %s %zu bytes %s%s", name.api, name.kind, hex(item.hash).c_str(), item.size,
        path.c_str(), there ? " (already saved)" : "");
}

// Under another name until it is whole, so a file with a shader's name is always complete.
bool Store::writeFile(const std::string& path, const void* data, size_t size) {
    const std::string temporary = path + ".tmp";
    const int file = ::open(temporary.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0664);
    if (file < 0) return false;
    bool okay = writeAll(file, data, size);
    int error = errno;
    if (close(file) != 0 && okay) {
        okay = false;
        error = errno;
    }
    if (okay && rename(temporary.c_str(), path.c_str()) == 0) return true;
    if (okay) {
        error = errno;
        // Another process of the game saved the same shader, and renamed the file both wrote.
        if (error == ENOENT && access(path.c_str(), F_OK) == 0) return true;
    }
    unlink(temporary.c_str());
    errno = error;
    return false;
}

bool Store::appendIndex(const Item& item) {
    struct tm utc {};
    gmtime_r(&item.time, &utc);
    char time[32];
    std::strftime(time, sizeof(time), "%Y-%m-%dT%H:%M:%SZ", &utc);
    const Names& name = names(item.kind);
    const std::string line = std::string(time) + "\t" + name.api + "\t" + name.kind + "\t" + hex(item.hash) + "\t" +
                             std::to_string(item.size) + "\t" + column(item.stage) + "\t" + column(item.extra) + "\n";
    // In one write: the game's other processes append to the same file.
    return writeAll(index_, line.data(), line.size());
}

void Store::failed(const std::string& path, int error) {
    uint64_t failures;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        failures = ++stats_.failures;
    }
    if (failures <= kLoggedFailures)
        log(ANDROID_LOG_WARN, "write failed: %s: %s%s", path.c_str(), std::strerror(error),
            failures == kLoggedFailures ? " (later ones are only counted)" : "");
}

void Store::summary() {
    const Stats now = stats();
    std::string text;
    for (int i = 0; i < kKinds; ++i) {
        const auto& kind = now.kinds[i];
        if (!kind.seen) continue;
        char part[128];
        std::snprintf(part, sizeof(part), "%s %s %" PRIu64 " (%" PRIu64 " saved, %" PRIu64 " known), ", kNames[i].api,
                      kNames[i].kind, kind.seen, kind.saved, kind.known);
        text += part;
    }
    log(ANDROID_LOG_INFO,
        "summary: %s%" PRIu64 " bytes written, %" PRIu64 " dropped, %" PRIu64 " write failures, %" PRIu64
        " by identifier only, %" PRIu64 " links without a binary",
        text.c_str(), now.bytesWritten, now.dropped, now.failures, now.identifiers, now.unreadable);
}

}  // namespace robian::shader_dump
