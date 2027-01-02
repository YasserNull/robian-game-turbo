#include "SandboxPaths.h"
#include "Dobby/dobby.h"
#include "engine/screen.h"

#include <android/log.h>
#include <atomic>
#include <cerrno>
#include <climits>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <type_traits>
#include <vector>
#include <sys/stat.h>
#include <sys/statfs.h>
#include <sys/statvfs.h>
#include <unistd.h>

namespace {
struct PathRedirect {
    std::string source;
    std::string destination;
};

std::mutex redirectMutex;
std::vector<PathRedirect> redirects;
std::once_flag hooksOnce;
std::atomic<int> mappedCalls{0};

const char* mapped(const char* path, std::string& storage, const char* operation) {
    if (path == nullptr) return path;
    std::lock_guard<std::mutex> lock(redirectMutex);
    const PathRedirect* best = nullptr;
    for (const PathRedirect& redirect : redirects) {
        const std::size_t length = redirect.source.size();
        if (std::strncmp(path, redirect.source.c_str(), length) != 0 ||
            (path[length] != '\0' && path[length] != '/')) continue;
        if (best == nullptr || length > best->source.size()) best = &redirect;
    }
    if (best == nullptr) return path;
    storage.assign(best->destination);
    storage.append(path + best->source.size());
    if (mappedCalls.fetch_add(1) < 12)
        __android_log_print(ANDROID_LOG_INFO, "VirtualPathRedirect", "%s %s -> %s",
                            operation, path, storage.c_str());
    return storage.c_str();
}

// Failed file operations are what the sandbox changes most often for a game
// (a redirect without the file, a folder the host cannot reach), and a game
// rarely reports them. Each failed path is logged once, with its errno: every
// failure on a redirected path, and permission errors on any path. Missing files
// only read have a limit of their own: a game probes for hundreds in its first
// seconds, which used up the whole log before the failure that mattered. One
// that was to be written is not a probe.
std::mutex failureMutex;
std::set<std::string> failedPaths;
int missingReported = 0;
std::set<std::string> failedSizes;
void reportFailure(const char* operation, const char* path, const char* resolved, int error,
                   bool writing = false) {
    if (!path) return;
    const bool redirected = resolved != path;
    if (!redirected && error != EACCES && error != EPERM && error != EROFS) return;
    // A missing file is the usual answer to an existence check.
    if (error == ENOENT && (!std::strcmp(operation, "stat") || !std::strcmp(operation, "lstat") ||
                            !std::strcmp(operation, "fstatat") || !std::strcmp(operation, "access"))) return;
    {
        std::lock_guard<std::mutex> lock(failureMutex);
        const bool missing = error == ENOENT && !writing;
        const int reported = missing ? missingReported
                                     : static_cast<int>(failedPaths.size()) - missingReported;
        if (reported >= (missing ? 128 : 512) ||
            !failedPaths.insert(std::string(operation) + path).second) return;
        if (missing) ++missingReported;
    }
    __android_log_print(ANDROID_LOG_WARN, "VirtualPathFailure", "%s %s%s%s failed: %s (errno %d)", operation, path,
                        redirected ? " -> " : "", redirected ? resolved : "", strerror(error), error);
}
// Reports |result| when it is a failure (-1 or null) and passes it through
// with errno unchanged.
template<class Result>
Result checked(const char* operation, const char* path, const char* resolved, Result result,
               bool writing = false) {
    bool failed;
    if constexpr (std::is_pointer<Result>::value) failed = result == nullptr;
    else failed = result == -1;
    if (failed) {
        const int error = errno;
        reportFailure(operation, path, resolved, error, writing);
        errno = error;
    }
    return result;
}

int (*originalMkdir)(const char*, mode_t) = nullptr;
int (*originalMkdirAt)(int, const char*, mode_t) = nullptr;
int (*originalOpen)(const char*, int, ...) = nullptr;
int (*originalOpen64)(const char*, int, ...) = nullptr;
int (*originalOpenAt)(int, const char*, int, ...) = nullptr;
int (*originalOpenAt64)(int, const char*, int, ...) = nullptr;
int (*originalOpen2)(const char*, int) = nullptr;
int (*originalOpenAt2)(int, const char*, int) = nullptr;
int (*originalStat)(const char*, struct stat*) = nullptr;
int (*originalLstat)(const char*, struct stat*) = nullptr;
int (*originalFstatAt)(int, const char*, struct stat*, int) = nullptr;
int (*originalAccess)(const char*, int) = nullptr;
FILE* (*originalFopen)(const char*, const char*) = nullptr;
DIR* (*originalOpendir)(const char*) = nullptr;
int (*originalRename)(const char*, const char*) = nullptr;
int (*originalUnlink)(const char*) = nullptr;
int (*originalStatfs)(const char*, struct statfs*) = nullptr;
int (*originalStatvfs)(const char*, struct statvfs*) = nullptr;

int sandboxMkdir(const char* path, mode_t mode) {
    std::string storage;
    const char* resolved = mapped(path, storage, "mkdir");
    return checked("mkdir", path, resolved, originalMkdir(resolved, mode));
}
int sandboxMkdirAt(int dir, const char* path, mode_t mode) {
    std::string storage;
    const char* resolved = mapped(path, storage, "mkdirat");
    return checked("mkdirat", path, resolved, originalMkdirAt(dir, resolved, mode));
}
static bool needsMode(int flags) {
    if (flags & O_CREAT) return true;
#ifdef O_TMPFILE
    return (flags & O_TMPFILE) == O_TMPFILE;
#else
    return false;
#endif
}
static bool forWriting(int flags) { return (flags & (O_WRONLY | O_RDWR | O_CREAT)) != 0; }
int sandboxOpen(const char* path, int flags, ...) {
    std::string storage;
    const char* resolved = mapped(path, storage, "open");
    if (!needsMode(flags)) return checked("open", path, resolved, originalOpen(resolved, flags), forWriting(flags));
    va_list args; va_start(args, flags); mode_t mode = va_arg(args, mode_t); va_end(args);
    return checked("open", path, resolved, originalOpen(resolved, flags, mode), forWriting(flags));
}
int sandboxOpen64(const char* path, int flags, ...) {
    std::string storage;
    const char* resolved = mapped(path, storage, "open64");
    if (!needsMode(flags)) return checked("open64", path, resolved, originalOpen64(resolved, flags), forWriting(flags));
    va_list args; va_start(args, flags); mode_t mode = va_arg(args, mode_t); va_end(args);
    return checked("open64", path, resolved, originalOpen64(resolved, flags, mode), forWriting(flags));
}
int sandboxOpenAt(int dir, const char* path, int flags, ...) {
    std::string storage;
    const char* resolved = mapped(path, storage, "openat");
    if (!needsMode(flags)) return checked("openat", path, resolved, originalOpenAt(dir, resolved, flags), forWriting(flags));
    va_list args; va_start(args, flags); mode_t mode = va_arg(args, mode_t); va_end(args);
    return checked("openat", path, resolved, originalOpenAt(dir, resolved, flags, mode), forWriting(flags));
}
int sandboxOpenAt64(int dir, const char* path, int flags, ...) {
    std::string storage;
    const char* resolved = mapped(path, storage, "openat64");
    if (!needsMode(flags)) return checked("openat64", path, resolved, originalOpenAt64(dir, resolved, flags), forWriting(flags));
    va_list args; va_start(args, flags); mode_t mode = va_arg(args, mode_t); va_end(args);
    return checked("openat64", path, resolved, originalOpenAt64(dir, resolved, flags, mode), forWriting(flags));
}
// What open and openat become in code built with FORTIFY when the flags are
// not a constant. bionic does not send them through open or openat.
int sandboxOpen2(const char* path, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "__open_2");
    return checked("__open_2", path, resolved, originalOpen2(resolved, flags), forWriting(flags));
}
int sandboxOpenAt2(int dir, const char* path, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "__openat_2");
    return checked("__openat_2", path, resolved, originalOpenAt2(dir, resolved, flags), forWriting(flags));
}
int sandboxStat(const char* path, struct stat* result) {
    std::string storage;
    const char* resolved = mapped(path, storage, "stat");
    return checked("stat", path, resolved, originalStat(resolved, result));
}
int sandboxLstat(const char* path, struct stat* result) {
    std::string storage;
    const char* resolved = mapped(path, storage, "lstat");
    return checked("lstat", path, resolved, originalLstat(resolved, result));
}
int sandboxFstatAt(int dir, const char* path, struct stat* result, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "fstatat");
    return checked("fstatat", path, resolved, originalFstatAt(dir, resolved, result, flags));
}
int sandboxAccess(const char* path, int mode) {
    std::string storage;
    const char* resolved = mapped(path, storage, "access");
    return checked("access", path, resolved, originalAccess(resolved, mode));
}
FILE* sandboxFopen(const char* path, const char* mode) {
    std::string storage;
    const char* resolved = mapped(path, storage, "fopen");
    return checked("fopen", path, resolved, originalFopen(resolved, mode),
                   mode && std::strpbrk(mode, "wa+") != nullptr);
}
DIR* sandboxOpendir(const char* path) {
    std::string storage;
    const char* resolved = mapped(path, storage, "opendir");
    return checked("opendir", path, resolved, originalOpendir(resolved));
}
int sandboxRename(const char* from, const char* to) {
    std::string source, destination;
    const char* resolvedFrom = mapped(from, source, "rename-from");
    const char* resolvedTo = mapped(to, destination, "rename-to");
    const int result = originalRename(resolvedFrom, resolvedTo);
    if (result != 0) {
        const int error = errno;
        reportFailure("rename-from", from, resolvedFrom, error);
        reportFailure("rename-to", to, resolvedTo, error);
        errno = error;
    }
    return result;
}
int sandboxUnlink(const char* path) {
    std::string storage;
    const char* resolved = mapped(path, storage, "unlink");
    return checked("unlink", path, resolved, originalUnlink(resolved));
}

// The calls below are the ones bionic's other functions end in: rmdir and remove in unlinkat, chmod
// in fchmodat, symlink in symlinkat, and so on, so one hook serves each group. Without them a folder
// can be opened and filled but not emptied, linked or made executable. A call that came through a
// hook above has its path mapped already, so only a refusal on a path mapped here is reported.
// Not faccessat: on 32-bit ARM its first instructions are a branch that Dobby moves wrongly, and the
// call crashes. access, which is what programs use, has its own hook.
int (*originalUnlinkAt)(int, const char*, int) = nullptr;
int (*originalRenameAt)(int, const char*, int, const char*) = nullptr;
int (*originalSymlinkAt)(const char*, int, const char*) = nullptr;
int (*originalLinkAt)(int, const char*, int, const char*, int) = nullptr;
ssize_t (*originalReadlinkAt)(int, const char*, char*, size_t) = nullptr;
int (*originalFchmodAt)(int, const char*, mode_t, int) = nullptr;
int (*originalFchownAt)(int, const char*, uid_t, gid_t, int) = nullptr;
int (*originalUtimensAt)(int, const char*, const struct timespec*, int) = nullptr;
int (*originalTruncate)(const char*, off_t) = nullptr;
int (*originalTruncate64)(const char*, off64_t) = nullptr;

template<class Result>
Result checkedRefusal(const char* operation, const char* path, const char* resolved, Result result) {
    const int error = errno;
    if (result == -1 && resolved != path && (error == EACCES || error == EPERM || error == EROFS)) {
        reportFailure(operation, path, resolved, error);
        errno = error;
    }
    return result;
}
int sandboxUnlinkAt(int dir, const char* path, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "unlinkat");
    return checkedRefusal("unlinkat", path, resolved, originalUnlinkAt(dir, resolved, flags));
}
int sandboxRenameAt(int fromDir, const char* from, int toDir, const char* to) {
    std::string source, destination;
    const char* resolvedFrom = mapped(from, source, "renameat-from");
    const char* resolvedTo = mapped(to, destination, "renameat-to");
    return checkedRefusal("renameat", to, resolvedTo,
                          originalRenameAt(fromDir, resolvedFrom, toDir, resolvedTo));
}
// The kernel follows a link's target itself, past these hooks, so the target is mapped too.
int sandboxSymlinkAt(const char* target, int dir, const char* path) {
    std::string targetStorage, storage;
    const char* resolvedTarget = mapped(target, targetStorage, "symlinkat-target");
    const char* resolved = mapped(path, storage, "symlinkat");
    return checkedRefusal("symlinkat", path, resolved, originalSymlinkAt(resolvedTarget, dir, resolved));
}
int sandboxLinkAt(int fromDir, const char* from, int toDir, const char* to, int flags) {
    std::string source, destination;
    const char* resolvedFrom = mapped(from, source, "linkat-from");
    const char* resolvedTo = mapped(to, destination, "linkat-to");
    return checkedRefusal("linkat", to, resolvedTo,
                          originalLinkAt(fromDir, resolvedFrom, toDir, resolvedTo, flags));
}
ssize_t sandboxReadlinkAt(int dir, const char* path, char* result, size_t size) {
    std::string storage;
    const char* resolved = mapped(path, storage, "readlinkat");
    return checkedRefusal("readlinkat", path, resolved, originalReadlinkAt(dir, resolved, result, size));
}
int sandboxFchmodAt(int dir, const char* path, mode_t mode, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "fchmodat");
    return checkedRefusal("fchmodat", path, resolved, originalFchmodAt(dir, resolved, mode, flags));
}
int sandboxFchownAt(int dir, const char* path, uid_t owner, gid_t group, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "fchownat");
    return checkedRefusal("fchownat", path, resolved, originalFchownAt(dir, resolved, owner, group, flags));
}
int sandboxUtimensAt(int dir, const char* path, const struct timespec* times, int flags) {
    std::string storage;
    const char* resolved = mapped(path, storage, "utimensat");
    return checkedRefusal("utimensat", path, resolved, originalUtimensAt(dir, resolved, times, flags));
}
int sandboxTruncate(const char* path, off_t length) {
    std::string storage;
    const char* resolved = mapped(path, storage, "truncate");
    return checkedRefusal("truncate", path, resolved, originalTruncate(resolved, length));
}
int sandboxTruncate64(const char* path, off64_t length) {
    std::string storage;
    const char* resolved = mapped(path, storage, "truncate64");
    return checkedRefusal("truncate64", path, resolved, originalTruncate64(resolved, length));
}

// Free and total space of a redirected path must come from its destination:
// the source usually does not exist outside the sandbox, and StatFs then
// reports 0 bytes (games refuse to save). bionic's statvfs calls statfs, so a
// call entering through statvfs is mapped there only.
thread_local bool inStatvfs = false;
int sandboxStatfs(const char* path, struct statfs* result) {
    if (inStatvfs) return originalStatfs(path, result);
    std::string storage;
    const char* resolved = mapped(path, storage, "statfs");
    return checked("statfs", path, resolved, originalStatfs(resolved, result));
}
int sandboxStatvfs(const char* path, struct statvfs* result) {
    std::string storage;
    const char* resolved = mapped(path, storage, "statvfs");
    inStatvfs = true;
    const int rc = originalStatvfs(resolved, result);
    inStatvfs = false;
    return rc;
}

// A file that opens but cannot be given its size: a download fails there and the
// game only says it could not write. The path comes from the descriptor.
int (*originalFtruncate)(int, off_t) = nullptr;
int (*originalFtruncate64)(int, off64_t) = nullptr;
int (*originalFallocate)(int, int, off_t, off_t) = nullptr;
int (*originalFallocate64)(int, int, off64_t, off64_t) = nullptr;

int checkedSize(const char* operation, int fd, int result) {
    if (result == 0) return result;
    const int error = errno;
    char link[32], path[PATH_MAX];
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    const ssize_t length = readlink(link, path, sizeof(path) - 1);
    path[length > 0 ? length : 0] = '\0';
    bool first;
    {
        std::lock_guard<std::mutex> lock(failureMutex);
        first = failedSizes.size() < 64 && failedSizes.insert(std::string(operation) + path).second;
    }
    if (first)
        __android_log_print(ANDROID_LOG_WARN, "VirtualPathFailure", "%s %s failed: %s (errno %d)",
                            operation, path, strerror(error), error);
    errno = error;
    return result;
}
int sandboxFtruncate(int fd, off_t length) {
    return checkedSize("ftruncate", fd, originalFtruncate(fd, length));
}
int sandboxFtruncate64(int fd, off64_t length) {
    return checkedSize("ftruncate64", fd, originalFtruncate64(fd, length));
}
int sandboxFallocate(int fd, int mode, off_t offset, off_t length) {
    return checkedSize("fallocate", fd, originalFallocate(fd, mode, offset, length));
}
int sandboxFallocate64(int fd, int mode, off64_t offset, off64_t length) {
    return checkedSize("fallocate64", fd, originalFallocate64(fd, mode, offset, length));
}

// Where the original of each hooked function is kept, for chainNativePathHook.
std::mutex ownedMutex;
std::map<void*, void**> owned;

template<class Function>
void hook(void* libc, const char* name, void* replacement, Function& original,
          std::set<void*>& hooked) {
    void* symbol = dlsym(libc, name);
    if (!symbol || !hooked.insert(symbol).second) return;
    const int result = DobbyHook(symbol, replacement, reinterpret_cast<void**>(&original));
    if (result != 0) {
        original = nullptr;
    } else {
        std::lock_guard<std::mutex> lock(ownedMutex);
        owned[symbol] = reinterpret_cast<void**>(&original);
    }
    __android_log_print(result == 0 ? ANDROID_LOG_INFO : ANDROID_LOG_WARN,
                        "VirtualSandbox", "Hook %s result=%d", name, result);
}

void installHooks() {
    void* libc = dlopen("libc.so", RTLD_NOW | RTLD_LOCAL);
    if (!libc) return;
    std::set<void*> hooked;
    hook(libc, "mkdir", reinterpret_cast<void*>(sandboxMkdir), originalMkdir, hooked);
    hook(libc, "mkdirat", reinterpret_cast<void*>(sandboxMkdirAt), originalMkdirAt, hooked);
    hook(libc, "open", reinterpret_cast<void*>(sandboxOpen), originalOpen, hooked);
    hook(libc, "open64", reinterpret_cast<void*>(sandboxOpen64), originalOpen64, hooked);
    hook(libc, "openat", reinterpret_cast<void*>(sandboxOpenAt), originalOpenAt, hooked);
    hook(libc, "openat64", reinterpret_cast<void*>(sandboxOpenAt64), originalOpenAt64, hooked);
    hook(libc, "__open_2", reinterpret_cast<void*>(sandboxOpen2), originalOpen2, hooked);
    hook(libc, "__openat_2", reinterpret_cast<void*>(sandboxOpenAt2), originalOpenAt2, hooked);
    hook(libc, "stat", reinterpret_cast<void*>(sandboxStat), originalStat, hooked);
    hook(libc, "lstat", reinterpret_cast<void*>(sandboxLstat), originalLstat, hooked);
    hook(libc, "fstatat", reinterpret_cast<void*>(sandboxFstatAt), originalFstatAt, hooked);
    hook(libc, "access", reinterpret_cast<void*>(sandboxAccess), originalAccess, hooked);
    hook(libc, "fopen", reinterpret_cast<void*>(sandboxFopen), originalFopen, hooked);
    hook(libc, "opendir", reinterpret_cast<void*>(sandboxOpendir), originalOpendir, hooked);
    hook(libc, "rename", reinterpret_cast<void*>(sandboxRename), originalRename, hooked);
    hook(libc, "unlink", reinterpret_cast<void*>(sandboxUnlink), originalUnlink, hooked);
    hook(libc, "statfs", reinterpret_cast<void*>(sandboxStatfs), originalStatfs, hooked);
    hook(libc, "statvfs", reinterpret_cast<void*>(sandboxStatvfs), originalStatvfs, hooked);
    hook(libc, "unlinkat", reinterpret_cast<void*>(sandboxUnlinkAt), originalUnlinkAt, hooked);
    hook(libc, "renameat", reinterpret_cast<void*>(sandboxRenameAt), originalRenameAt, hooked);
    hook(libc, "symlinkat", reinterpret_cast<void*>(sandboxSymlinkAt), originalSymlinkAt, hooked);
    hook(libc, "linkat", reinterpret_cast<void*>(sandboxLinkAt), originalLinkAt, hooked);
    hook(libc, "readlinkat", reinterpret_cast<void*>(sandboxReadlinkAt), originalReadlinkAt, hooked);
    hook(libc, "fchmodat", reinterpret_cast<void*>(sandboxFchmodAt), originalFchmodAt, hooked);
    hook(libc, "fchownat", reinterpret_cast<void*>(sandboxFchownAt), originalFchownAt, hooked);
    hook(libc, "utimensat", reinterpret_cast<void*>(sandboxUtimensAt), originalUtimensAt, hooked);
    // On 64-bit each pair is one function, which |hooked| takes only once.
    hook(libc, "truncate", reinterpret_cast<void*>(sandboxTruncate), originalTruncate, hooked);
    hook(libc, "truncate64", reinterpret_cast<void*>(sandboxTruncate64), originalTruncate64, hooked);
    hook(libc, "ftruncate", reinterpret_cast<void*>(sandboxFtruncate), originalFtruncate, hooked);
    hook(libc, "ftruncate64", reinterpret_cast<void*>(sandboxFtruncate64), originalFtruncate64, hooked);
    hook(libc, "fallocate", reinterpret_cast<void*>(sandboxFallocate), originalFallocate, hooked);
    hook(libc, "fallocate64", reinterpret_cast<void*>(sandboxFallocate64), originalFallocate64, hooked);
    dlclose(libc);
}
}

bool chainNativePathHook(void* symbol, void* replacement, void** original) {
    std::lock_guard<std::mutex> lock(ownedMutex);
    const auto owner = owned.find(symbol);
    if (owner == owned.end()) return false;
    // The replacement must know its original before a call can reach it.
    __atomic_store_n(original, *owner->second, __ATOMIC_RELEASE);
    __atomic_store_n(owner->second, replacement, __ATOMIC_RELEASE);
    return true;
}

void installNativePathRedirect(const char* source, const char* destination) {
    if (!source || !*source || !destination || !*destination) return;
    initializeVirtualShortHooks();
    {
        std::lock_guard<std::mutex> lock(redirectMutex);
        for (PathRedirect& redirect : redirects) {
            if (redirect.source == source) {
                redirect.destination = destination;
                std::call_once(hooksOnce, installHooks);
                return;
            }
        }
        redirects.push_back(PathRedirect{source, destination});
    }
    std::call_once(hooksOnce, installHooks);
}

void installSandboxPaths(const char* destination) {
    installNativePathRedirect("/sandbox", destination);
}
