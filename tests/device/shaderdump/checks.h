#pragma once
// Shared by the ShaderDump checks: what a check answers, and reading back what the dump wrote.
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace shaderdump_test {

// "" when right, "skip: <reason>" when this phone cannot run it, otherwise what is wrong.
struct Check {
    const char* name;
    std::function<std::string()> run;
};
std::vector<Check> storeChecks();
std::vector<Check> glesChecks();
std::vector<Check> vulkanChecks();

constexpr const char* kPackage = "com.example.game";
// A new empty folder of this run's own.
std::string newFolder();
// The folder of the dump the GLES and Vulkan checks share (started by main).
const std::string& dumpFolder();

std::string readFile(const std::string& path);  // "" when there is none
bool exists(const std::string& path);
int filesUnder(const std::string& folder, const std::string& ending);

struct Line {  // of index.tsv
    std::string time, api, kind, hash, bytes, stage, extra;
};
std::vector<Line> indexOf(const std::string& folder);
// The line of an item, or null.
const Line* find(const std::vector<Line>& lines, const std::string& kind, const std::string& hash);

// The hash as the file names have it, computed apart from the engine's own function.
std::string hashOf(const std::string& bytes);
// What the dump must hold for one item: its file with these bytes, and one line in the index.
std::string expectItem(const std::string& folder, const std::string& api, const std::string& kind,
                       const std::string& bytes, const std::string& ending, const std::string& stage,
                       const std::string& extra);

// Collects the dump's log lines (Options::sink).
void collect(const char* line);
int logged(const std::string& part);

}  // namespace shaderdump_test
