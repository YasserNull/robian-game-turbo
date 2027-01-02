#include "settings.h"
#include <cmath>
#include "profile_config.h"
#include "launch_gate.h"
#include "cpu_file.h"
#include <sys/types.h>
#include "zygisk.hpp"
#include "log.h"
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <thread>
#include <string>
#include <poll.h>
#include <signal.h>
#include <sys/inotify.h>
#include <sys/socket.h>
#include <cstdlib>
#include <ctime>
#include <sys/system_properties.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/xattr.h>
#include <type_traits>
#include <utility>
#include <vector>
#include <unistd.h>

namespace game_module {
namespace {
constexpr uint32_t wireMagic = 0x52475419, fpsMagic = 0x52475446, protocol = 20;
Settings current;
std::string currentPackage;
std::string currentProfile;
struct Request {
    uint32_t magic = wireMagic, version = protocol, user = 0;
    char package[256]{};
};
struct Reply {
    uint32_t magic = wireMagic, version = protocol, configured = 0;
    uint32_t cpuInfoReady = 0, cpuInfoBytes = 0;
    uint32_t overrideBytes = 0;
    uint32_t profileBytes = 0;
    // 1: the companion keeps this connection open to publish frame counters.
    uint32_t keepOpen = 0;
    Settings value;
};
struct FpsMessage {
    uint32_t magic = fpsMagic;
    int32_t nativeFps = 0, generatedFps = 0, displayedFps = -1, frameTenths = 0;
    uint32_t pid = 0;
};
static_assert(std::is_trivially_copyable<Reply>::value && sizeof(Reply) <= 4096);
static_assert(std::is_trivially_copyable<FpsMessage>::value);
int fpsSocket = -1;
bool fpsViaFile = false;
uint32_t currentUser = 0;
std::mutex fpsMutex;
bool receive(int socket, void* buffer, size_t bytes, const char* phase) {
    auto* data = static_cast<char*>(buffer);
    size_t done = 0;
    while (done < bytes) {
        ssize_t n = read(socket, data + done, bytes - done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            int error = n < 0 ? errno : 0;
            MODULE_WARN(
                "[SettingsIPC] %s received=%zu/%zu errno=%d (%s)", phase, done, bytes, error,
                error ? std::strerror(error) : "peer closed; check companion loading and reboot after module updates");
            return false;
        }
        done += size_t(n);
    }
    return true;
}
bool sendAll(int socket, const void* buffer, size_t bytes, const char* phase) {
    auto* data = static_cast<const char*>(buffer);
    size_t done = 0;
    while (done < bytes) {
        ssize_t n = send(socket, data + done, bytes - done, MSG_NOSIGNAL);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            int error = n < 0 ? errno : 0;
            MODULE_WARN("[SettingsIPC] %s sent=%zu/%zu errno=%d (%s)", phase, done, bytes, error,
                        error ? std::strerror(error) : "zero-byte send");
            return false;
        }
        done += size_t(n);
    }
    return true;
}
void timeout(int socket) {
    timeval value{30, 0};
    if (setsockopt(socket, SOL_SOCKET, SO_RCVTIMEO, &value, sizeof(value)) < 0) {
        int error = errno;
        MODULE_WARN("[SettingsIPC] receive timeout setup errno=%d (%s)", error, std::strerror(error));
    }
    if (setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, &value, sizeof(value)) < 0) {
        int error = errno;
        MODULE_WARN("[SettingsIPC] send timeout setup errno=%d (%s)", error, std::strerror(error));
    }
}
std::string profileDirectory(const Request& request) {
    std::string directory = request.user == 0 ? "/data/data/" : "/data/user/" + std::to_string(request.user) + "/";
    return directory + "com.yassernull.robiangameturbo/files/config/";
}
// The line of |key| in the app's profile as it is written there.
std::string profileLine(const std::string& profile, const std::string& key) {
    for (size_t line = 0; line < profile.size();) {
        const size_t end = std::min(profile.find('\n', line), profile.size());
        if (profile.compare(line, key.size() + 1, key + "=") == 0)
            return profile.substr(line + key.size() + 1, end - line - key.size() - 1);
        line = end + 1;
    }
    return {};
}
bool profileSetsSocModel(const std::string& profile) {
    static constexpr char key[] = "prop>ro.soc.model=";
    for (size_t line = 0; line < profile.size();) {
        size_t end = profile.find('\n', line);
        if (end == std::string::npos) end = profile.size();
        if (profile.compare(line, sizeof(key) - 1, key) == 0) {
            for (size_t i = line + sizeof(key) - 1; i < end; ++i)
                if (profile[i] != ' ' && profile[i] != '\t' && profile[i] != '\r') return true;
            return false;
        }
        line = end + 1;
    }
    return false;
}
Reply readProfile(const Request& request, std::string& cpuContent, std::string& overrideContent, std::string& profile) {
    Reply reply;
    std::string package(request.package);
    if (request.user > 21474 || !validPackage(package)) return reply;
    std::string directory = profileDirectory(request);
    int error = 0;
    if (!readProperties(directory + package, profile, &error)) {
        if (error != ENOENT && error != ENOTDIR)
            MODULE_WARN("[SettingsFile] path=%s%s errno=%d (%s)", directory.c_str(), package.c_str(), error,
                        std::strerror(error));
        return reply;
    }
    Settings parsed;
    robian::device::Config rules;
    parseProperties(profile, parsed, &rules);
    if (!parsed.autoStart && !openedByApp(directory, package)) {
        MODULE_INFO("[Settings] %s was not opened from the app and its Auto start is off", package.c_str());
        return reply;
    }
    // The CPU model chosen in the app: same rule as the virtual environment
    // (a SoC model in the profile and a non-empty cpuinfo_<package> beside it).
    parsed.cpuFile = 0;
    if (profileSetsSocModel(profile)) {
        if (cpu::readPath(directory + "cpuinfo_" + package, cpuContent))
            parsed.cpuFile = 1;
        else
            MODULE_INFO("[CpuFile] %s sets ro.soc.model but %scpuinfo_%s is missing or empty; /proc/cpuinfo unchanged",
                        package.c_str(), directory.c_str(), package.c_str());
    }
    reply.configured = 1;
    reply.value = parsed;
    overrideContent = robian::device::encode(rules);
    reply.overrideBytes = uint32_t(overrideContent.size());
    reply.profileBytes = uint32_t(profile.size());
    // The companion keeps the connection while the game runs: it opens the
    // app's floating controls, follows the game's visibility and relays the
    // frame counters.
    reply.keepOpen = 1;
    if (parsed.cpuFile) {
        reply.cpuInfoReady = 1;
        reply.cpuInfoBytes = uint32_t(cpuContent.size());
    }
    return reply;
}
// Writes a small file into the app's config directory. The companion is root,
// so the file is handed to the app's user and SELinux label.
bool writeAppFile(const std::string& directory, const std::string& name, const char* text, size_t length) {
    const std::string path = directory + name, temporary = path + ".tmp";
    int file = open(temporary.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (file < 0) return false;
    struct stat info {};
    char label[256];
    ssize_t labelBytes = getxattr(directory.c_str(), "security.selinux", label, sizeof(label));
    size_t written = 0;
    for (ssize_t n; written < length; written += size_t(n))
        if ((n = write(file, text + written, length - written)) <= 0) break;
    bool ok = written == length;
    if (ok && stat(directory.c_str(), &info) == 0) ok = fchown(file, info.st_uid, info.st_gid) == 0;
    if (ok && labelBytes > 0) fsetxattr(file, "security.selinux", label, size_t(labelBytes), 0);
    close(file);
    if (ok && rename(temporary.c_str(), path.c_str()) == 0) return true;
    const int error = errno;
    unlink(temporary.c_str());
    errno = error;
    return false;
}
// The content of a file no larger than |most|.
bool readWhole(const std::string& path, size_t most, std::string& content) {
    const int file = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (file < 0) return false;
    struct stat info {};
    bool ok = fstat(file, &info) == 0;
    if (ok && (!S_ISREG(info.st_mode) || size_t(info.st_size) > most)) {
        errno = EFBIG;
        ok = false;
    }
    if (ok) content.resize(size_t(info.st_size));
    for (size_t done = 0; ok && done < content.size();) {
        const ssize_t n = read(file, &content[done], content.size() - done);
        ok = n > 0;
        if (ok) done += size_t(n);
    }
    const int error = errno;
    close(file);
    errno = error;
    return ok;
}
// <profile>.fps.<pid>, read by the app's floating counter.
void writeFps(const std::string& directory, const std::string& package, const FpsMessage& message) {
    char text[96];
    int length = std::snprintf(text, sizeof(text), "%d %d %d %d\n", message.nativeFps, message.generatedFps,
                               message.frameTenths, message.displayedFps);
    if (length > 0) writeAppFile(directory, package + ".fps." + std::to_string(message.pid), text, size_t(length));
}
// The game is on screen when Android ranks it foreground or visible
// (oom_score_adj 0..100). Only root can read another app's /proc entry.
bool gameVisible(uint32_t pid) {
    char path[48], text[16]{};
    std::snprintf(path, sizeof(path), "/proc/%u/oom_score_adj", pid);
    int file = open(path, O_RDONLY | O_CLOEXEC);
    if (file < 0) return false;
    ssize_t n = read(file, text, sizeof(text) - 1);
    close(file);
    int adjust = 1000;
    return n > 0 && std::sscanf(text, "%d", &adjust) == 1 && adjust <= 100;
}
// Opens the app's floating controls for this game, even when the app is not
// running: root may start its overlay service as a foreground service.
void startOverlay(const Request& request) {
    char sdkText[PROP_VALUE_MAX]{};
    __system_property_get("ro.build.version.sdk", sdkText);
    const char* command = std::atoi(sdkText) >= 26 ? "start-foreground-service" : "startservice";
    const std::string user = std::to_string(request.user);
    const char* component =
        "com.yassernull.robiangameturbo/com.yassernull.robiangameturbo.services.VirtualOverlayService";
    pid_t child = fork();
    if (child == 0) {
        if (fork() == 0) {
            setsid();
            int null = open("/dev/null", O_RDWR);
            if (null >= 0) {
                dup2(null, 0);
                dup2(null, 1);
                dup2(null, 2);
            }
            execl("/system/bin/am", "am", command, "--user", user.c_str(), "-n", component, "--es", "game",
                  request.package, static_cast<char*>(nullptr));
            _exit(127);
        }
        _exit(0);
    }
    if (child > 0)
        waitpid(child, nullptr, 0);
    else
        MODULE_WARN("[Overlay] cannot start the floating controls for %s errno=%d", request.package, errno);
}
// Path where a game writes its counters when SELinux does not let it write to
// this socket. The game owns its data directory; the companion is root.
std::string gameFpsPath(uint32_t user, const std::string& package, uint32_t pid) {
    return "/data/user/" + std::to_string(user) + "/" + package + "/.robian_fps." + std::to_string(pid);
}
// The game's own data directory: the companion drops live profile updates here,
// where the game (an ordinary app) can read them. Includes the trailing slash.
std::string gameDataDirectory(uint32_t user, const std::string& package) {
    return "/data/user/" + std::to_string(user) + "/" + package + "/";
}
constexpr char liveProfileName[] = ".robian_profile";
// The files of the turned-on shader mods, which the game cannot read in the app's folder either: the
// engine reads them there as it starts (Host::shaderMods in engine_host.cpp).
constexpr size_t maxShaderModBytes = 64 * 1024 * 1024;
std::vector<std::string> giveShaderMods(const Request& request, const std::string& profile) {
    std::vector<std::string> given;
    const std::string from = profileDirectory(request) + "shaders/" + request.package + "/plans/";
    const std::string to = gameDataDirectory(request.user, request.package);
    const std::string mods = profileLine(profile, "VIRTUAL_SHADER_MODS");
    for (size_t at = 0; at < mods.size();) {
        const size_t end = std::min(mods.find(';', at), mods.size());
        const std::string id = mods.substr(at, end - at);
        at = end + 1;
        // It becomes a file's name in two places.
        if (id.empty() || id.size() > 64 || id[0] == '.' ||
            id.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789._-") != std::string::npos)
            continue;
        std::string content;
        if (!readWhole(from + id, maxShaderModBytes, content)) {
            MODULE_WARN("[Shaders] %s: cannot read %s%s errno=%d (%s)", request.package, from.c_str(), id.c_str(),
                        errno, std::strerror(errno));
            continue;
        }
        const std::string name = shaderModFile + id;
        if (!writeAppFile(to, name, content.data(), content.size())) {
            MODULE_WARN("[Shaders] %s: cannot write %s%s errno=%d (%s)", request.package, to.c_str(), name.c_str(),
                        errno, std::strerror(errno));
            continue;
        }
        given.push_back(to + name);
    }
    return given;
}
// The picture of the game the app's menu asks for: the request goes to the game's data
// directory, the answer back (GamePicture.java).
constexpr size_t maxPictureBytes = 256 * 1024;
bool moveSmallFile(const std::string& from, const std::string& toDirectory, const std::string& toName) {
    // The game's file is not trusted: no links, a regular file, no more than a picture takes.
    int file = open(from.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (file < 0) return false;
    struct stat info {};
    std::string content;
    if (fstat(file, &info) == 0 && S_ISREG(info.st_mode) && info.st_size > 0 &&
        size_t(info.st_size) <= maxPictureBytes) {
        content.resize(size_t(info.st_size));
        ssize_t n = read(file, content.data(), content.size());
        content.resize(n > 0 ? size_t(n) : 0);
    }
    close(file);
    unlink(from.c_str());
    if (content.empty()) return false;
    writeAppFile(toDirectory, toName, content.data(), content.size());
    return true;
}
void relayPicture(int notices, const std::string& appDirectory, const std::string& gameDirectory,
                  const std::string& appName) {
    alignas(inotify_event) char buffer[4096];
    bool asked = false, answered = false;
    for (ssize_t n; (n = read(notices, buffer, sizeof(buffer))) > 0;)
        for (char* at = buffer; at < buffer + n;) {
            const auto* event = reinterpret_cast<const inotify_event*>(at);
            at += sizeof(inotify_event) + event->len;
            if (event->len == 0) continue;
            asked |= appName + ".ask" == event->name;
            answered |= std::strcmp(pictureName, event->name) == 0;
        }
    if (asked) moveSmallFile(appDirectory + appName + ".ask", gameDirectory, std::string(pictureName) + ".ask");
    if (answered) moveSmallFile(gameDirectory + pictureName, appDirectory, appName);
}
struct FileStamp {
    int64_t seconds = 0, nanoseconds = 0, size = -1, inode = 0;
    bool operator==(const FileStamp& other) const {
        return seconds == other.seconds && nanoseconds == other.nanoseconds && size == other.size &&
               inode == other.inode;
    }
    bool operator!=(const FileStamp& other) const { return !(*this == other); }
};
bool stampOf(const std::string& path, FileStamp& stamp) {
    struct stat info {};
    if (stat(path.c_str(), &info) != 0 || !S_ISREG(info.st_mode)) return false;
    stamp = {int64_t(info.st_mtim.tv_sec), int64_t(info.st_mtim.tv_nsec), int64_t(info.st_size), int64_t(info.st_ino)};
    return true;
}
// True when the file was last written long enough ago that a writer that
// truncates and rewrites it (the app does) has finished.
bool settled(const FileStamp& stamp) {
    timespec now{};
    clock_gettime(CLOCK_REALTIME, &now);
    const int64_t ageNs =
        (int64_t(now.tv_sec) - stamp.seconds) * 1000000000LL + (int64_t(now.tv_nsec) - stamp.nanoseconds);
    return ageNs >= 80000000LL;
}
bool readGameFps(const std::string& path, FpsMessage& message) {
    int file = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (file < 0) return false;
    char text[96]{};
    ssize_t n = read(file, text, sizeof(text) - 1);
    close(file);
    message.frameTenths = 0;
    // native generated displayed [frameTenths]
    return n > 0 && std::sscanf(text, "%d %d %d %d", &message.nativeFps, &message.generatedFps, &message.displayedFps,
                                &message.frameTenths) >= 3;
}
void servePublisher(int socket, const Request& request) {
    const std::string directory = profileDirectory(request), package(request.package);
    ucred peer{};
    socklen_t peerSize = sizeof(peer);
    const uint32_t gamePid =
        getsockopt(socket, SOL_SOCKET, SO_PEERCRED, &peer, &peerSize) == 0 ? uint32_t(peer.pid) : 0;
    const std::string gameFile = gamePid ? gameFpsPath(request.user, package, gamePid) : std::string();
    uint32_t lastPid = 0;
    FpsMessage message;
    const std::string visibleName = package + ".visible." + std::to_string(gamePid);
    const std::string profilePath = directory + package, gameDirectory = gameDataDirectory(request.user, package);
    FileStamp profileStamp;
    const bool watching = stampOf(profilePath, profileStamp);
    int64_t visibilityAt = 0;
    const std::string appPicture = package + ".picture.0";
    const int notices = gamePid ? inotify_init1(IN_CLOEXEC | IN_NONBLOCK) : -1;
    if (notices >= 0) {
        inotify_add_watch(notices, directory.c_str(), IN_MOVED_TO);
        inotify_add_watch(notices, gameDirectory.c_str(), IN_MOVED_TO);
    }
    if (gamePid) startOverlay(request);
    for (;;) {
        timespec clock{};
        clock_gettime(CLOCK_MONOTONIC, &clock);
        const int64_t now = int64_t(clock.tv_sec) * 1000 + clock.tv_nsec / 1000000;
        if (gamePid && now - visibilityAt >= 1000) {
            visibilityAt = now;
            const char* state = gameVisible(gamePid) ? "1\n" : "0\n";
            writeAppFile(directory, visibleName, state, 2);
        }
        // Settings changed in the app reach the running game within a fraction of
        // a second: the new profile text goes to a file in the game's data directory.
        FileStamp changed;
        if (gamePid && watching && stampOf(profilePath, changed) && changed != profileStamp && settled(changed)) {
            std::string text;
            if (readProperties(profilePath, text) && !text.empty() && text.size() <= kMaxProfileBytes) {
                writeAppFile(gameDirectory, liveProfileName, text.data(), text.size());
                MODULE_INFO("[Settings] live update for %s pid=%u bytes=%zu", package.c_str(), gamePid, text.size());
            }
            profileStamp = changed;
        }
        // poll skips a descriptor below 0.
        pollfd descriptors[2] = {{socket, POLLIN, 0}, {notices, POLLIN, 0}};
        int ready = poll(descriptors, 2, 250);
        if (ready < 0 && errno == EINTR) continue;
        if (ready < 0) break;
        if (descriptors[1].revents & POLLIN) {
            relayPicture(notices, directory, gameDirectory, appPicture);
            if (!descriptors[0].revents) continue;
        }
        if (ready > 0) {
            // A message, or the game closed the connection (it exited).
            char* data = reinterpret_cast<char*>(&message);
            size_t done = 0;
            while (done < sizeof(message)) {
                ssize_t n = read(socket, data + done, sizeof(message) - done);
                if (n < 0 && errno == EINTR) continue;
                if (n <= 0) break;
                done += size_t(n);
            }
            if (done != sizeof(message) || message.magic != fpsMagic) break;
        } else {
            if (gamePid && kill(pid_t(gamePid), 0) != 0 && errno == ESRCH) break;
            if (gameFile.empty() || !readGameFps(gameFile, message)) continue;
            message.pid = gamePid;
        }
        lastPid = message.pid;
        writeFps(directory, package, message);
    }
    if (lastPid) unlink((directory + package + ".fps." + std::to_string(lastPid)).c_str());
    if (!gameFile.empty()) unlink(gameFile.c_str());
    if (notices >= 0) close(notices);
    if (gamePid) {
        unlink((gameDirectory + pictureName).c_str());
        unlink((gameDirectory + pictureName + ".ask").c_str());
        unlink((directory + visibleName).c_str());
        unlink((gameDirectory + liveProfileName).c_str());
    }
}
// The answer, then the frame counters and live settings for as long as the game runs.
void serveReply(int socket, const Request& request, const Reply& reply, const std::string& cpuContent,
                const std::string& overrideContent, const std::string& profile) {
    if (!sendAll(socket, &reply, sizeof(reply), "companion reply")) return;
    if (reply.cpuInfoBytes && !sendAll(socket, cpuContent.data(), cpuContent.size(), "companion cpuinfo")) return;
    if (reply.overrideBytes && !sendAll(socket, overrideContent.data(), overrideContent.size(), "companion overrides"))
        return;
    if (reply.profileBytes && !sendAll(socket, profile.data(), profile.size(), "companion profile")) return;
    if (reply.keepOpen) servePublisher(socket, request);
}
}  // namespace
const Settings& settings() { return current; }
const std::string& profileText() { return currentProfile; }
const char* packageName() { return currentPackage.c_str(); }
void settingsCompanion(int socket) {
    static std::atomic<bool> announced{false};
    if (!announced.exchange(true))
        MODULE_INFO("[SettingsCompanion] online protocol=%u requestBytes=%zu replyBytes=%zu", protocol, sizeof(Request),
                    sizeof(Reply));
    timeout(socket);
    Request request;
    if (!receive(socket, &request, sizeof(request), "companion request")) return;
    if (request.magic != wireMagic || request.version != protocol ||
        !std::memchr(request.package, 0, sizeof(request.package))) {
        MODULE_WARN("[SettingsIPC] invalid request magic=0x%x protocol=%u; reboot after updating the module",
                    request.magic, request.version);
        return;
    }
    std::string cpuContent, overrideContent, profile;
    Reply reply = readProfile(request, cpuContent, overrideContent, profile);
    // A live update left by an earlier run must not be applied to this one.
    if (reply.configured) unlink((gameDataDirectory(request.user, request.package) + liveProfileName).c_str());
    // The game waits for the reply, so the files are there when its engine starts.
    const std::vector<std::string> shaderMods =
        reply.configured ? giveShaderMods(request, profile) : std::vector<std::string>();
    serveReply(socket, request, reply, cpuContent, overrideContent, profile);
    for (const std::string& file : shaderMods) unlink(file.c_str());
}
void publishFps(int nativeFps, int generatedFps, int displayedFps, int frameTenths) {
    std::lock_guard<std::mutex> lock(fpsMutex);
    if (fpsSocket < 0) return;
    if (!fpsViaFile) {
        FpsMessage message;
        message.nativeFps = nativeFps;
        message.generatedFps = generatedFps;
        message.displayedFps = displayedFps;
        message.frameTenths = frameTenths;
        message.pid = uint32_t(getpid());
        ssize_t sent = send(fpsSocket, &message, sizeof(message), MSG_NOSIGNAL | MSG_DONTWAIT);
        if (sent == ssize_t(sizeof(message))) return;
        int error = errno;
        if (sent >= 0 || (error != EACCES && error != EPERM)) {
            if (sent < 0 && (error == EAGAIN || error == EWOULDBLOCK)) return;  // companion busy; skip this sample
            close(fpsSocket);
            fpsSocket = -1;
            return;
        }
        // SELinux refuses the app's writes to this socket: write a file in the
        // game's own data directory and let the companion pick it up. The
        // socket stays open so the companion sees when the game exits.
        MODULE_INFO("[SettingsIPC] fps socket refused (%s); publishing through the game's data directory",
                    std::strerror(error));
        fpsViaFile = true;
    }
    const std::string path = gameFpsPath(currentUser, currentPackage, uint32_t(getpid())), temporary = path + ".tmp";
    char text[96];
    int length = std::snprintf(text, sizeof(text), "%d %d %d %d\n", nativeFps, generatedFps, displayedFps, frameTenths);
    int file = open(temporary.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (file < 0) return;
    bool ok = length > 0 && write(file, text, size_t(length)) == length;
    close(file);
    if (ok)
        rename(temporary.c_str(), path.c_str());
    else
        unlink(temporary.c_str());
}
void watchLiveProfile(void (*apply)(const std::string& text)) {
    if (!apply || currentPackage.empty()) return;
    const std::string path = gameDataDirectory(currentUser, currentPackage) + liveProfileName;
    std::thread([apply, path] {
        FileStamp last;
        stampOf(path, last);
        for (;;) {
            timespec pause{0, 250000000};
            nanosleep(&pause, nullptr);
            FileStamp now;
            if (!stampOf(path, now) || now == last) continue;
            std::string text;
            int file = open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
            if (file >= 0) {
                char buffer[4096];
                ssize_t n;
                while ((n = read(file, buffer, sizeof(buffer))) > 0 && text.size() <= kMaxProfileBytes)
                    text.append(buffer, size_t(n));
                close(file);
            }
            last = now;
            if (text.empty() || text.size() > kMaxProfileBytes) continue;
            apply(text);
            MODULE_INFO("[Settings] live update applied bytes=%zu", text.size());
        }
    }).detach();
}
const char appPackage[] = "com.yassernull.robiangameturbo";
static bool answered = false;
bool companionAnswered() {
    return answered;
}
bool loadSettings(zygisk::Api* api, const char* package, uint32_t uid) {
    answered = false;
    current = {};
    currentPackage = package ? package : "";
    currentProfile.clear();
    cpu::setContent({});
    robian::device::setConfig({});
    if (!validPackage(currentPackage)) return false;
    Request request;
    request.user = uid / 100000;
    currentUser = request.user;
    std::memcpy(request.package, currentPackage.c_str(), currentPackage.size() + 1);
    errno = 0;
    int socket = api->connectCompanion();
    int connectionError = errno;
    Reply reply;
    std::string cpuContent, overrideContent, profile;
    robian::device::Config rules;
    bool valid = false, keep = false;
    if (socket >= 0) {
        timeout(socket);
        valid = sendAll(socket, &request, sizeof(request), "app request") &&
                receive(socket, &reply, sizeof(uint32_t) * 2, "app reply header");
        if (valid && (reply.magic != wireMagic || reply.version != protocol)) {
            MODULE_WARN(
                "[SettingsIPC] incompatible companion magic=0x%x protocol=%u expected=0x%x/%u; reboot after updating the module",
                reply.magic, reply.version, wireMagic, protocol);
            valid = false;
        }
        if (valid)
            valid = receive(socket, reinterpret_cast<char*>(&reply) + sizeof(uint32_t) * 2,
                            sizeof(reply) - sizeof(uint32_t) * 2, "app reply body");
        if (valid && (reply.keepOpen > 1 || reply.cpuInfoReady > 1 || reply.cpuInfoBytes > cpu::maxContentBytes ||
                      reply.profileBytes > kMaxProfileBytes || (reply.profileBytes && reply.configured != 1) ||
                      reply.overrideBytes > robian::device::maxWireBytes ||
                      (reply.overrideBytes && reply.configured != 1) || (!reply.cpuInfoReady && reply.cpuInfoBytes) ||
                      (reply.cpuInfoReady && (reply.configured != 1 || reply.value.cpuFile != 1)))) {
            MODULE_WARN("[SettingsIPC] invalid payload cpuReady=%u cpuBytes=%u overrideBytes=%u profileBytes=%u",
                        reply.cpuInfoReady, reply.cpuInfoBytes, reply.overrideBytes, reply.profileBytes);
            valid = false;
        }
        if (valid && reply.cpuInfoBytes) {
            cpuContent.resize(reply.cpuInfoBytes);
            valid = receive(socket, cpuContent.data(), cpuContent.size(), "app cpuinfo");
        }
        if (valid && reply.overrideBytes) {
            overrideContent.resize(reply.overrideBytes);
            valid = receive(socket, overrideContent.data(), overrideContent.size(), "app overrides") &&
                    robian::device::decode(overrideContent, rules);
            if (!valid) MODULE_WARN("[SettingsIPC] override payload unavailable or invalid");
        }
        if (valid && reply.profileBytes) {
            profile.resize(reply.profileBytes);
            valid = receive(socket, profile.data(), profile.size(), "app profile");
        }
        keep = valid && reply.configured && reply.keepOpen == 1;
        if (keep) {
            // The socket outlives specialization so the engine can publish counters.
            timeval send{0, 50000};
            setsockopt(socket, SOL_SOCKET, SO_SNDTIMEO, &send, sizeof(send));
            keep = api->exemptFd(socket);
        }
        if (keep) {
            std::lock_guard<std::mutex> lock(fpsMutex);
            fpsSocket = socket;
        } else
            close(socket);
    } else {
        MODULE_WARN("[SettingsIPC] connectCompanion failed package=%s errno=%d (%s)", currentPackage.c_str(),
                    connectionError,
                    connectionError ? std::strerror(connectionError)
                                    : "API returned no descriptor; inspect Zygisk companion startup logs");
    }
    if (valid && (reply.configured > 1 || reply.value.cpuFile > 1)) {
        MODULE_WARN("[SettingsIPC] invalid reply configured=%u", reply.configured);
        valid = false;
    }
    if (!valid) {
        MODULE_WARN("[Settings] profile lookup failed for %s; no hooks installed", currentPackage.c_str());
        return false;
    }
    answered = true;
    if (!reply.configured) return false;
    current = reply.value;
    currentProfile = std::move(profile);
    cpu::setContent(std::move(cpuContent), reply.cpuInfoReady == 1);
    robian::device::setConfig(std::move(rules));
    MODULE_INFO("[Settings] package=%s cpuinfo=%s profileBytes=%zu", packageName(),
                current.cpuFile ? "app" : "original", currentProfile.size());
    if (!robian::device::config().empty())
        MODULE_INFO(
            "[Overrides] loaded prop=%zu system=%zu global=%zu secure=%zu",
            robian::device::count(robian::device::Kind::Property), robian::device::count(robian::device::Kind::System),
            robian::device::count(robian::device::Kind::Global), robian::device::count(robian::device::Kind::Secure));
    return true;
}
}  // namespace game_module
