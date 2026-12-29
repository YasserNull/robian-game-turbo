// The queue, the files and the index, with no driver.
#include "checks.h"
#include "shader_hash.h"
#include "shaderdump/store.h"
#include <sys/stat.h>
#include <atomic>
#include <chrono>
#include <fstream>
#include <thread>

namespace shaderdump_test {
namespace {
using namespace robian::shader_dump;

Options optionsIn(const std::string& root) {
    Options options;
    options.root = root + "/shader";  // made by the dump
    options.package = kPackage;
    options.sink = collect;
    return options;
}
std::string folderOf(const std::string& root) { return root + "/shader/" + kPackage; }
uint64_t add(Store& store, Kind kind, const std::string& bytes, const std::string& ending,
             const std::string& stage = {}, const std::string& extra = {}) {
    return store.add(kind, bytes.data(), bytes.size(), ending, stage, extra);
}
std::string number(uint64_t value) { return std::to_string(value); }

// Values from outside: the start alone, and "a" worked out with Python.
std::string hash() {
    using robian::engine::shaderHash;
    if (shaderHash("", 0) != 1469598103934665603ull) return "the hash of nothing changed";
    if (hashOf("a") != "44bd8ad473cd9906" || shaderHash("a", 1) != 0x44bd8ad473cd9906ull) return "the hash of \"a\"";
    const std::string text = "void main() {}";
    if (shaderHash(text.data() + 4, text.size() - 4, shaderHash(text.data(), 4)) !=
        shaderHash(text.data(), text.size()))
        return "in two pieces it is another hash";
    return "";
}

std::string files() {
    const std::string root = newFolder();
    {
        Store store(optionsIn(root));
        if (exists(root + "/shader")) return "a folder before the first shader";
        add(store, Kind::GlesSource, "void main() {}", ".vertex.glsl", "vertex");
        add(store, Kind::GlesProgramBinary, std::string("bin\0ary", 7), ".8740.bin", "", "1,2");
        add(store, Kind::Spirv, "spirv", ".spv", "fragment");
        add(store, Kind::ShaderObject, "object", ".binary.bin", "compute");
        add(store, Kind::PipelineBinary, "pipeline", ".bin", "", "00ff");
        store.addUnhashed(Kind::PipelineCache, "cache", 5, ".bin");
        add(store, Kind::Spirv, "", ".spv");  // nothing to save
    }
    const std::string folder = folderOf(root);
    for (const std::string& answer : {
             expectItem(folder, "gles", "source", "void main() {}", ".vertex.glsl", "vertex", "-"),
             expectItem(folder, "gles", "program_binary", std::string("bin\0ary", 7), ".8740.bin", "-", "1,2"),
             expectItem(folder, "vulkan", "spirv", "spirv", ".spv", "fragment", "-"),
             expectItem(folder, "vulkan", "shader_object", "object", ".binary.bin", "compute", "-"),
             expectItem(folder, "vulkan", "pipeline_binary", "pipeline", ".bin", "-", "00ff"),
             expectItem(folder, "vulkan", "pipeline_cache", "cache", ".bin", "-", "-"),
         })
        if (!answer.empty()) return answer;
    if (indexOf(folder).size() != 6) return number(indexOf(folder).size()) + " lines in the index";
    return filesUnder(folder, ".tmp") ? "a temporary file is left" : "";
}

std::string once() {
    const std::string root = newFolder();
    Store store(optionsIn(root));
    for (int i = 0; i < 5; ++i) {
        add(store, Kind::Spirv, "same", ".spv");
        store.addUnhashed(Kind::PipelineCache, "same", 4, ".bin");  // another kind: a file of its own
    }
    store.flush();
    const Stats stats = store.stats();
    for (const Kind kind : {Kind::Spirv, Kind::PipelineCache}) {
        const auto& counts = stats.kinds[int(kind)];
        if (counts.seen != 5 || counts.saved != 1 || counts.known != 0)
            return "seen " + number(counts.seen) + " saved " + number(counts.saved) + " known " + number(counts.known);
    }
    if (stats.bytesWritten != 8) return number(stats.bytesWritten) + " bytes written";
    return indexOf(folderOf(root)).size() == 2 ? "" : "more than one line for an item";
}

std::string nextRun() {
    const std::string root = newFolder(), folder = folderOf(root);
    {
        Store store(optionsIn(root));
        add(store, Kind::Spirv, "first", ".spv");
        add(store, Kind::Spirv, "lost", ".spv");
    }
    const std::string lost = folder + "/vulkan/spirv/" + hashOf("lost") + ".spv";
    std::remove(lost.c_str());
    // Killed in the middle of a line.
    std::ofstream(folder + "/index.tsv", std::ios::app) << "2026-01-01T00:00:00Z\tvulkan\tspi";
    // And a file that lost its bytes with the phone's power.
    std::ofstream(folder + "/vulkan/spirv/" + hashOf("empty") + ".spv").flush();
    Stats stats;
    {
        Store store(optionsIn(root));
        for (const char* bytes : {"first", "lost", "empty", "second"}) add(store, Kind::Spirv, bytes, ".spv");
        store.flush();
        stats = store.stats();
    }
    const auto& counts = stats.kinds[int(Kind::Spirv)];
    if (counts.known != 1 || counts.saved != 3)
        return "saved " + number(counts.saved) + " known " + number(counts.known);
    for (const char* bytes : {"first", "lost", "empty", "second"}) {
        const std::string answer = expectItem(folder, "vulkan", "spirv", bytes, ".spv", "-", "-");
        if (!answer.empty()) return answer;
    }
    return logged(hashOf("first") + ".spv (already saved)") == 1 ? "" : "the log does not say it was already saved";
}

std::string fullQueue() {
    const std::string root = newFolder();
    Options options = optionsIn(root);
    options.queueBytes = 1000;
    Store store(options);
    const std::string large(1001, 'x');
    add(store, Kind::Spirv, large, ".spv");
    store.addUnhashed(Kind::PipelineCache, large.data(), large.size(), ".bin");
    add(store, Kind::Spirv, large, ".spv");  // dropped, so still wanted
    add(store, Kind::Spirv, std::string(1000, 'x'), ".spv");
    store.flush();
    const Stats stats = store.stats();
    if (stats.dropped != 3 || stats.kinds[int(Kind::Spirv)].saved != 1)
        return number(stats.dropped) + " dropped, " + number(stats.kinds[int(Kind::Spirv)].saved) + " saved";
    return filesUnder(folderOf(root), ".spv") == 1 ? "" : "a dropped item has a file";
}

// Every thread brings the same shaders at once, through a queue too small for them.
std::string manyThreads() {
    const std::string root = newFolder(), folder = folderOf(root);
    Options options = optionsIn(root);
    options.queueBytes = 20000;
    options.sink = nullptr;
    constexpr int kThreads = 8, kItems = 200, kRounds = 5;
    Stats stats;
    {
        Store store(options);
        std::vector<std::thread> threads;
        for (int t = 0; t < kThreads; ++t)
            threads.emplace_back([&store, t] {
                for (int round = 0; round < kRounds; ++round)
                    for (int i = 0; i < kItems; ++i) {
                        const std::string bytes(1000, char('a' + (i + t) % 26));
                        add(store, Kind::Spirv, bytes + number(uint64_t((i + t * 7) % kItems)), ".spv");
                    }
            });
        for (auto& thread : threads) thread.join();
        store.flush();
        stats = store.stats();
    }
    const auto& counts = stats.kinds[int(Kind::Spirv)];
    if (counts.seen != kThreads * kItems * kRounds) return number(counts.seen) + " seen";
    if (stats.failures) return number(stats.failures) + " write failures";
    if (filesUnder(folder, ".tmp")) return "a temporary file is left";
    const auto lines = indexOf(folder);
    if (lines.size() != counts.saved || filesUnder(folder, ".spv") != int(counts.saved))
        return number(lines.size()) + " lines, " + number(uint64_t(filesUnder(folder, ".spv"))) + " files, " +
               number(counts.saved) + " saved";
    for (const Line& line : lines)
        if (hashOf(readFile(folder + "/vulkan/spirv/" + line.hash + ".spv")) != line.hash) return "a file is not whole";
    return "";
}

std::string noFolder() {
    const std::string root = newFolder();
    std::ofstream(root + "/shader") << "in the way";
    Store store(optionsIn(root));
    const int before = logged("off: cannot write in " + folderOf(root));
    for (int i = 0; i < 50; ++i) add(store, Kind::Spirv, "shader " + number(uint64_t(i)), ".spv");
    store.flush();
    if (store.open()) return "still open";
    add(store, Kind::Spirv, "later", ".spv");
    store.flush();
    if (readFile(root + "/shader") != "in the way") return "the file in the way was changed";
    const int lines = logged("off: cannot write in " + folderOf(root)) - before;
    return lines == 1 ? "" : "logged " + std::to_string(lines) + " times";
}

std::string failedWrite() {
    const std::string root = newFolder(), folder = folderOf(root);
    {
        Store store(optionsIn(root));
        add(store, Kind::Spirv, "made", ".spv");
    }
    std::ofstream(folder + "/gles") << "in the way";
    Store store(optionsIn(root));
    for (int i = 0; i < 20; ++i)
        add(store, Kind::GlesSource, "source " + number(uint64_t(i)), ".vertex.glsl", "vertex");
    add(store, Kind::Spirv, "after", ".spv");
    store.flush();
    if (store.stats().failures != 20) return number(store.stats().failures) + " failures";
    if (logged("write failed: " + folder) != 10) return "logged " + std::to_string(logged("write failed: " + folder));
    if (indexOf(folder).size() != 2) return "a failed item is in the index";
    return expectItem(folder, "vulkan", "spirv", "after", ".spv", "-", "-");
}

std::string summary() {
    const std::string root = newFolder();
    Options options = optionsIn(root);
    options.summaryMs = 50;
    Store store(options);
    const std::string bytes = "for the summary";
    for (int i = 0; i < 3; ++i) add(store, Kind::PipelineBinary, bytes, ".bin");
    const std::string wanted =
        "summary: vulkan pipeline_binary 3 (1 saved, 0 known), 15 bytes written, 0 dropped, "
        "0 write failures";
    for (int i = 0; i < 100 && logged(wanted) < 2; ++i) std::this_thread::sleep_for(std::chrono::milliseconds(20));
    if (logged(wanted) < 2) return "no summary";
    return logged("vulkan pipeline_binary " + hashOf(bytes) + " 15 bytes " + folderOf(root)) == 1 ? "" : "no item line";
}
}  // namespace

std::vector<Check> storeChecks() {
    return {{"store.hash", hash},
            {"store.files", files},
            {"store.once", once},
            {"store.next_run", nextRun},
            {"store.full_queue", fullQueue},
            {"store.many_threads", manyThreads},
            {"store.no_folder", noFolder},
            {"store.failed_write", failedWrite},
            {"store.summary", summary}};
}
}  // namespace shaderdump_test
