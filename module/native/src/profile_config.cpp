#include "profile_config.h"
#include "log.h"
#include <algorithm>
#include <cerrno>
#include <cctype>
#include <cstring>
#include <cmath>
#include <cstdlib>
#include <fcntl.h>
#include <sstream>
#include <sys/stat.h>
#include <unistd.h>

namespace game_module {
namespace {
std::string trim(const std::string& value) {
    auto first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return {};
    return value.substr(first, value.find_last_not_of(" \t\r\n") - first + 1);
}
bool boolean(std::string value, uint32_t& out) {
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char c) { return char(std::tolower(c)); });
    if (value == "true" || value == "1") {
        out = 1;
        return true;
    }
    if (value == "false" || value == "0") {
        out = 0;
        return true;
    }
    return false;
}
}  // namespace
bool validPackage(const std::string& package) {
    if (package.empty() || package.size() > 255 || package.front() == '.' || package.back() == '.' ||
        package.find("..") != std::string::npos)
        return false;
    bool dot = false;
    for (unsigned char c : package) {
        if (c == '.')
            dot = true;
        else if (!std::isalnum(c) && c != '_')
            return false;
    }
    return dot;
}
bool readProperties(const std::string& path, std::string& out, int* error) {
    out.clear();
    if (error) *error = 0;
    int file = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (file < 0) {
        if (error) *error = errno;
        return false;
    }
    struct stat st {};
    int failure = fstat(file, &st)                        ? errno
                  : !S_ISREG(st.st_mode)                  ? EINVAL
                  : size_t(st.st_size) > kMaxProfileBytes ? EFBIG
                                                          : 0;
    if (failure) {
        if (error) *error = failure;
        close(file);
        return false;
    }
    char bytes[512];
    for (;;) {
        ssize_t n = read(file, bytes, sizeof(bytes));
        if (n < 0 && errno == EINTR) continue;
        if (n < 0 || out.size() + size_t(n) > kMaxProfileBytes) {
            if (error) *error = n < 0 ? errno : EFBIG;
            close(file);
            out.clear();
            return false;
        }
        if (!n) break;
        out.append(bytes, size_t(n));
    }
    close(file);
    if (out.compare(0, 3, "\xef\xbb\xbf") == 0) out.erase(0, 3);
    return true;
}
void parseProperties(const std::string& content, Settings& s, robian::device::Config* rules) {
    std::istringstream stream(content);
    std::string line;
    while (std::getline(stream, line)) {
        if (rules && robian::device::parseLine(line, *rules)) continue;
        line = trim(line.substr(0, line.find('#')));
        auto equal = line.find('=');
        if (equal == std::string::npos) continue;
        auto key = trim(line.substr(0, equal));
        auto value = trim(line.substr(equal + 1));
        std::transform(key.begin(), key.end(), key.begin(), [](unsigned char c) { return char(std::toupper(c)); });
        if (value.size() >= 2 &&
            ((value.front() == '"' && value.back() == '"') || (value.front() == '\'' && value.back() == '\'')))
            value = value.substr(1, value.size() - 2);
        uint32_t on = 0;
        if (key != "AUTO_START") continue;
        if (!boolean(value, on)) MODULE_WARN("[Settings] invalid %s; it stays off", key.c_str());
        s.autoStart = on;
    }
}
}  // namespace game_module
