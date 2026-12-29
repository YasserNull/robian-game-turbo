// ShaderDump on the phone's own drivers: shaders go through the wrappers a game's do, and the
// files must hold exactly what was given and what came back, while every call answers as without
// the dump. No window and no app. Run with tests/device/run.sh --suite=shaderdump.
#include "checks.h"
#include "shaderdump/shaderdump.h"
#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <mutex>
#include <sstream>

namespace shaderdump_test {
namespace {
std::mutex gLinesMutex;
std::vector<std::string> gLines;
std::string gRoot;  // of this run, removed at its end

void removeFolder(const std::string& folder) {
    if (DIR* directory = opendir(folder.c_str())) {
        while (const dirent* entry = readdir(directory)) {
            const std::string name = entry->d_name;
            if (name == "." || name == "..") continue;
            const std::string path = folder + "/" + name;
            struct stat info;
            if (lstat(path.c_str(), &info) == 0 && S_ISDIR(info.st_mode))
                removeFolder(path);
            else
                unlink(path.c_str());
        }
        closedir(directory);
    }
    rmdir(folder.c_str());
}
}  // namespace

std::string newFolder() {
    static int count = 0;
    const std::string folder = gRoot + "/" + std::to_string(count++);
    mkdir(folder.c_str(), 0775);
    return folder;
}
const std::string& dumpFolder() {
    static const std::string folder = gRoot + "/dump/" + kPackage;
    return folder;
}
std::string readFile(const std::string& path) {
    std::ifstream file(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}
bool exists(const std::string& path) { return access(path.c_str(), F_OK) == 0; }
int filesUnder(const std::string& folder, const std::string& ending) {
    int count = 0;
    DIR* directory = opendir(folder.c_str());
    if (!directory) return 0;
    while (const dirent* entry = readdir(directory)) {
        const std::string name = entry->d_name;
        if (name == "." || name == "..") continue;
        struct stat info;
        if (stat((folder + "/" + name).c_str(), &info) == 0 && S_ISDIR(info.st_mode))
            count += filesUnder(folder + "/" + name, ending);
        else
            count += name.size() >= ending.size() && !name.compare(name.size() - ending.size(), ending.size(), ending);
    }
    closedir(directory);
    return count;
}
std::vector<Line> indexOf(const std::string& folder) {
    std::vector<Line> lines;
    std::istringstream text(readFile(folder + "/index.tsv"));
    for (std::string row; std::getline(text, row);) {
        std::istringstream columns(row);
        Line line;
        for (std::string* column : {&line.time, &line.api, &line.kind, &line.hash, &line.bytes, &line.stage})
            std::getline(columns, *column, '\t');
        std::getline(columns, line.extra);
        lines.push_back(line);
    }
    return lines;
}
const Line* find(const std::vector<Line>& lines, const std::string& kind, const std::string& hash) {
    for (const Line& line : lines)
        if (line.kind == kind && line.hash == hash) return &line;
    return nullptr;
}
std::string hashOf(const std::string& bytes) {
    uint64_t hash = 0x14650FB0739D0383ull;
    for (const char c : bytes) {
        hash ^= uint8_t(c);
        hash = (hash << 40) + (hash << 8) + hash * 0xb3;  // times 2^40 + 2^8 + 0xb3
    }
    char text[17];
    std::snprintf(text, sizeof(text), "%016llx", static_cast<unsigned long long>(hash));
    return text;
}
std::string expectItem(const std::string& folder, const std::string& api, const std::string& kind,
                       const std::string& bytes, const std::string& ending, const std::string& stage,
                       const std::string& extra) {
    const std::string hash = hashOf(bytes), path = folder + "/" + api + "/" + kind + "/" + hash + ending;
    if (!exists(path)) return "no file " + path;
    if (readFile(path) != bytes) return "other bytes in " + path;
    int count = 0;
    for (const Line& line : indexOf(folder)) {
        if (line.kind != kind || line.hash != hash) continue;
        ++count;
        if (line.api != api || line.bytes != std::to_string(bytes.size()) || line.stage != stage || line.extra != extra)
            return "index line of " + path + ": " + line.api + " " + line.bytes + " stage " + line.stage + " extra " +
                   line.extra + ", not stage " + stage + " extra " + extra;
        if (line.time.size() != 20 || line.time[10] != 'T' || line.time[19] != 'Z') return "time " + line.time;
    }
    return count == 1 ? "" : std::to_string(count) + " index lines of " + path;
}
void collect(const char* line) {
    std::lock_guard<std::mutex> lock(gLinesMutex);
    gLines.emplace_back(line);
}
int logged(const std::string& part) {
    std::lock_guard<std::mutex> lock(gLinesMutex);
    int count = 0;
    for (const std::string& line : gLines) count += line.find(part) != std::string::npos;
    return count;
}
}  // namespace shaderdump_test

int main(int argc, char** argv) {
    using namespace shaderdump_test;
    std::string only;
    bool list = false, keep = false;
    for (int i = 1; i < argc; ++i) {
        if (!std::strcmp(argv[i], "--list"))
            list = true;
        else if (!std::strncmp(argv[i], "--only=", 7))
            only = argv[i] + 7;
        else if (!std::strcmp(argv[i], "--keep"))
            keep = true;
        else if (!std::strcmp(argv[i], "--help")) {
            std::printf("shaderdump_device_test [--list] [--only=part] [--keep: leave the files]\n");
            return 0;
        }
        // run.sh's own arguments (--save=) mean nothing here.
    }
    std::vector<Check> checks;
    for (auto* group : {&storeChecks, &glesChecks, &vulkanChecks})
        for (Check& check : group())
            if (only.empty() || std::string(check.name).find(only) != std::string::npos) checks.push_back(check);
    if (list) {
        for (const Check& check : checks) std::printf("%s\n", check.name);
        return 0;
    }
    const char* temporary = std::getenv("TMPDIR");
    std::string pattern = std::string(temporary && *temporary ? temporary : "/tmp") + "/shaderdump.XXXXXX";
    if (!mkdtemp(&pattern[0])) {
        std::perror(pattern.c_str());
        return 1;
    }
    gRoot = pattern;

    // A name that is a path must not start it; then the one the driver checks share.
    robian::shader_dump::Options options;
    options.root = gRoot + "/dump";
    options.sink = collect;
    options.package = "../outside";
    robian::shader_dump::start(options);
    const bool startedByPath = robian::shader_dump::active();
    options.package = kPackage;
    robian::shader_dump::start(options);

    int failed = startedByPath || !robian::shader_dump::active();
    if (failed) std::printf("[ FAIL ] start: a package name that is a path, or none started\n");
    for (const Check& check : checks) {
        const std::string answer = check.run();
        const bool skipped = answer.compare(0, 6, "skip: ") == 0;
        std::printf("%s %s%s%s\n",
                    answer.empty() ? "[  OK  ]"
                    : skipped      ? "[ SKIP ]"
                                   : "[ FAIL ]",
                    check.name, answer.empty() ? "" : ": ", skipped ? answer.c_str() + 6 : answer.c_str());
        std::fflush(stdout);
        failed += !answer.empty() && !skipped;
    }
    robian::shader_dump::flush();
    if (keep)
        std::printf("files kept in %s\n", gRoot.c_str());
    else
        removeFolder(gRoot);
    std::printf("%d of %zu failed\n", failed, checks.size());
    return failed ? 1 : 0;
}
