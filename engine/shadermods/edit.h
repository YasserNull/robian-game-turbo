#pragma once
// A file of a mod's patches/ folder: where it goes in a shader, by the shader's words. No driver calls here.
#include <string>
#include <utility>
#include <vector>

namespace robian::shader_mods {

using Captures = std::vector<std::pair<std::string, std::string>>;  // names and what they stand for

// GLSL to look for, word by word: spaces and line ends count nowhere, and a word only fits a whole word.
// $name is any one word, or the rest of one, and $$name any text within a statement. A name used twice is the same
// text twice.
class Pattern {
public:
    // False for one that says nothing, or that begins with a name.
    bool parse(const std::string& text);
    // The first place in |source| from |from| on: [begin, end). |captures| gets what the names are there.
    bool find(const std::string& source, size_t from, size_t& begin, size_t& end, Captures& captures) const;
    const std::string& text() const { return text_; }

private:
    struct Token {
        std::string text;  // as it stands there, and for a name what comes before it in the word
        std::string name;
        bool any = false;
    };
    bool match(const std::string& source, size_t at, size_t token, size_t& end, Captures& captures, int& steps) const;
    std::string text_;
    std::vector<Token> tokens_;
};

struct Edit {
    enum class Kind { Wrap, Replace, Before, After, BeforeMain, Start };
    Kind kind = Kind::Wrap;
    Pattern at;  // Replace, Before and After
    std::string text;
};
struct EditFile {
    std::string name;   // for the log
    std::string stage;  // "vertex", ..., or "any"
    std::vector<Pattern> contains, without;
    std::vector<Edit> edits;
};

// Does all of |file| in |source| or nothing. |missing| gets the text of an edit that found no place although the file
// fits.
bool applyFile(const EditFile& file, const std::string& stage, std::string& source, std::string& missing);

// Where a line can go in: after #version, which only comments may precede. npos when there is nothing but that line.
size_t afterVersion(const std::string& source);

// The app marks where the text of a mod's file begins in a shader: "//robian-line <file> <line>" stands before that
// line of it, "//robian-line" before what is the game's again. Says where line |line| (from 1) of |source| comes from,
// "" for the game's own.
std::string placeOf(const std::string& source, int line);
// The lines a driver's message is about, in the order it names them, each once.
std::vector<int> linesIn(const std::string& message);

}  // namespace robian::shader_mods
