#include "mod.h"
#include <algorithm>
#include <charconv>
#include <cinttypes>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace robian::shader_mods {
namespace {

// Reads the file front to back. After the first thing that is not as expected everything else fails.
class Reader {
public:
    explicit Reader(const std::string& text) : text_(text) {}

    // The words of the next line.
    std::vector<std::string> line() {
        std::vector<std::string> words;
        const size_t end = text_.find('\n', at_);
        if (end == std::string::npos) {
            fail("cut short");
            return words;
        }
        for (size_t from = at_; from < end;) {
            size_t to = text_.find(' ', from);
            if (to == std::string::npos || to > end) to = end;
            if (to > from) words.push_back(text_.substr(from, to - from));
            from = to + 1;
        }
        at_ = end + 1;
        return words;
    }
    // |size| bytes as they are, and the line end after them.
    std::string bytes(const std::string& size) {
        const uint64_t count = number(size, 10);
        if (!error.empty()) return {};
        if (count >= text_.size() - at_ || text_[at_ + size_t(count)] != '\n') {
            fail("cut short");
            return {};
        }
        std::string found = text_.substr(at_, size_t(count));
        at_ += size_t(count) + 1;
        return found;
    }
    uint64_t number(const std::string& word, int base) {
        uint64_t value = 0;
        const auto [end, result] = std::from_chars(word.data(), word.data() + word.size(), value, base);
        if (word.empty() || result != std::errc() || end != word.data() + word.size()) fail("no number: " + word);
        return value;
    }
    void fail(const std::string& what) {
        if (error.empty()) error = what;
    }
    std::string error;

private:
    const std::string& text_;
    size_t at_ = 0;
};

bool readNumber(const std::string& text, double& value) {
    char* end = nullptr;
    value = std::strtod(text.c_str(), &end);
    return end != text.c_str() && *end == 0 && std::isfinite(value);
}

bool readKind(const std::string& name, Setting::Kind& kind) {
    static constexpr std::pair<const char*, Setting::Kind> kKinds[] = {
        {"toggle", Setting::Kind::Toggle}, {"float", Setting::Kind::Float}, {"int", Setting::Kind::Int},
        {"choice", Setting::Kind::Choice}, {"color", Setting::Kind::Color}, {"vector", Setting::Kind::Vector},
        {"flags", Setting::Kind::Flags}};
    for (const auto& [known, value] : kKinds)
        if (name == known) {
            kind = value;
            return true;
        }
    return false;
}

bool readColor(const std::string& value, float out[4]) {
    unsigned color = 0;
    const auto [end, result] = std::from_chars(value.data(), value.data() + value.size(), color, 16);
    if ((value.size() != 6 && value.size() != 8) || result != std::errc() || end != value.data() + value.size())
        return false;
    const int parts = int(value.size() / 2);
    for (int i = 0; i < parts; ++i) out[i] = float((color >> (8 * (parts - 1 - i))) & 255) / 255.f;
    return true;
}

// "0.2, 0.4, 1": one to four numbers, or 0.
int readVector(const std::string& text, float out[4]) {
    int count = 0;
    for (size_t at = 0; at <= text.size();) {
        const size_t end = std::min(text.find(',', at), text.size());
        std::string part = text.substr(at, end - at);
        part.erase(std::remove(part.begin(), part.end(), ' '), part.end());
        double number;
        if (count == 4 || !readNumber(part, number)) return 0;
        out[count++] = float(number);
        at = end + 1;
    }
    return count;
}

// Which of |setting|'s choices the ids in |value| are, a bit for each. "-" for none of them.
bool readFlags(const Setting& setting, const std::string& value, unsigned& bits) {
    bits = 0;
    if (value == "-") return true;
    for (size_t at = 0; at <= value.size();) {
        const size_t end = std::min(value.find(',', at), value.size());
        const size_t count = std::min<size_t>(setting.choices.size(), 24);
        size_t i = 0;
        while (i < count && value.compare(at, end - at, setting.choices[i].first) != 0) ++i;
        if (i == count) return false;
        bits |= 1u << i;
        at = end + 1;
    }
    return true;
}

const std::string* choice(const Setting& setting, const std::string& id) {
    for (const auto& [name, text] : setting.choices)
        if (name == id) return &text;
    return nullptr;
}

bool fits(const Setting& setting, const std::string& value) {
    double number;
    float out[4], usual[4];
    unsigned bits;
    switch (setting.kind) {
        case Setting::Kind::Toggle:
            return value == "true" || value == "false";
        case Setting::Kind::Float:
        case Setting::Kind::Int:
            return readNumber(value, number) && number >= setting.low && number <= setting.high;
        case Setting::Kind::Choice:
            return choice(setting, value) != nullptr;
        case Setting::Kind::Color:
            return value.size() == setting.initial.size() && readColor(value, out);
        case Setting::Kind::Vector: {
            const int count = readVector(value, out);
            for (int i = 0; i < count; ++i)
                if (out[i] < float(setting.low) || out[i] > float(setting.high)) return false;
            return count > 0 && count == readVector(setting.initial, usual);
        }
        case Setting::Kind::Flags:
            return readFlags(setting, value, bits);
    }
    return false;
}

std::string glsl(double value) {
    char text[32];
    std::snprintf(text, sizeof(text), "%.6g", value);
    // 1e-05 is a GLSL float as it is; 3 is an int without the point.
    if (!std::strpbrk(text, ".e")) std::strcat(text, ".0");
    return text;
}

// The macros of |mod|, where its code can use them, and the one that tells it of the last frame (scene.h).
void addDefines(const Mod& mod, const Values& values, std::string& source) {
    std::string lines, text;
    for (const Setting& setting : mod.settings) {
        unsigned bits = 0;
        if (setting.kind == Setting::Kind::Flags) readFlags(setting, valueOf(mod, setting, values), bits);
        for (size_t i = 0; bits >> i; ++i)
            if ((bits >> i & 1) && !setting.choices[i].second.empty())
                lines += "#define " + setting.choices[i].second + " 1\n";
        if (!setting.define.empty() && literal(setting, valueOf(mod, setting, values), text))
            lines += "#define " + setting.define + " " + text + "\n";
    }
    if (source.find("ROBIAN_SCENE") != std::string::npos && source.find("#define ROBIAN_SCENE") == std::string::npos)
        lines += "#define ROBIAN_SCENE 1\n";
    if (lines.empty()) return;
    const size_t at = afterVersion(source);
    if (at == std::string::npos)
        source += "\n" + lines;  // nothing but its version
    else
        source.insert(at, lines);
}

// One line of a text for the log.
std::string shown(const std::string& text) {
    const std::string line = text.substr(0, std::min<size_t>(text.find('\n'), 60));
    return "\"" + line + (line.size() < text.size() ? "...\"" : "\"");
}

// The files of |mod| for this shader, one after the other.
bool applyFiles(const Mod& mod, const std::string& name, const std::string& stage, std::string& source,
                void (*note)(const std::string&)) {
    bool changed = false;
    for (const EditFile& file : mod.files) {
        std::string missing;
        const bool done = applyFile(file, stage, source, missing);
        if (done)
            note(mod.id + ": " + file.name + " in " + name);
        else if (!missing.empty() && !file.contains.empty())
            note(mod.id + ": " + file.name + " fits " + name + ", which has no " + shown(missing));
        changed |= done;
    }
    return changed;
}

bool replaceAll(std::string& text, const std::string& find, const std::string& with) {
    size_t at = text.find(find);
    if (at == std::string::npos) return false;
    for (; at != std::string::npos; at = text.find(find, at + with.size())) text.replace(at, find.size(), with);
    return true;
}

// All of a patch or nothing of it: half of one is a shader its author never saw.
bool apply(const Mod& mod, const Patch& patch, size_t number, const std::string& name, const std::string& stage,
           std::string& source, void (*note)(const std::string&)) {
    if (patch.stage != "any" && patch.stage != stage) return false;
    for (const std::string& part : patch.contains)
        if (source.find(part) == std::string::npos) return false;
    std::string changed = source;
    for (const auto& [find, with] : patch.replace)
        if (!replaceAll(changed, find, with)) {
            // Without a "contains" it is tried on every shader, and mostly meant for others.
            if (!patch.contains.empty())
                note(mod.id + ": patch " + std::to_string(number) + " fits " + name + ", which has no " + shown(find));
            return false;
        }
    if (changed == source) return false;
    source = std::move(changed);
    note(mod.id + ": patch " + std::to_string(number) + " in " + name);
    return true;
}

std::string hex(uint64_t hash) {
    char text[17];
    std::snprintf(text, sizeof(text), "%016" PRIx64, hash);
    return text;
}

const std::map<std::string, Edit::Kind> kEdits = {
    {"wrap", Edit::Kind::Wrap},   {"replace", Edit::Kind::Replace},        {"before", Edit::Kind::Before},
    {"after", Edit::Kind::After}, {"before-main", Edit::Kind::BeforeMain}, {"start", Edit::Kind::Start},
};

// ---- SPIR-V ----
constexpr uint32_t kSpirvMagic = 0x07230203;
constexpr size_t kSpirvHeader = 5;
enum Operation : uint32_t {
    kEntryPoint = 15,
    kTypeBool = 20,
    kTypeInt = 21,
    kTypeFloat = 22,
    kSpecTrue = 48,
    kSpecFalse = 49,
    kSpecConstant = 50,
    kDecorate = 71,
};
constexpr uint32_t kSpecIdDecoration = 1;

// Calls |visit(operation, words, count)| for each instruction. False when they do not end where the code does.
template <class Visit>
bool eachInstruction(uint32_t* code, size_t words, Visit visit) {
    if (words < kSpirvHeader || code[0] != kSpirvMagic) return false;
    for (size_t at = kSpirvHeader; at < words;) {
        const size_t count = code[at] >> 16;
        if (count == 0 || count > words - at) return false;
        visit(code[at] & 0xffff, code + at, count);
        at += count;
    }
    return true;
}

// Stage and name of each entry point: what a pipeline asks a module for.
bool entryPoints(const uint32_t* code, size_t words, std::vector<std::string>& found) {
    const bool whole = eachInstruction(
        const_cast<uint32_t*>(code), words, [&](uint32_t operation, const uint32_t* instruction, size_t count) {
            if (operation != kEntryPoint || count < 4) return;
            const auto* name = reinterpret_cast<const char*>(instruction + 3);
            found.push_back(std::to_string(instruction[1]) + " " + std::string(name, strnlen(name, (count - 3) * 4)));
        });
    std::sort(found.begin(), found.end());
    return whole;
}

// Gives the constants with |setting|'s id its value as their default. A pipeline of the game's that names
// the same id still has the last word.
bool setConstant(std::vector<uint32_t>& code, const Setting& setting, const std::string& value) {
    float number[4] = {};
    if (!numbers(setting, value, number)) return false;
    std::vector<uint32_t> targets;
    std::map<uint32_t, uint32_t> types;  // a type's id to its operation
    int set = 0;
    // Decorations and types come before the constants.
    eachInstruction(code.data(), code.size(), [&](uint32_t operation, uint32_t* words, size_t count) {
        if (operation == kDecorate && count == 4 && words[2] == kSpecIdDecoration &&
            int64_t(words[3]) == setting.constant)
            targets.push_back(words[1]);
        else if ((operation == kTypeInt || operation == kTypeFloat) && count >= 3 && words[2] == 32)
            types[words[1]] = operation;
        const bool isConstant = operation == kSpecTrue || operation == kSpecFalse || operation == kSpecConstant;
        if (!isConstant || count < 3 || std::find(targets.begin(), targets.end(), words[2]) == targets.end()) return;
        if (operation != kSpecConstant) {
            words[0] = uint32_t(count << 16) | (number[0] != 0.f ? kSpecTrue : kSpecFalse);
        } else if (count == 4 && types.count(words[1])) {
            if (types[words[1]] == kTypeFloat)
                std::memcpy(&words[3], &number[0], 4);
            else
                words[3] = uint32_t(int32_t(std::lround(number[0])));
        } else {
            return;
        }
        ++set;
    });
    return set > 0;
}

}  // namespace

bool parse(const std::string& file, Mod& mod, std::string& error) {
    Reader in(file);
    mod = {};
    auto setting = [&](const std::string& id) -> Setting* {
        for (Setting& known : mod.settings)
            if (known.id == id) return &known;
        in.fail("no setting " + id);
        return nullptr;
    };
    const std::vector<std::string> head = in.line();
    if (head != std::vector<std::string>{"robian-shader-mod", "1"}) in.fail("another version of the format");
    bool ended = false;
    while (in.error.empty() && !ended) {
        const std::vector<std::string> words = in.line();
        if (!in.error.empty()) break;
        const std::string& what = words.empty() ? std::string() : words[0];
        auto has = [&](size_t count) {
            if (words.size() != count) in.fail("a wrong line: " + what);
            return words.size() == count;
        };
        if (what == "id") {
            if (has(2)) mod.id = words[1];
        } else if (what == "setting") {  // id, kind, default, lowest and highest
            Setting added;
            if (!has(6)) break;
            added.id = words[1];
            added.initial = words[3];
            if (!readKind(words[2], added.kind)) in.fail("no kind of setting: " + words[2]);
            if (!readNumber(words[4], added.low) || !readNumber(words[5], added.high)) in.fail("no limits");
            mod.settings.push_back(std::move(added));
        } else if (what == "choice") {  // setting, id, its text
            if (!has(4)) break;
            const std::string text = in.bytes(words[3]);
            if (Setting* known = setting(words[1])) known->choices.emplace_back(words[2], text);
        } else if (what == "uniform") {
            if (!has(3)) break;
            if (Setting* known = setting(words[1])) known->uniform = words[2];
        } else if (what == "define") {
            if (!has(3)) break;
            const std::string text = in.bytes(words[2]);
            if (Setting* known = setting(words[1])) known->define = text;
        } else if (what == "constant") {
            if (!has(3)) break;
            if (Setting* known = setting(words[1])) known->constant = int64_t(in.number(words[2], 10) & 0xffffffffu);
        } else if (what == "gles") {  // hash, its text
            if (has(3)) mod.gles[in.number(words[1], 16)] = in.bytes(words[2]);
        } else if (what == "spirv") {
            if (!has(3)) break;
            const std::string bytes = in.bytes(words[2]);
            std::vector<uint32_t> code(bytes.size() / 4);
            if (!code.empty()) std::memcpy(code.data(), bytes.data(), code.size() * 4);
            std::vector<std::string> entries;
            if (bytes.size() % 4 || !entryPoints(code.data(), code.size(), entries) || entries.empty())
                in.fail("no SPIR-V: " + words[1]);
            mod.spirv[in.number(words[1], 16)] = std::move(code);
        } else if (what == "patch") {  // stage, how many to contain, how many to replace
            if (!has(4)) break;
            Patch patch;
            patch.stage = words[1];
            auto text = [&] {
                const std::vector<std::string> size = in.line();
                if (size.size() != 2 || size[0] != "text") in.fail("a wrong line in a patch");
                return in.error.empty() ? in.bytes(size[1]) : std::string();
            };
            const uint64_t contains = in.number(words[2], 10), replaces = in.number(words[3], 10);
            for (uint64_t i = 0; i < contains && in.error.empty(); ++i) patch.contains.push_back(text());
            for (uint64_t i = 0; i < replaces && in.error.empty(); ++i) {
                std::string find = text();
                if (find.empty()) in.fail("an empty text to find");
                patch.replace.emplace_back(std::move(find), text());
            }
            mod.patches.push_back(std::move(patch));
        } else if (what == "file") {  // stage, its name, then conditions and edits until the next
            if (!has(3)) break;
            EditFile file;
            file.stage = words[1];
            file.name = in.bytes(words[2]);
            mod.files.push_back(std::move(file));
        } else if (what == "contains" || what == "without") {
            if (!has(2)) break;
            Pattern pattern;
            if (mod.files.empty() || !pattern.parse(in.bytes(words[1]))) {
                in.fail("a wrong " + what);
                break;
            }
            EditFile& file = mod.files.back();
            (what == "contains" ? file.contains : file.without).push_back(std::move(pattern));
        } else if (const auto kind = kEdits.find(what); kind != kEdits.end()) {  // its place if it has one, its text
            const bool placed = kind->second == Edit::Kind::Replace || kind->second == Edit::Kind::Before ||
                                kind->second == Edit::Kind::After;
            if (!has(placed ? 3 : 2)) break;
            Edit edit;
            edit.kind = kind->second;
            const bool right = !placed || edit.at.parse(in.bytes(words[1]));
            edit.text = in.bytes(words.back());
            if (mod.files.empty() || !right) {
                in.fail("a wrong " + what);
                break;
            }
            mod.files.back().edits.push_back(std::move(edit));
        } else if (what == "pass") {  // its name
            if (!has(2)) break;
            Pass pass;
            pass.name = in.bytes(words[1]);
            mod.passes.push_back(std::move(pass));
        } else if (const bool of = what == "draws" || what == "size" || what == "when" || what == "code"; of) {
            if (mod.passes.empty()) {
                in.fail("no pass for " + what);
                break;
            }
            Pass& pass = mod.passes.back();
            if (what == "draws") {  // world or frame, and what it is called unless it changes the picture
                if (words.size() == 3) pass.output = words[2];
                if ((words.size() != 3 && words.size() != 2) || (words[1] != "world" && words[1] != "frame"))
                    in.fail("a wrong pass");
                else
                    pass.world = words[1] == "world";
            } else if (what == "size") {  // width, height, format, 1 with mipmaps
                if (!has(5)) break;
                if (!readNumber(words[1], pass.width) || !readNumber(words[2], pass.height) || !(pass.width > 0) ||
                    !(pass.height > 0))
                    in.fail("a wrong size");
                pass.format = words[3];
                pass.mipmaps = words[4] == "1";
            } else if (what == "when") {  // a setting, and values of it
                if (words.size() < 2 || !setting(words[1])) break;
                pass.setting = words[1];
                pass.values.assign(words.begin() + 2, words.end());
            } else if (has(2)) {
                pass.text = in.bytes(words[1]);
            }
        } else if (what == "texture") {  // name, width, height, repeat or clamp, linear or nearest, mipmaps, pixels
            if (!has(8)) break;
            Texture texture;
            texture.name = words[1];
            texture.width = int(std::min<uint64_t>(in.number(words[2], 10), 4096));
            texture.height = int(std::min<uint64_t>(in.number(words[3], 10), 4096));
            texture.clamp = words[4] == "clamp";
            texture.nearest = words[5] == "nearest";
            texture.mipmaps = words[6] == "1";
            texture.pixels = in.bytes(words[7]);
            if (texture.pixels.empty() || texture.pixels.size() != size_t(texture.width) * size_t(texture.height) * 4)
                in.fail("a wrong size of the texture " + texture.name);
            mod.textures.push_back(std::move(texture));
        } else if (what == "end") {
            ended = true;
        } else {
            in.fail("a wrong line: " + what);
        }
    }
    for (const Setting& known : mod.settings)
        if (!fits(known, known.initial)) in.fail("a wrong default: " + known.id);
    if (mod.id.empty()) in.fail("no id");
    error = in.error;
    return error.empty();
}

Values parseValues(const std::string& text) {
    Values values;
    for (size_t at = 0; at < text.size();) {
        const size_t end = std::min(text.find(';', at), text.size()), space = text.find(' ', at);
        if (space != std::string::npos && space < end)
            values[text.substr(at, space - at)] = text.substr(space + 1, end - space - 1);
        at = end + 1;
    }
    return values;
}

std::string valueOf(const Mod& mod, const Setting& setting, const Values& values) {
    const auto found = values.find(mod.id + "/" + setting.id);
    return found != values.end() && fits(setting, found->second) ? found->second : setting.initial;
}

int numbers(const Setting& setting, const std::string& value, float out[4]) {
    double number = 0;
    unsigned bits = 0;
    switch (setting.kind) {
        case Setting::Kind::Toggle:
            out[0] = value == "true" ? 1.f : 0.f;
            return 1;
        case Setting::Kind::Float:
        case Setting::Kind::Int:
            if (!readNumber(value, number)) return 0;
            out[0] = float(setting.kind == Setting::Kind::Int ? std::round(number) : number);
            return 1;
        case Setting::Kind::Color:
            return readColor(value, out) ? int(value.size() / 2) : 0;
        case Setting::Kind::Vector:
            return readVector(value, out);
        case Setting::Kind::Flags:
            if (!readFlags(setting, value, bits)) return 0;
            out[0] = float(bits);
            return 1;
        case Setting::Kind::Choice:
            break;
    }
    // "2", or "0.2, 0.4, 1"
    const std::string* text = choice(setting, value);
    return text ? readVector(*text, out) : 0;
}

bool literal(const Setting& setting, const std::string& value, std::string& text) {
    float number[4] = {};
    if (setting.kind == Setting::Kind::Choice) {
        const std::string* found = choice(setting, value);
        if (found) text = *found;
        return found != nullptr;
    }
    const int count = numbers(setting, value, number);
    if (!count) return false;
    if (setting.kind == Setting::Kind::Toggle) {
        text = "1";
    } else if (setting.kind == Setting::Kind::Int || setting.kind == Setting::Kind::Flags) {
        text = std::to_string(std::lround(number[0]));
    } else {
        text = glsl(double(number[0]));
        for (int i = 1; i < count; ++i) text += ", " + glsl(double(number[i]));
        if (count > 1) text = "vec" + std::to_string(count) + "(" + text + ")";
    }
    return setting.kind != Setting::Kind::Toggle || number[0] != 0.f;
}

void eachText(const Mod& mod, const std::function<void(const std::string& text)>& visit) {
    for (const auto& [hash, text] : mod.gles) visit(text);
    for (const Patch& patch : mod.patches)
        for (const auto& [find, with] : patch.replace) visit(with);
    for (const EditFile& file : mod.files)
        for (const Edit& edit : file.edits) visit(edit.text);
    for (const Pass& pass : mod.passes) visit(pass.text);
}

std::string passSource(const Mod& mod, const Pass& pass, const Values& values) {
    std::string source =
        "#version 300 es\n#define ROBIAN_PASS 1\n#define ROBIAN_SCENE 1\nprecision highp float;\n"
        "precision highp int;\nprecision highp sampler2D;\nin vec2 robian_At;\nout vec4 robian_Color;\n" +
        pass.text + "\n";
    addDefines(mod, values, source);
    return source;
}

bool wantsPass(const Mod& mod, const Pass& pass, const Values& values) {
    for (const Setting& setting : mod.settings) {
        if (setting.id != pass.setting) continue;
        const std::string value = valueOf(mod, setting, values);
        if (pass.values.empty()) return value != "false" && value != "0" && value != "-";
        const std::string all = "," + value + ",";  // a checklist has several
        for (const std::string& one : pass.values)
            if (value == one ||
                (setting.kind == Setting::Kind::Flags && all.find("," + one + ",") != std::string::npos))
                return true;
        return false;
    }
    return true;
}

std::vector<Nearness> nearness(const std::vector<Mod>& mods, const std::string& stage, const std::string& source) {
    std::vector<Nearness> found;
    for (const Mod& mod : mods) {
        for (size_t i = 0; i < mod.patches.size(); ++i) {
            const Patch& patch = mod.patches[i];
            if (patch.stage != "any" && patch.stage != stage) continue;
            Nearness one{mod.id + "/patch " + std::to_string(i + 1), 0, int(patch.contains.size()), "", false};
            for (const std::string& part : patch.contains) {
                if (source.find(part) != std::string::npos)
                    ++one.have;
                else if (one.missing.empty())
                    one.missing = "not `" + part + "`";
            }
            one.fits = one.have == one.of;
            found.push_back(std::move(one));
        }
        for (const EditFile& file : mod.files) {
            if (file.stage != "any" && file.stage != stage) continue;
            Nearness one{mod.id + "/" + file.name, 0, int(file.contains.size()), "", false};
            size_t begin = 0, end = 0;
            for (const Pattern& pattern : file.contains) {
                Captures captures;
                if (pattern.find(source, 0, begin, end, captures))
                    ++one.have;
                else if (one.missing.empty())
                    one.missing = "not `" + pattern.text() + "`";
            }
            one.fits = one.have == one.of;
            for (const Pattern& pattern : file.without) {
                Captures captures;
                if (one.fits && pattern.find(source, 0, begin, end, captures)) {
                    one.fits = false;
                    one.missing = "it has `" + pattern.text() + "`, which rules it out";
                }
            }
            found.push_back(std::move(one));
        }
    }
    return found;
}

std::string changeSource(const std::vector<Mod>& mods, const Values& values, uint64_t hash, const std::string& stage,
                         std::string& source, void (*note)(const std::string& line)) {
    std::string changedBy;
    std::string owner;  // the mod whose file it is now
    const std::string name = "gles " + hex(hash) + " " + stage;
    for (const Mod& mod : mods) {
        bool changed = false;
        const auto file = mod.gles.find(hash);
        if (file != mod.gles.end()) {
            if (!owner.empty()) {
                note(mod.id + ": " + name + " is already replaced by " + owner);
                continue;
            }
            // What another mod patched in it is lost: this one brings a whole shader.
            if (!changedBy.empty()) note(mod.id + ": " + name + " replaces what " + changedBy + " changed");
            changedBy.clear();
            source = file->second;
            owner = mod.id;
            note(mod.id + ": replaced " + name);
            changed = true;
        } else if (!mod.patches.empty() || !mod.files.empty()) {
            // Patches are written with plain line ends.
            source.erase(std::remove(source.begin(), source.end(), '\r'), source.end());
            for (size_t i = 0; i < mod.patches.size(); ++i)
                changed |= apply(mod, mod.patches[i], i + 1, name, stage, source, note);
            changed |= applyFiles(mod, name, stage, source, note);
        }
        if (!changed) continue;
        addDefines(mod, values, source);
        changedBy += (changedBy.empty() ? "" : ", ") + mod.id;
    }
    return changedBy;
}

std::string changeSpirv(const std::vector<Mod>& mods, const Values& values, uint64_t hash, const uint32_t* code,
                        size_t words, std::vector<uint32_t>& out, void (*note)(const std::string& line)) {
    const std::string name = "vulkan " + hex(hash);
    for (const Mod& mod : mods) {
        const auto file = mod.spirv.find(hash);
        if (file == mod.spirv.end()) continue;
        // A pipeline that asks for an entry point the module lacks can crash the driver.
        std::vector<std::string> wanted, given;
        entryPoints(code, words, wanted);
        entryPoints(file->second.data(), file->second.size(), given);
        if (!std::includes(given.begin(), given.end(), wanted.begin(), wanted.end())) {
            note(mod.id + ": " + name + " is not replaced: the new one lacks an entry point or a stage of the game's");
            continue;
        }
        out = file->second;
        for (const Setting& setting : mod.settings)
            if (setting.constant >= 0) setConstant(out, setting, valueOf(mod, setting, values));
        note(mod.id + ": replaced " + name);
        return mod.id;
    }
    return {};
}

}  // namespace robian::shader_mods
