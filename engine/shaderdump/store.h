#pragma once
// Where ShaderDump keeps what it takes: a bounded queue, and one thread that writes the files. The
// render thread hashes and copies the bytes, and never touches a file.
#include "shaderdump.h"
#include <pthread.h>
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <ctime>
#include <deque>
#include <mutex>
#include <set>
#include <string>
#include <utility>

namespace robian::shader_dump {

enum class Kind : int {
    GlesSource,
    GlesShaderBinary,
    GlesProgramBinary,
    Spirv,
    ShaderObject,
    PipelineBinary,
    PipelineCache,
    Count
};
constexpr int kKinds = int(Kind::Count);

struct Stats {
    struct {
        uint64_t seen = 0;   // every time the game brought one, repeats included
        uint64_t saved = 0;  // files written
        uint64_t known = 0;  // already saved by an earlier run
    } kinds[kKinds];
    uint64_t bytesWritten = 0, dropped = 0, failures = 0;
    // Pipelines that name a shader by its identifier alone, and linked programs the driver gave no binary of.
    uint64_t identifiers = 0, unreadable = 0;
};

class Store {
public:
    explicit Store(const Options& options);
    // Writes what is queued first.
    ~Store();
    Store(const Store&) = delete;
    Store& operator=(const Store&) = delete;

    // Takes a copy unless this kind already has the same bytes. Returns their hash. |ending| follows it in
    // the file's name (".vertex.glsl"); |stage| and |extra| are the index's columns, empty for none.
    uint64_t add(Kind kind, const void* data, size_t size, const std::string& ending, const std::string& stage = {},
                 const std::string& extra = {});
    // The same for data too large to hash on the game's thread (pipeline caches): the writer hashes it.
    void addUnhashed(Kind kind, const void* data, size_t size, const std::string& ending);
    void countIdentifier() { identifiers_.fetch_add(1, std::memory_order_relaxed); }
    void countUnreadable() { unreadable_.fetch_add(1, std::memory_order_relaxed); }

    // False once the folder turned out not to be writable: nothing is taken any more.
    bool open() const { return open_.load(std::memory_order_acquire); }
    void flush();
    Stats stats();
    void log(int priority, const char* format, ...) __attribute__((format(printf, 3, 4)));

private:
    struct Item {
        Kind kind;
        uint64_t hash;
        bool hashed;
        void* data;
        size_t size;
        std::string ending, stage, extra;
        time_t time;
    };
    using Key = std::pair<Kind, uint64_t>;

    void enqueue(Item item, const void* data);
    void run();
    bool prepare();
    void readIndex();
    void save(Item& item);
    bool writeFile(const std::string& path, const void* data, size_t size);
    bool appendIndex(const Item& item);
    void failed(const std::string& path, int error);
    void summary();

    const Options options_;
    const std::string folder_;
    std::atomic<bool> open_{true};
    std::atomic<uint64_t> identifiers_{0}, unreadable_{0};

    std::mutex mutex_;  // everything down to |stats_|
    std::condition_variable ready_, idle_;
    std::deque<Item> queue_;
    size_t queuedBytes_ = 0;  // of the items copied, queued and being written
    std::set<Key> taken_;     // queued or saved in this run
    bool started_ = false, stopping_ = false;
    Stats stats_;
    pthread_t thread_{};

    // The writer thread's own.
    int index_ = -1;
    std::set<Key> indexed_;
    bool madeFolder_[kKinds] = {};
};

// The store of the running game; null before start().
Store* store();

}  // namespace robian::shader_dump
