// ShaderMods on the phone's own drivers: a game's shaders go through the wrappers a game gets, and what is
// drawn must be what the mods make of them. No window and no app. Run with tests/device/run.sh --suite=shadermods.
#include "checks.h"
#include "shaderdump/shaderdump.h"
#include "shadermods/shadermods.h"
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <mutex>

namespace shadermods_test {
namespace {
std::mutex gLinesMutex;
std::vector<std::string> gLines;
std::string gRoot;  // of this run, removed at its end

// Started as a game with every kind of mod that is not one, and then with the checks' own.
std::string startAll() {
    namespace mods = robian::shader_mods;
    auto write = [](const std::string& id, const std::string& text) {
        std::ofstream(gRoot + "/plan." + id, std::ios::binary) << text;
    };
    mods::Options options;
    options.files = gRoot + "/plan.";
    options.sink = collect;
    mods::start(options);
    if (mods::active()) return "active without a mod";
    write("broken", "robian-shader-mod 1\nid broken\ngles");
    write("copied", Plan("another").block("gles 1", "void").end());
    write("empty", Plan("empty").end());
    options.mods = "missing;broken;copied;empty;../plan.empty;;UPPER;.dot";
    mods::start(options);
    if (mods::active()) return "active with no mod that changes anything";
    for (const char* line : {"missing is turned on, but", "broken is left out", "copied is left out",
                             "\"../plan.empty\"", "\"UPPER\"", "\".dot\""})
        if (!logged(line)) return std::string("no line with ") + line;
    return "";
}
}  // namespace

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
std::string bytesOf(const std::vector<uint32_t>& code) {
    return {reinterpret_cast<const char*>(code.data()), code.size() * 4};
}
std::string readFile(const std::string& path) {
    std::ifstream file(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(file), std::istreambuf_iterator<char>()};
}
const std::string& dumpFolder() {
    static const std::string folder = gRoot + "/dump";
    return folder;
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
}  // namespace shadermods_test

int main(int argc, char** argv) {
    using namespace shadermods_test;
    std::string only;
    bool list = false;
    for (int i = 1; i < argc; ++i) {
        if (!std::strcmp(argv[i], "--list"))
            list = true;
        else if (!std::strncmp(argv[i], "--only=", 7))
            only = argv[i] + 7;
        else if (!std::strcmp(argv[i], "--help")) {
            std::printf("shadermods_device_test [--list] [--only=part]\n");
            return 0;
        }
        // run.sh's own arguments (--save=) mean nothing here.
    }
    std::vector<Check> checks;
    for (auto* group : {&modChecks, &glesChecks, &vulkanChecks})
        for (Check& check : group())
            if (only.empty() || std::string(check.name).find(only) != std::string::npos) checks.push_back(check);
    if (list) {
        for (const Check& check : checks) std::printf("%s\n", check.name);
        return 0;
    }
    const char* temporary = std::getenv("TMPDIR");
    std::string pattern = std::string(temporary && *temporary ? temporary : "/tmp") + "/shadermods.XXXXXX";
    if (!mkdtemp(&pattern[0])) {
        std::perror(pattern.c_str());
        return 1;
    }
    gRoot = pattern;

    std::string wrong = startAll();
    robian::shader_mods::Options options;
    options.files = gRoot + "/plan.";
    options.values = kStartValues;
    options.sink = collect;
    // Beside the dump: every check writes the details log too, and one reads it.
    options.journal = dumpFolder() + ".log";
    for (const auto& group : {glesMods(), vulkanMods()})
        for (const TestMod& mod : group) {
            std::ofstream(options.files + mod.id, std::ios::binary) << mod.plan;
            options.mods += (options.mods.empty() ? "" : ";") + mod.id;
        }
    robian::shader_mods::start(options);
    if (wrong.empty() && (!robian::shader_mods::active(robian::shader_mods::Api::Gles) ||
                          !robian::shader_mods::active(robian::shader_mods::Api::Vulkan)))
        wrong = "not active with the checks' mods";
    // It must go on seeing the game's own shaders.
    robian::shader_dump::Options dump;
    dump.folder = dumpFolder();
    robian::shader_dump::start(dump);

    int failed = !wrong.empty();
    std::printf("%s start%s%s\n", failed ? "[ FAIL ]" : "[  OK  ]", failed ? ": " : "", wrong.c_str());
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
    if (std::system(("rm -r '" + gRoot + "'").c_str())) std::printf("left over: %s\n", gRoot.c_str());
    std::printf("%d of %zu failed\n", failed, checks.size() + 1);
    return failed ? 1 : 0;
}
