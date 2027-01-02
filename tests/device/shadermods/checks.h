#pragma once
// Shared by the ShaderMods checks: what a check answers, and writing the files the app makes of a mod.
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace shadermods_test {

// "" when right, "skip: <reason>" when this phone cannot run it, otherwise what is wrong.
struct Check {
    const char* name;
    std::function<std::string()> run;
};
std::vector<Check> modChecks();
std::vector<Check> glesChecks();
std::vector<Check> vulkanChecks();

// A mod's file, line by line as core/shaders/ShaderPlan.kt writes it.
class Plan {
public:
    explicit Plan(const std::string& id) : text_("robian-shader-mod 1\nid " + id + "\n") {}
    Plan& line(const std::string& text) {
        text_ += text + "\n";
        return *this;
    }
    // A line that ends in the size of |bytes|, and the bytes.
    Plan& block(const std::string& head, const std::string& bytes) {
        text_ += head + " " + std::to_string(bytes.size()) + "\n" + bytes + "\n";
        return *this;
    }
    Plan& patch(const std::string& stage, const std::vector<std::string>& contains,
                const std::vector<std::string>& findAndWith) {
        line("patch " + stage + " " + std::to_string(contains.size()) + " " + std::to_string(findAndWith.size() / 2));
        for (const auto* list : {&contains, &findAndWith})
            for (const std::string& text : *list) block("text", text);
        return *this;
    }
    std::string end() const { return text_ + "end\n"; }

private:
    std::string text_;
};

// The driver checks' mods. The engine reads them once, as a game starts, so main writes them all first.
struct TestMod {
    std::string id, plan;
};
std::vector<TestMod> glesMods();
std::vector<TestMod> vulkanMods();
// The values their settings start with (VIRTUAL_SHADER_VALUES).
extern const char kStartValues[];

// The hash a game's shader has in a file's name, computed apart from the engine's own function.
std::string hashOf(const std::string& bytes);
std::string bytesOf(const std::vector<uint32_t>& code);
std::string readFile(const std::string& path);  // "" when there is none
// The folder ShaderDump writes to meanwhile.
const std::string& dumpFolder();

// Collects the log lines (Options::sink).
void collect(const char* line);
int logged(const std::string& part);

}  // namespace shadermods_test
