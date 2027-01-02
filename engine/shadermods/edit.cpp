#include "edit.h"
#include <algorithm>
#include <cstdlib>

namespace robian::shader_mods {
namespace {

constexpr char kMark[] = "//robian-line";
constexpr size_t kLongest = 1000;  // of a $$name
constexpr int kSteps = 1000000;    // of one search. A pattern that goes back and forth more finds nothing

bool isSpace(char c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }
bool isWord(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'; }
size_t skipSpace(const std::string& text, size_t at) {
    while (at < text.size() && isSpace(text[at])) ++at;
    return at;
}
size_t wordEnd(const std::string& text, size_t at) {
    while (at < text.size() && isWord(text[at])) ++at;
    return at;
}

const std::string* known(const Captures& captures, const std::string& name) {
    for (const auto& [its, value] : captures)
        if (its == name) return &value;
    return nullptr;
}

// |source| with its comments blank, every other character where it was.
std::string withoutComments(std::string source) {
    for (size_t at = 0; at + 1 < source.size(); ++at) {
        if (source[at] != '/' || (source[at + 1] != '/' && source[at + 1] != '*')) continue;
        const bool line = source[at + 1] == '/';
        size_t end = line ? source.find('\n', at) : source.find("*/", at + 2);
        end = end == std::string::npos ? source.size() : end + (line ? 0 : 2);
        for (; at < end; ++at)
            if (source[at] != '\n') source[at] = ' ';
        --at;
    }
    return source;
}

// Every "void main()" with a body, [begin, end) of it without the brace. More than one where #if chooses.
std::vector<std::pair<size_t, size_t>> mains(const std::string& source) {
    static const Pattern kMains[] = {[] {
                                         Pattern one;
                                         one.parse("void main ( ) {");
                                         return one;
                                     }(),
                                     [] {
                                         Pattern one;
                                         one.parse("void main ( void ) {");
                                         return one;
                                     }()};
    const std::string code = withoutComments(source);
    std::vector<std::pair<size_t, size_t>> found;
    for (const Pattern& main : kMains) {
        Captures none;
        for (size_t from = 0, begin, end; main.find(code, from, begin, end, none); from = end)
            found.emplace_back(begin, code.rfind(')', end) + 1);
    }
    std::sort(found.begin(), found.end());
    return found;
}

// |text| with every whole word |word| as |with|.
std::string renamed(const std::string& text, const std::string& word, const std::string& with) {
    std::string out;
    for (size_t at = 0; at < text.size();) {
        const size_t end = isWord(text[at]) ? wordEnd(text, at) : at + 1;
        out += text.compare(at, end - at, word) == 0 ? with : text.substr(at, end - at);
        at = end;
    }
    return out;
}

// The names in a text to put in, as they were found.
std::string filled(const std::string& text, const Captures& captures) {
    std::string out;
    for (size_t at = 0; at < text.size();) {
        const size_t name = text[at] == '$' ? at + (text.compare(at, 2, "$$") == 0 ? 2 : 1) : 0;
        const size_t end = name ? wordEnd(text, name) : 0;
        const std::string* value = end > name ? known(captures, text.substr(name, end - name)) : nullptr;
        if (value) {
            out += *value;
            at = end;
        } else {
            out += text[at++];
        }
    }
    return out;
}

bool apply(const Edit& edit, std::string& source) {
    const std::string whole = "\n" + edit.text + "\n";
    switch (edit.kind) {
        case Edit::Kind::Start: {
            const size_t at = afterVersion(source);
            at == std::string::npos ? source += whole : source.insert(at, edit.text + "\n");
            return true;
        }
        case Edit::Kind::Wrap:
        case Edit::Kind::BeforeMain: {
            auto found = mains(source);
            if (found.empty()) return false;
            std::string name;
            for (int i = 1; name.empty() || source.find(name) != std::string::npos; ++i)
                name = "robian_main_" + std::to_string(i) + "_";
            const bool wraps = edit.kind == Edit::Kind::Wrap;
            const std::string text =
                wraps ? "void " + name + "();\n" + renamed(edit.text, "game_main", name) + "\n" : whole;
            for (; !found.empty(); found.pop_back()) {
                const auto [begin, end] = found.back();
                if (wraps) source.replace(begin, end - begin, "void " + name + "()");
                source.insert(begin, text);
            }
            return true;
        }
        case Edit::Kind::Before:
        case Edit::Kind::After: {
            size_t begin = 0, end = 0;
            Captures captures;
            if (!edit.at.find(source, 0, begin, end, captures)) return false;
            source.insert(edit.kind == Edit::Kind::Before ? begin : end, filled(whole, captures));
            return true;
        }
        case Edit::Kind::Replace: {
            size_t from = 0, begin = 0, end = 0;
            std::string out;
            for (Captures captures; edit.at.find(source, from, begin, end, captures); from = end)
                out += source.substr(from, begin - from) + filled(edit.text, captures);
            if (!from) return false;
            source = out + source.substr(from);
            return true;
        }
    }
    return false;
}

}  // namespace

bool Pattern::parse(const std::string& text) {
    text_ = text;
    tokens_.clear();
    for (size_t at = skipSpace(text, 0); at < text.size(); at = skipSpace(text, at)) {
        Token token;
        size_t end = std::max(wordEnd(text, at), at);
        token.text = text.substr(at, end - at);
        if (end < text.size() && text[end] == '$') {
            token.any = token.text.empty() && text.compare(end, 2, "$$") == 0;
            const size_t name = end + (token.any ? 2 : 1);
            end = wordEnd(text, name);
            token.name = text.substr(name, end - name);
            if (token.name.empty()) return false;
        } else if (token.text.empty()) {
            token.text = text[at];
            end = at + 1;
        }
        tokens_.push_back(std::move(token));
        at = end;
    }
    return !tokens_.empty() && !tokens_[0].text.empty() && !tokens_.back().any;
}

bool Pattern::match(const std::string& source, size_t at, size_t token, size_t& end, Captures& captures,
                    int& steps) const {
    for (; token < tokens_.size(); ++token) {
        const Token& one = tokens_[token];
        const size_t start = token ? skipSpace(source, at) : at;
        if (one.any) {
            const size_t limit = std::min(source.size(), start + kLongest);
            const size_t had = captures.size();
            for (size_t stop = start; stop <= limit && --steps > 0; ++stop) {
                // Not from the middle of a word, and without the spaces after it
                if (stop == start || !isSpace(source[stop - 1])) {
                    captures.emplace_back(one.name, source.substr(start, stop - start));
                    if (match(source, stop, token + 1, end, captures, steps)) return true;
                    captures.resize(had);
                }
                if (stop < source.size() && (source[stop] == ';' || source[stop] == '{' || source[stop] == '}')) break;
            }
            return false;
        }
        const bool word = !one.name.empty() || isWord(one.text[0]);
        if (source.compare(start, one.text.size(), one.text) != 0) return false;
        // A word begins where the one before it ends
        if (word && start > 0 && isWord(source[start - 1])) return false;
        at = start + one.text.size();
        if (!word) continue;
        const size_t stop = wordEnd(source, at);
        if (one.name.empty()) {
            if (stop != at) return false;
            continue;
        }
        if (stop == at) return false;
        const std::string value = source.substr(at, stop - at);
        const std::string* before = known(captures, one.name);
        if (before && *before != value) return false;
        if (!before) captures.emplace_back(one.name, value);
        at = stop;
    }
    end = at;
    return true;
}

bool Pattern::find(const std::string& source, size_t from, size_t& begin, size_t& end, Captures& captures) const {
    if (tokens_.empty()) return false;
    int steps = kSteps;
    for (begin = source.find(tokens_[0].text, from); begin != std::string::npos;
         begin = source.find(tokens_[0].text, begin + 1)) {
        captures.clear();
        if (match(source, begin, 0, end, captures, steps)) return true;
    }
    return false;
}

size_t afterVersion(const std::string& source) {
    size_t at = 0;
    for (;;) {
        at = source.find_first_not_of(" \t\r\n", at);
        if (at == std::string::npos) return 0;
        if (source.compare(at, 2, "//") == 0) {
            at = source.find('\n', at);
        } else if (source.compare(at, 2, "/*") == 0) {
            at = source.find("*/", at);
            if (at != std::string::npos) at += 2;
        } else {
            break;
        }
        if (at == std::string::npos) return 0;
    }
    if (source[at] != '#') return 0;
    const size_t word = source.find_first_not_of(" \t", at + 1);
    if (word == std::string::npos || source.compare(word, 7, "version") != 0) return 0;
    const size_t end = source.find('\n', word);
    return end == std::string::npos ? std::string::npos : end + 1;
}

bool applyFile(const EditFile& file, const std::string& stage, std::string& source, std::string& missing) {
    if (file.stage != "any" && file.stage != stage) return false;
    size_t begin, end;
    Captures captures;
    for (const Pattern& one : file.contains)
        if (!one.find(source, 0, begin, end, captures)) return false;
    for (const Pattern& one : file.without)
        if (one.find(source, 0, begin, end, captures)) return false;
    std::string changed = source;
    for (const Edit& edit : file.edits)
        if (!apply(edit, changed)) {
            missing = edit.at.text().empty() ? "void main()" : edit.at.text();
            return false;
        }
    if (changed == source) return false;
    source = std::move(changed);
    return true;
}

std::string placeOf(const std::string& source, int line) {
    size_t at = 0;
    std::string file;
    int its = 0;
    for (int now = 1; now < line; ++now) {
        const size_t end = source.find('\n', at);
        if (end == std::string::npos) return "";
        if (source.compare(at, sizeof(kMark) - 1, kMark) == 0) {
            const std::string mark = source.substr(at + sizeof(kMark) - 1, end - at - sizeof(kMark) + 1);
            const size_t space = mark.rfind(' ');
            file = space == std::string::npos || space == 0 ? "" : mark.substr(1, space - 1);
            its = file.empty() ? 0 : std::atoi(mark.c_str() + space + 1);
        } else {
            ++its;
        }
        at = end + 1;
    }
    return file.empty() ? "" : file + ":" + std::to_string(its);
}

// Drivers write "0:12", with the number of the text first and then the line: "ERROR: 0:12: ...", "0:12(5): error".
std::vector<int> linesIn(const std::string& message) {
    std::vector<int> found;
    for (size_t at = message.find("0:"); at != std::string::npos; at = message.find("0:", at + 1)) {
        if (at > 0 && isWord(message[at - 1])) continue;
        const int line = std::atoi(message.substr(at + 2, 9).c_str());
        if (line > 0 && std::find(found.begin(), found.end(), line) == found.end()) found.push_back(line);
    }
    return found;
}

}  // namespace robian::shader_mods
