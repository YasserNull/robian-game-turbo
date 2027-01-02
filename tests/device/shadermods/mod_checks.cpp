// What a mod does to a shader's text or SPIR-V, without a driver.
#include "checks.h"
#include "shadermods/mod.h"
#include <algorithm>
#include <cstring>
#include <tuple>

namespace shadermods_test {
namespace {
using namespace robian::shader_mods;

std::vector<std::string> gNotes;
void note(const std::string& line) { gNotes.push_back(line); }
bool noted(const std::string& part) {
    for (const std::string& line : gNotes)
        if (line.find(part) != std::string::npos) return true;
    return false;
}
std::string wrong(const std::string& what, const std::string& got, const std::string& want) {
    return got == want ? "" : what + ": \"" + got + "\", not \"" + want + "\"";
}

// One mod of a plan, or a check's failure.
struct Read {
    Mod mod;
    std::string error;
    explicit Read(const std::string& plan) { parse(plan, mod, error); }
};
uint64_t number(const std::string& hash) { return std::stoull(hash, nullptr, 16); }

const std::string kGame =
    "#version 300 es\nprecision highp float;\nout vec4 color;\nvoid main() { color = vec4(1); }\n";

std::string wholePlan() {
    return Plan("full")
        .line("setting glow toggle true 0 1")
        .block("define glow", "GLOW")
        .line("setting warmth float 0.5 0 2")
        .line("uniform warmth u_warmth")
        .line("setting steps int 4 1 16")
        .line("constant steps 7")
        .line("setting tone choice aces 0 0")
        .block("choice tone aces", "aces(c)")
        .block("choice tone off", "c\n")
        .block("define tone", "TONE(c)")
        .line("setting tint color ff8000 0 0")
        .line("uniform tint u_tint")
        .line("setting area vector 0.25,1 0 2")
        .line("setting extras flags b 0 0")
        .block("choice extras a", "A")
        .block("choice extras b", "")
        .block("choice extras ab", "AB")
        .line("setting veil color ff800080 0 0")
        .block("gles " + hashOf(kGame), "void main() {}")
        .patch("fragment", {"main"}, {"a", "b", "c", ""})
        .end();
}

std::string reads() {
    const Read read(wholePlan());
    if (!read.error.empty()) return read.error;
    const Mod& mod = read.mod;
    if (mod.id != "full" || mod.settings.size() != 8 || mod.gles.size() != 1 || mod.patches.size() != 1)
        return "another number of things than the file has";
    if (mod.settings[0].define != "GLOW" || mod.settings[1].uniform != "u_warmth" || mod.settings[2].constant != 7 ||
        mod.settings[3].choices.size() != 2 || mod.settings[3].choices[1].second != "c\n" ||
        mod.settings[3].define != "TONE(c)" || mod.settings[1].high != 2)
        return "another setting than the file has";
    if (!mod.gles.count(number(hashOf(kGame)))) return "another hash";
    const Patch& patch = mod.patches[0];
    if (patch.stage != "fragment" || patch.contains != std::vector<std::string>{"main"} || patch.replace.size() != 2 ||
        patch.replace[1] != std::pair<std::string, std::string>{"c", ""})
        return "another patch than the file has";
    return "";
}

// The file the app makes of the example mod (ShaderModTest.kt compares it with what it writes).
std::string readsTheApps() {
    const Read read(readFile(SHADERMODS_EXAMPLE "/plan.txt"));
    if (!read.error.empty()) return read.error;
    const Mod& mod = read.mod;
    if (mod.id != "warm-light" || mod.settings.size() != 11 || mod.patches.size() != 1 || mod.files.size() != 1 ||
        mod.passes.size() != 2 || mod.textures.size() != 1)
        return "not the example";
    const Pass &glow = mod.passes[0], &add = mod.passes[1];
    if (!glow.world || glow.output != "glow" || glow.width != 0.25 || glow.height != 0.25 || glow.format != "rgba16f" ||
        glow.mipmaps || !add.world || !add.output.empty())
        return "other passes";
    const Texture& grain = mod.textures[0];
    if (grain.name != "grain" || grain.width != 1 || grain.height != 2 || grain.clamp || grain.nearest ||
        grain.pixels != "low!top!")
        return "another texture";
    for (const auto& [chosen, first, second] :
         {std::tuple{"", true, true},
          {"warm-light/weather -", false, true},
          {"warm-light/weather leaves", false, true},
          {"warm-light/weather leaves,snow;warm-light/shadows false", true, false}})
        if (wantsPass(mod, glow, parseValues(chosen)) != first || wantsPass(mod, add, parseValues(chosen)) != second)
            return std::string("the wrong passes with ") + chosen;
    const std::string pass = passSource(mod, glow, {});
    if (pass.compare(0, 16, "#version 300 es\n") != 0 || pass.find("#define RAIN 1\n") == std::string::npos ||
        pass.find("out vec4 robian_Color;\n//robian-line passes/10-glow.glsl 1\n") == std::string::npos)
        return "another shader of a pass: " + pass;
    std::string source =
        "precision mediump float;\nuniform sampler2D diffuse;\nvarying vec2 uv;\nvoid main() {\r\n"
        "vec4 color = texture2D(diffuse, uv);\ngl_FragColor = color;\n}\n";
    const Values values = parseValues(
        "warm-light/shadows false;warm-light/samples 8;warm-light/tone none;"
        "warm-light/weather rain,snow;warm-light/wind 1,-0.5");
    if (changeSource({mod}, values, 1, "fragment", source, note) != "warm-light") return "its patch does not fit";
    const std::string patched =
        "precision mediump float;\nuniform sampler2D diffuse;\nvarying vec2 uv;\nuniform float u_warmth;\n"
        "vec3 warm(vec3 c) { return c * mix(vec3(1.0), vec3(1.2, 1.0, 0.8), u_warmth); }\n";
    const std::string end =
        "void robian_main_1_() {\nvec4 color = texture2D(diffuse, uv, -0.5);\n"
        "gl_FragColor = vec4(TONE(warm(color.rgb)), color.a);\n}\n";
    const std::string begin =
        "#define SAMPLES 8\n#define TONE(c) (c)\n#define RAIN 1\n#define SNOW 1\n#define WIND vec2(1.0, -0.5)\n"
        "#define SEED 7\n" +
        patched + "\n//robian-line ";
    if (source.compare(0, begin.size(), begin) != 0) return wrong("begins", source, begin);
    if (source.size() < end.size() || source.compare(source.size() - end.size(), end.size(), end) != 0)
        return wrong("ends", source, end);
    if (source.find("void robian_main_1_();\n") == std::string::npos ||
        source.find("void main() {\n    robian_main_1_();\n    gl_FragColor.rgb *= edge(uv);\n}\n") ==
            std::string::npos)
        return "its main is not around the game's: " + source;
    // A line of the message, back to the file it was written in
    const auto lineOf = [&](const char* text) {
        return 1 + int(std::count(source.begin(), source.begin() + std::ptrdiff_t(source.find(text)), '\n'));
    };
    const std::pair<const char*, const char*> places[] = {{"    return 1.0", "lib/edge.glsl:2"},
                                                          {"    gl_FragColor.rgb", "patches/20-night.glsl:14"},
                                                          {"vec4 color =", ""},
                                                          {"uniform sampler2D", ""}};
    for (const auto& [text, place] : places)
        if (placeOf(source, lineOf(text)) != place) return wrong(text, placeOf(source, lineOf(text)), place);
    return "";
}

// A file cut anywhere, or with a wrong part, is refused whole and read past nowhere.
std::string refuses() {
    const std::string whole = wholePlan();
    for (size_t size = 0; size < whole.size(); ++size)
        if (Read(whole.substr(0, size)).error.empty()) return "takes the first " + std::to_string(size) + " bytes";
    const std::pair<const char*, std::string> wrongs[] = {
        {"another version", "robian-shader-mod 2\nid a\nend\n"},
        {"no id", "robian-shader-mod 1\nend\n"},
        {"an unknown line", Plan("a").line("native lib.so").end()},
        {"a size past the end", Plan("a").line("gles 0 18446744073709551615").end()},
        {"a size of no number", Plan("a").line("gles 0 -4").end()},
        {"a hash of no number", Plan("a").block("gles xyz", "void").end()},
        {"a default past its limit", Plan("a").line("setting x float 3 0 2").end()},
        {"a default of another kind", Plan("a").line("setting x toggle 1 0 1").end()},
        {"a default that is no choice", Plan("a").line("setting x choice b 0 0").block("choice x a", "1").end()},
        {"a kind there is not", Plan("a").line("setting x text b 0 0").end()},
        {"a uniform of no setting", Plan("a").line("uniform x u_x").end()},
        {"an edit of no file", Plan("a").block("wrap", "x").end()},
        {"no words to look for", Plan("a").block("file any", "f").line("replace 1 1\n \nx").end()},
        {"an empty text to find", Plan("a").patch("any", {}, {"", "x"}).end()},
        {"code that is no SPIR-V", Plan("a")
                                       .block("spirv 1",
                                              "\x7f"
                                              "ELF1234")
                                       .end()},
    };
    for (const auto& [what, plan] : wrongs)
        if (Read(plan).error.empty()) return std::string("takes ") + what;
    return "";
}

std::string takesValues() {
    const Read read(wholePlan());
    const Mod& mod = read.mod;
    auto value = [&](int setting, const std::string& text) {
        return valueOf(mod, mod.settings[size_t(setting)], parseValues(text));
    };
    const std::tuple<int, const char*, const char*> cases[] = {
        {0, "full/glow false", "false"},
        {0, "full/glow no", "true"},
        {0, "other/glow false", "true"},
        {0, "", "true"},
        {0, ";;full/glow false;", "false"},
        {1, "full/warmth 1.25", "1.25"},
        {1, "full/warmth 2.1", "0.5"},
        {1, "full/warmth nan", "0.5"},
        {1, "full/warmth 1x", "0.5"},
        {1, "a;full/glow true;full/warmth 0", "0"},
        {3, "full/tone off", "off"},
        {3, "full/tone none", "aces"},
        {4, "full/tint 0000ff", "0000ff"},
        {4, "full/tint 0000f", "ff8000"},
        {4, "full/tint -000ff", "ff8000"},
        {4, "full/tint 0000ff80", "ff8000"},
        {5, "full/area 2,0", "2,0"},
        {5, "full/area 2", "0.25,1"},
        {5, "full/area 1,2.5", "0.25,1"},
        {5, "full/area 1,", "0.25,1"},
        {6, "full/extras a,ab", "a,ab"},
        {6, "full/extras -", "-"},
        {6, "full/extras ", "b"},
        {6, "full/extras a,c", "b"},
        {7, "full/veil 00000000", "00000000"},
    };
    for (const auto& [setting, text, want] : cases)
        if (value(setting, text) != want) return wrong(text, value(setting, text), want);
    return "";
}

std::string writesLiterals() {
    const Read read(wholePlan());
    const auto& settings = read.mod.settings;
    const std::tuple<int, const char*, const char*> cases[] = {
        {0, "true", "1"},
        {0, "false", nullptr},
        {1, "0.5", "0.5"},
        {1, "1", "1.0"},
        {1, "0.00001", "1e-05"},
        {2, "4", "4"},
        {2, "3.6", "4"},
        {3, "off", "c\n"},
        {4, "ff0000", "vec3(1.0, 0.0, 0.0)"},
        {5, "1,0.5", "vec2(1.0, 0.5)"},
        {6, "a,ab", "5"},
        {6, "-", "0"},
        {7, "ff000000", "vec4(1.0, 0.0, 0.0, 0.0)"},
    };
    for (const auto& [setting, value, want] : cases) {
        std::string text;
        const bool some = literal(settings[size_t(setting)], value, text);
        if (some != (want != nullptr)) return std::string(value) + (some ? " has a macro" : " has no macro");
        if (want && text != want) return wrong(value, text, want);
    }
    float out[4] = {};
    if (numbers(settings[6], "b,ab", out) != 1 || out[0] != 6.f) return "the bits of a checklist";
    if (numbers(settings[7], "000000ff", out) != 4 || out[3] != 1.f) return "a see-through colour";
    Setting choice;
    choice.kind = Setting::Kind::Choice;
    choice.choices = {{"a", "0.5, 1,2"}, {"b", "aces(c)"}, {"c", "1,2,3,4,5"}, {"d", ""}};
    if (numbers(choice, "a", out) != 3 || out[0] != 0.5f || out[2] != 2.f) return "a choice of three numbers";
    if (numbers(choice, "b", out) || numbers(choice, "c", out) || numbers(choice, "d", out))
        return "numbers of a choice that has none";
    return "";
}

std::string addsDefines() {
    const std::pair<const char*, const char*> cases[] = {
        {"#version 300 es\nvoid main() {}", "#version 300 es\n#define X 1\nvoid main() {}"},
        {"\n /* a\n b */ // c\n  # version 310 es\r\nvoid",
         "\n /* a\n b */ // c\n  # version 310 es\r\n#define X 1\nvoid"},
        {"void main() {}", "#define X 1\nvoid main() {}"},
        {"#extension A : enable\nvoid", "#define X 1\n#extension A : enable\nvoid"},
        {"// only a comment", "#define X 1\n// only a comment"},
        {"/* never closed", "#define X 1\n/* never closed"},
        {"#version 100", "#version 100\n#define X 1\n"},
        {"", "#define X 1\n"},
        {"#", "#define X 1\n#"},
    };
    for (const auto& [given, want] : cases) {
        const Read read(
            Plan("a").line("setting x toggle true 0 1").block("define x", "X").block("gles 1", given).end());
        std::string source = "the game's";
        if (changeSource({read.mod}, {}, 1, "fragment", source, note) != "a") return "not replaced";
        if (source != want) return wrong(given, source, want);
    }
    return "";
}

std::string patches() {
    struct Case {
        const char* what;
        Plan plan;
        std::string want;
    };
    const std::string from = "a b a\nc d\r\n", plain = "a b a\nc d\n";
    const Case cases[] = {
        {"every place", Plan("m").patch("any", {}, {"a", "aa"}), "aa b aa\nc d\n"},
        {"over a line end", Plan("m").patch("any", {}, {"d\n", "e"}), "a b a\nc e"},
        {"another stage", Plan("m").patch("vertex", {}, {"a", "x"}), from},
        {"its stage", Plan("m").patch("fragment", {"b"}, {"a", "x"}), "x b x\nc d\n"},
        {"without what it asks for", Plan("m").patch("any", {"a", "z"}, {"a", "x"}), from},
        {"all or nothing", Plan("m").patch("any", {"b"}, {"a", "x", "z", "y"}), from},
        {"one after the other", Plan("m").patch("any", {}, {"a", "b"}).patch("any", {}, {"b b b", "x"}), "x\nc d\n"},
    };
    for (const Case& one : cases) {
        const Read read(one.plan.end());
        if (!read.error.empty()) return read.error;
        std::string source = from;
        const std::string by = changeSource({read.mod}, {}, 5, "fragment", source, note);
        const bool changed = one.want != from;
        if (by != (changed ? "m" : "")) return std::string(one.what) + ": changed by \"" + by + "\"";
        // Unchanged: what is left of the text does not matter to the caller, the line ends aside.
        if (changed ? source != one.want : source != plain && source != from) return wrong(one.what, source, one.want);
    }
    if (!noted("has no \"z\"")) return "no line about the text that is missing";
    return "";
}

// A file's edits: where they go, and what its words fit.
std::string editsFiles() {
    const auto file = [](const std::vector<std::string>& contains, const std::string& kind, const std::string& at,
                         const std::string& text) {
        Plan plan("m");
        plan.block("file any", "patches/a.glsl");
        for (const std::string& one : contains)
            plan.block(one[0] == '!' ? "without" : "contains", one.substr(one[0] == '!' ? 1 : 0));
        if (at.empty()) return plan.block(kind, text).end();
        return plan
            .line(kind + " " + std::to_string(at.size()) + " " + std::to_string(text.size()) + "\n" + at + "\n" + text)
            .end();
    };
    struct Case {
        const char* what;
        std::string plan, from, want;  // no want: unchanged
    };
    const Case cases[] = {
        {"spaces", file({}, "replace", "a=b ;", "c;"), "x a  = \n b; a=b;", "x c; c;"},
        {"whole words", file({}, "replace", "Color", "x"), "_Color Colors 1Color Color.r", "_Color Colors 1Color x.r"},
        {"a name", file({}, "replace", "in $p vec4 t$n;", "in $p vec4 u$n; // $q"), "in  highp vec4 t12;",
         "in highp vec4 u12; // $q"},
        {"a name twice", file({}, "replace", "f($a, $a)", "g($a)"), "f(x, y) f(x, x)", "f(x, y) g(x)"},
        {"any text", file({}, "replace", "tex($m, $$at)", "tex($m, $$at, 1.0)"), "tex(a, b.xy * f(c)); tex(d,e);",
         "tex(a, b.xy * f(c, 1.0)); tex(d, e, 1.0);"},
        {"within a statement", file({}, "replace", "a $$x b", "c"), "a ; b", ""},
        {"no end", file({}, "replace", "a $$x b", "c"), "a a a", ""},
        {"before", file({}, "before", "x;", "y;"), "a x; x;", "a \ny;\nx; x;"},
        {"after", file({}, "after", "$n", "").replace(0, 0, ""), "x", "refused"},
        {"after a name", file({}, "after", "float $n;", "float $n_2;"), "float a;", "float a;\nfloat $n_2;\n"},
        {"without", file({"a", "!b"}, "replace", "a", "c"), "a b", ""},
        {"without, fits", file({"a", "!b"}, "replace", "a", "c"), "a bb", "c bb"},
        {"start", file({}, "start", "", "#extension A : enable"), "#version 300 es\nx",
         "#version 300 es\n#extension A : enable\nx"},
        {"before main", file({}, "before-main", "", "float f;"), "float g;\nvoid main(void) {}",
         "float g;\n\nfloat f;\nvoid main(void) {}"},
        {"wrap", file({}, "wrap", "", "void main() { game_main(); my_game_main(); }"),
         "// void main() {}\nvoid main (\n) { robian_main_1_; }",
         "// void main() {}\nvoid robian_main_2_();\nvoid main() { robian_main_2_(); my_game_main(); }\n"
         "void robian_main_2_() { robian_main_1_; }"},
        {"wrap both", file({}, "wrap", "", "W"), "#if A\nvoid main() {}\n#else\nvoid main(void) {}\n#endif",
         "#if A\nvoid robian_main_1_();\nW\nvoid robian_main_1_() {}\n#else\nvoid robian_main_1_();\nW\n"
         "void robian_main_1_() {}\n#endif"},
        {"no main", file({}, "wrap", "", "W"), "void main2() {} void main();", ""},
    };
    for (const Case& one : cases) {
        const Read read(one.plan);
        if (one.want == "refused") {
            if (read.error.empty()) return std::string("takes ") + one.what;
            continue;
        }
        if (!read.error.empty()) return std::string(one.what) + ": " + read.error;
        std::string source = one.from;
        const std::string by = changeSource({read.mod}, {}, 5, "fragment", source, note);
        const std::string& want = one.want.empty() ? one.from : one.want;
        if (source != want || by.empty() != one.want.empty()) return wrong(one.what, source, want);
    }
    // One edit that finds nothing takes the others back
    const Read two(Plan("m")
                       .block("file any", "patches/b.glsl")
                       .block("contains", "a")
                       .line("replace 1 1\na\nx")
                       .line("replace 1 1\nz\ny")
                       .end());
    std::string source = "a";
    if (!two.error.empty() || !changeSource({two.mod}, {}, 5, "fragment", source, note).empty() || source != "a")
        return "half of a file: " + source + two.error;
    if (!noted("m: patches/b.glsl fits gles 0000000000000005 fragment, which has no \"z\"")) return "no line about it";
    if (linesIn("ERROR: 0:12: 'x' : undeclared\n0:7(5): error 10:3 0:12") != std::vector<int>{12, 7})
        return "other lines of a message";
    // A search that goes back often ends in time
    const Read slow(file({}, "replace", "a $$x a $$y b", "c"));
    std::string many;
    for (int i = 0; i < 20000; ++i) many += "a ";
    changeSource({slow.mod}, {}, 5, "fragment", many, note);
    return "";
}

// Two mods for one shader.
std::string inOrder() {
    const auto mod = [](const Plan& plan) { return Read(plan.end()).mod; };
    const Mod a = mod(Plan("a").block("gles 1", "from a")), b = mod(Plan("b").block("gles 1", "from b")),
              c = mod(Plan("c").patch("any", {}, {"from", "FROM"}));
    const std::tuple<std::vector<Mod>, const char*, const char*> cases[] = {
        {{a, b}, "from a", "a"}, {{b, a}, "from b", "b"}, {{a, c}, "FROM a", "a, c"}, {{c, a}, "from a", "a"}};
    for (const auto& [mods, want, by] : cases) {
        std::string source = "from game";
        const std::string changed = changeSource(mods, {}, 1, "vertex", source, note);
        if (source != want || changed != by) return wrong(by, source + " by " + changed, want);
    }
    // Once, however many mods ask for it
    std::string source = "game";
    changeSource({mod(Plan("d").patch("any", {}, {"game", "#version 300 es\n#ifdef ROBIAN_SCENE\n#endif"})),
                  mod(Plan("e").patch("any", {}, {"#endif", "#endif // e"}))},
                 {}, 1, "vertex", source, note);
    if (source != "#version 300 es\n#define ROBIAN_SCENE 1\n#ifdef ROBIAN_SCENE\n#endif // e")
        return "ROBIAN_SCENE: " + source;
    if (!noted("already replaced by a") || !noted("replaces what c changed")) return "no line about the lost change";
    return "";
}

// ---- SPIR-V ----
uint32_t word(const char* text) {
    uint32_t value = 0;
    std::memcpy(&value, text, std::min<size_t>(std::strlen(text), 4));
    return value;
}
// A module of these instructions with one entry point (GLCompute "main" unless told otherwise).
std::vector<uint32_t> module(const std::vector<uint32_t>& instructions, uint32_t stage = 5) {
    std::vector<uint32_t> code{0x07230203, 0x00010000, 0, 100, 0, 5u << 16 | 15, stage, 1, word("main"), 0};
    code.insert(code.end(), instructions.begin(), instructions.end());
    return code;
}

std::string constants() {
    const uint32_t half = 0x3f000000, three = 0x40400000;
    // Ids 10 to 13: a bool, a float, an int and an int of another constant id.
    std::vector<uint32_t> code = module({4u << 16 | 71,
                                         10,
                                         1,
                                         0,
                                         4u << 16 | 71,
                                         11,
                                         1,
                                         1,
                                         4u << 16 | 71,
                                         12,
                                         1,
                                         2,
                                         4u << 16 | 71,
                                         13,
                                         1,
                                         9,
                                         2u << 16 | 20,
                                         2,
                                         3u << 16 | 22,
                                         3,
                                         32,
                                         4u << 16 | 21,
                                         4,
                                         32,
                                         1,
                                         3u << 16 | 48,
                                         2,
                                         10,
                                         4u << 16 | 50,
                                         3,
                                         11,
                                         half,
                                         4u << 16 | 50,
                                         4,
                                         12,
                                         5,
                                         4u << 16 | 50,
                                         4,
                                         13,
                                         5});
    const Read read(Plan("m")
                        .line("setting on toggle true 0 1")
                        .line("constant on 0")
                        .line("setting size float 0.5 0 9")
                        .line("constant size 1")
                        .line("setting steps int 5 -9 9")
                        .line("constant steps 2")
                        .block("spirv 2", bytesOf(code))
                        .end());
    if (!read.error.empty()) return read.error;
    const std::vector<uint32_t> given = module({});
    std::vector<uint32_t> out;
    if (changeSpirv({read.mod}, {}, 2, given.data(), given.size(), out, note) != "m") return "not replaced";
    if (out != code) return "its own defaults change it";
    changeSpirv({read.mod}, parseValues("m/on false;m/size 3;m/steps -2"), 2, given.data(), given.size(), out, note);
    std::vector<uint32_t> want = code;
    want[want.size() - 15 + 0] = 3u << 16 | 49;
    want[want.size() - 9] = three;
    want[want.size() - 5] = uint32_t(-2);
    if (out != want) return "other words than the chosen constants";
    if (!changeSpirv({read.mod}, {}, 3, given.data(), given.size(), out, note).empty()) return "another hash replaced";
    return "";
}

std::string entryPoints() {
    const std::vector<uint32_t> compute = module({}), fragment = module({}, 4);
    const Read read(Plan("m").block("spirv 2", bytesOf(fragment)).end());
    if (!read.error.empty()) return read.error;
    std::vector<uint32_t> out;
    if (!changeSpirv({read.mod}, {}, 2, compute.data(), compute.size(), out, note).empty())
        return "a fragment shader for a compute shader";
    if (!noted("lacks an entry point")) return "no line about it";
    // An instruction longer than the code, and one of no length.
    for (const uint32_t bad : {200u << 16 | 71, 71u}) {
        std::vector<uint32_t> code = compute;
        code.push_back(bad);
        if (Read(Plan("m").block("spirv 2", bytesOf(code)).end()).error.empty()) return "broken code taken";
    }
    return "";
}
}  // namespace

std::vector<Check> modChecks() {
    return {{"mod/reads-its-file", reads},
            {"mod/reads-the-apps-file", readsTheApps},
            {"mod/refuses-a-broken-file", refuses},
            {"mod/values", takesValues},
            {"mod/values-as-glsl", writesLiterals},
            {"mod/macros-after-the-version", addsDefines},
            {"mod/patches", patches},
            {"mod/edits-of-a-file", editsFiles},
            {"mod/order-of-two-mods", inOrder},
            {"mod/spirv-constants", constants},
            {"mod/spirv-entry-points", entryPoints}};
}

}  // namespace shadermods_test
