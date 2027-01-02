#include "FsProxyClient.h"
#include "FsProxyProtocol.h"
#include "Utils/SandboxPaths.h"

#include "Dobby/dobby.h"

#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <mutex>
#include <set>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/vfs.h>
#include <unistd.h>
#include <utime.h>

#include <algorithm>
#include <atomic>
#include <string>
#include <vector>

namespace {

constexpr const char* kTag = "FsProxyClient";
constexpr size_t kPathMax = fsproxy::kMaxPath;

std::mutex gConfigMutex;
std::string gSocketName;
std::string gStorageRoot;
std::vector<std::string> gRoots;
std::atomic<bool> gEnabled{false};
std::atomic<unsigned> gLoggedPaths{0};

thread_local int gClientFd = -1;

using OpenFn = int (*)(const char*, int, ...);
using OpenAtFn = int (*)(int, const char*, int, ...);
using StatFn = int (*)(const char*, struct stat*);
using Stat64Fn = int (*)(const char*, struct stat64*);
using FstatAtFn = int (*)(int, const char*, struct stat*, int);
using FstatAt64Fn = int (*)(int, const char*, struct stat64*, int);
using AccessFn = int (*)(const char*, int);
using FAccessAtFn = int (*)(int, const char*, int, int);
using MkdirFn = int (*)(const char*, mode_t);
using MkdirAtFn = int (*)(int, const char*, mode_t);
using OnePathFn = int (*)(const char*);
using UnlinkAtFn = int (*)(int, const char*, int);
using RenameFn = int (*)(const char*, const char*);
using RenameAtFn = int (*)(int, const char*, int, const char*);
using ChmodFn = int (*)(const char*, mode_t);
using FchmodAtFn = int (*)(int, const char*, mode_t, int);
using TruncateFn = int (*)(const char*, off_t);
using UtimensAtFn = int (*)(int, const char*, const struct timespec[2], int);
using UtimesFn = int (*)(const char*, const struct timeval[2]);
using ReadlinkFn = ssize_t (*)(const char*, char*, size_t);
using ReadlinkAtFn = ssize_t (*)(int, const char*, char*, size_t);
using TwoPathFn = int (*)(const char*, const char*);
using LinkAtFn = int (*)(int, const char*, int, const char*, int);
using RealpathFn = char* (*)(const char*, char*);
using StatfsFn = int (*)(const char*, struct statfs*);
using StatvfsFn = int (*)(const char*, struct statvfs*);
using FopenFn = FILE* (*)(const char*, const char*);
using OpendirFn = DIR* (*)(const char*);

OpenFn origOpen = nullptr;
OpenFn origOpen64 = nullptr;
OpenAtFn origOpenAt = nullptr;
OpenAtFn origOpenAt64 = nullptr;
OpenFn origOpen2 = nullptr;
OpenAtFn origOpenAt2 = nullptr;
StatFn origStat = nullptr;
Stat64Fn origStat64 = nullptr;
StatFn origLstat = nullptr;
Stat64Fn origLstat64 = nullptr;
FstatAtFn origFstatAt = nullptr;
FstatAt64Fn origFstatAt64 = nullptr;
AccessFn origAccess = nullptr;
FAccessAtFn origFaccessAt = nullptr;
MkdirFn origMkdir = nullptr;
MkdirAtFn origMkdirAt = nullptr;
OnePathFn origRmdir = nullptr;
OnePathFn origUnlink = nullptr;
UnlinkAtFn origUnlinkAt = nullptr;
RenameFn origRename = nullptr;
RenameAtFn origRenameAt = nullptr;
ChmodFn origChmod = nullptr;
FchmodAtFn origFchmodAt = nullptr;
TruncateFn origTruncate = nullptr;
UtimensAtFn origUtimensAt = nullptr;
UtimesFn origUtimes = nullptr;
ReadlinkFn origReadlink = nullptr;
ReadlinkAtFn origReadlinkAt = nullptr;
TwoPathFn origSymlink = nullptr;
TwoPathFn origLink = nullptr;
LinkAtFn origLinkAt = nullptr;
RealpathFn origRealpath = nullptr;
StatfsFn origStatfs = nullptr;
StatvfsFn origStatvfs = nullptr;
FopenFn origFopen = nullptr;
FopenFn origFopen64 = nullptr;
OpendirFn origOpendir = nullptr;

void setPath(char* dst, const std::string& value) {
    const size_t length = std::min(value.size(), kPathMax - 1);
    memcpy(dst, value.data(), length);
    dst[length] = '\0';
}

std::string trimTrailingSlash(std::string value) {
    while (value.size() > 1 && value.back() == '/') value.pop_back();
    return value;
}

std::string lexicalNormalize(const std::string& input) {
    std::vector<std::string> parts;
    size_t index = 0;
    while (index < input.size()) {
        while (index < input.size() && input[index] == '/') ++index;
        const size_t start = index;
        while (index < input.size() && input[index] != '/') ++index;
        if (start == index) continue;
        const std::string part = input.substr(start, index - start);
        if (part == ".") continue;
        if (part == "..") {
            if (!parts.empty()) parts.pop_back();
            continue;
        }
        parts.push_back(part);
    }
    std::string result = "/";
    for (size_t i = 0; i < parts.size(); ++i) {
        if (i != 0) result += '/';
        result += parts[i];
    }
    return result;
}

std::string normalizeStoragePath(const std::string& input, const std::string& storageRoot) {
    const std::string root = trimTrailingSlash(storageRoot.empty() ? std::string("/storage/emulated/0") : storageRoot);
    const std::string sdcard = "/sdcard";
    const std::string mntSdcard = "/mnt/sdcard";
    const std::string selfPrimary = "/storage/self/primary";
    const std::string dataMedia = "/data/media/0";
    if (input == sdcard) return root;
    if (input.rfind(sdcard + "/", 0) == 0) return root + input.substr(sdcard.size());
    if (input == mntSdcard) return root;
    if (input.rfind(mntSdcard + "/", 0) == 0) return root + input.substr(mntSdcard.size());
    if (input == selfPrimary) return root;
    if (input.rfind(selfPrimary + "/", 0) == 0) return root + input.substr(selfPrimary.size());
    if (input == dataMedia) return root;
    if (input.rfind(dataMedia + "/", 0) == 0) return root + input.substr(dataMedia.size());
    return input;
}

bool pathAllowed(const std::string& path) {
    for (const std::string& root : gRoots) {
        if (path == root) return true;
        if (path.size() > root.size() && path.compare(0, root.size(), root) == 0 && path[root.size()] == '/') {
            return true;
        }
    }
    return false;
}

int rawFstatAt(int dirfd, const char* path, struct stat* target, int flags) {
#ifdef SYS_newfstatat
    return static_cast<int>(syscall(SYS_newfstatat, dirfd, path, target, flags));
#else
    // 32-bit ABIs: bionic's struct stat has the stat64 layout.
    return static_cast<int>(syscall(SYS_fstatat64, dirfd, path, target, flags));
#endif
}

ssize_t rawReadlink(const char* path, char* buffer, size_t size) {
    if (origReadlink) return origReadlink(path, buffer, size);
    return static_cast<ssize_t>(syscall(SYS_readlinkat, AT_FDCWD, path, buffer, size));
}

bool mapPath(const char* path, int dirfd, std::string& mapped) {
    if (!gEnabled.load() || path == nullptr) return false;
    std::lock_guard<std::mutex> lock(gConfigMutex);
    if (gRoots.empty()) return false;

    std::string candidate;
    if (path[0] == '/') {
        candidate = lexicalNormalize(normalizeStoragePath(path, gStorageRoot));
    } else {
        char base[PATH_MAX];
        const char* source = nullptr;
        if (dirfd != AT_FDCWD) {
            char proc[64];
            snprintf(proc, sizeof(proc), "/proc/self/fd/%d", dirfd);
            const ssize_t length = rawReadlink(proc, base, sizeof(base) - 1);
            if (length <= 0) return false;
            base[length] = '\0';
            source = base;
        } else {
            if (getcwd(base, sizeof(base)) == nullptr) return false;
            source = base;
        }
        candidate = lexicalNormalize(normalizeStoragePath(source, gStorageRoot) + "/" + path);
    }

    if (!pathAllowed(candidate)) return false;
    mapped = candidate;
    if (gLoggedPaths.fetch_add(1, std::memory_order_relaxed) < 500) {
        __android_log_print(ANDROID_LOG_INFO, kTag, "redirect %s -> Shizuku", candidate.c_str());
    }
    return true;
}

int getClientFd() {
    if (gClientFd >= 0) return gClientFd;

    std::string socketName;
    {
        std::lock_guard<std::mutex> lock(gConfigMutex);
        socketName = gSocketName;
    }
    sockaddr_un address{};
    if (socketName.empty() || socketName.size() + 1 >= sizeof(address.sun_path)) return -1;

    const int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;

    address.sun_family = AF_UNIX;
    address.sun_path[0] = '\0';
    memcpy(address.sun_path + 1, socketName.data(), socketName.size());
    const socklen_t length = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + socketName.size());
    if (connect(fd, reinterpret_cast<sockaddr*>(&address), length) != 0) {
        const int error = errno;
        static std::atomic<int> failures{0};
        if (failures.fetch_add(1, std::memory_order_relaxed) < 8)
            __android_log_print(ANDROID_LOG_WARN, kTag, "connect %s failed: %s (errno %d)",
                                socketName.c_str(), strerror(error), error);
        close(fd);
        errno = error;
        return -1;
    }
    gClientFd = fd;
    return fd;
}

void closeClientFd() {
    if (gClientFd >= 0) {
        close(gClientFd);
        gClientFd = -1;
    }
}

bool transact(fsproxy::Request& request, fsproxy::Reply& reply, int* outFd) {
    if (outFd != nullptr) *outFd = -1;
    request.magic = fsproxy::kMagic;
    request.version = fsproxy::kVersion;

    for (int attempt = 0; attempt < 2; ++attempt) {
        const int fd = getClientFd();
        if (fd < 0) return false;

        iovec requestIov{&request, sizeof(request)};
        msghdr requestMessage{};
        requestMessage.msg_iov = &requestIov;
        requestMessage.msg_iovlen = 1;
        const ssize_t sent = sendmsg(fd, &requestMessage, MSG_NOSIGNAL);
        if (sent != static_cast<ssize_t>(sizeof(request))) {
            closeClientFd();
            continue;
        }

        char control[CMSG_SPACE(sizeof(int))];
        iovec replyIov{&reply, sizeof(reply)};
        msghdr replyMessage{};
        replyMessage.msg_iov = &replyIov;
        replyMessage.msg_iovlen = 1;
        replyMessage.msg_control = control;
        replyMessage.msg_controllen = sizeof(control);
        const ssize_t received = recvmsg(fd, &replyMessage, MSG_CMSG_CLOEXEC);
        if (received < 0) {
            if (errno == EINTR) {
                --attempt;
                continue;
            }
            closeClientFd();
            continue;
        }
        if (received != static_cast<ssize_t>(sizeof(reply)) ||
            reply.magic != fsproxy::kMagic || reply.version != fsproxy::kVersion) {
            closeClientFd();
            continue;
        }

        int receivedFd = -1;
        for (cmsghdr* header = CMSG_FIRSTHDR(&replyMessage); header != nullptr;
             header = CMSG_NXTHDR(&replyMessage, header)) {
            if (header->cmsg_level == SOL_SOCKET && header->cmsg_type == SCM_RIGHTS &&
                header->cmsg_len >= CMSG_LEN(sizeof(int))) {
                memcpy(&receivedFd, CMSG_DATA(header), sizeof(int));
            }
        }
        if (outFd != nullptr) {
            *outFd = receivedFd;
        } else if (receivedFd >= 0) {
            close(receivedFd);
        }
        return true;
    }
    return false;
}

int fallbackOpen(const char* path, int flags, mode_t mode) {
    if (origOpen) return origOpen(path, flags, mode);
    return static_cast<int>(syscall(SYS_openat, AT_FDCWD, path, flags, mode));
}

int fallbackOpenAt(int dirfd, const char* path, int flags, mode_t mode) {
    if (origOpenAt) return origOpenAt(dirfd, path, flags, mode);
    return static_cast<int>(syscall(SYS_openat, dirfd, path, flags, mode));
}

int proxyOpen(const char* path, int dirfd, int flags, mode_t mode) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        return dirfd == AT_FDCWD ? fallbackOpen(path, flags, mode) : fallbackOpenAt(dirfd, path, flags, mode);
    }
    fsproxy::Request request{};
    request.op = dirfd == AT_FDCWD ? fsproxy::OP_OPEN : fsproxy::OP_OPENAT;
    request.flags = flags;
    request.mode = mode;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    int fd = -1;
    if (!transact(request, reply, &fd)) {
        return dirfd == AT_FDCWD ? fallbackOpen(path, flags, mode) : fallbackOpenAt(dirfd, path, flags, mode);
    }
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    return fd;
}

int fsOpen(const char* path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    return proxyOpen(path, AT_FDCWD, flags, mode);
}

int fsOpen64(const char* path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    return proxyOpen(path, AT_FDCWD, flags, mode);
}

int fsOpenAt(int dirfd, const char* path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    return proxyOpen(path, dirfd, flags, mode);
}

int fsOpenAt64(int dirfd, const char* path, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }
    return proxyOpen(path, dirfd, flags, mode);
}

int fsOpen2(const char* path, int flags) {
    return proxyOpen(path, AT_FDCWD, flags, 0);
}

int fsOpenAt2(int dirfd, const char* path, int flags) {
    return proxyOpen(path, dirfd, flags, 0);
}

void fillStat(struct stat& target, const fsproxy::StatData& source) {
    memset(&target, 0, sizeof(target));
    target.st_dev = static_cast<dev_t>(source.dev);
    target.st_ino = static_cast<ino_t>(source.ino);
    target.st_nlink = static_cast<nlink_t>(source.nlink);
    target.st_mode = static_cast<mode_t>(source.mode);
    target.st_uid = static_cast<uid_t>(source.uid);
    target.st_gid = static_cast<gid_t>(source.gid);
    target.st_rdev = static_cast<dev_t>(source.rdev);
    target.st_size = static_cast<off_t>(source.size);
    target.st_blksize = static_cast<long>(source.blksize);
    target.st_blocks = static_cast<long>(source.blocks);
    target.st_atim.tv_sec = static_cast<time_t>(source.atime_sec);
    target.st_atim.tv_nsec = static_cast<long>(source.atime_nsec);
    target.st_mtim.tv_sec = static_cast<time_t>(source.mtime_sec);
    target.st_mtim.tv_nsec = static_cast<long>(source.mtime_nsec);
    target.st_ctim.tv_sec = static_cast<time_t>(source.ctime_sec);
    target.st_ctim.tv_nsec = static_cast<long>(source.ctime_nsec);
}

// |fallback| is the original of the function the guest called. Bionic's
// stat and lstat are themselves built on fstatat, so falling back to
// stat/lstat from the fstatat hook re-entered that hook without end and
// overflowed the stack. Each wrapper therefore falls back to its own original.
template <typename StatType, typename Fallback>
int proxyStat(const char* path, int dirfd, StatType* target, uint32_t op, Fallback fallback) {
    std::string mapped;
    if (target == nullptr || !mapPath(path, dirfd, mapped)) return fallback();
    fsproxy::Request request{};
    request.op = op;
    request.dirfd = dirfd;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) return fallback();
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    fillStat(*reinterpret_cast<struct stat*>(target), reply.stat);
    return 0;
}

int fsStat(const char* path, struct stat* target) {
    return proxyStat(path, AT_FDCWD, target, fsproxy::OP_STAT, [&] {
        return origStat ? origStat(path, target) : rawFstatAt(AT_FDCWD, path, target, 0);
    });
}

int fsStat64(const char* path, struct stat64* target) {
    return proxyStat(path, AT_FDCWD, target, fsproxy::OP_STAT, [&] {
        return origStat64 ? origStat64(path, target)
                          : rawFstatAt(AT_FDCWD, path, reinterpret_cast<struct stat*>(target), 0);
    });
}

int fsLstat(const char* path, struct stat* target) {
    return proxyStat(path, AT_FDCWD, target, fsproxy::OP_LSTAT, [&] {
        return origLstat ? origLstat(path, target)
                         : rawFstatAt(AT_FDCWD, path, target, AT_SYMLINK_NOFOLLOW);
    });
}

int fsLstat64(const char* path, struct stat64* target) {
    return proxyStat(path, AT_FDCWD, target, fsproxy::OP_LSTAT, [&] {
        return origLstat64 ? origLstat64(path, target)
                           : rawFstatAt(AT_FDCWD, path, reinterpret_cast<struct stat*>(target),
                                        AT_SYMLINK_NOFOLLOW);
    });
}

int fsFstatAt(int dirfd, const char* path, struct stat* target, int flags) {
    auto fallback = [&] {
        return origFstatAt ? origFstatAt(dirfd, path, target, flags) : rawFstatAt(dirfd, path, target, flags);
    };
    // AT_EMPTY_PATH and the like describe the descriptor, not a path.
    if (path == nullptr || path[0] == '\0' || (flags & ~(AT_SYMLINK_NOFOLLOW | AT_NO_AUTOMOUNT)) != 0) return fallback();
    const uint32_t op = (flags & AT_SYMLINK_NOFOLLOW) ? fsproxy::OP_LSTAT : fsproxy::OP_STAT;
    return proxyStat(path, dirfd, target, op, fallback);
}

int fsFstatAt64(int dirfd, const char* path, struct stat64* target, int flags) {
    auto fallback = [&] {
        return origFstatAt64 ? origFstatAt64(dirfd, path, target, flags)
                             : rawFstatAt(dirfd, path, reinterpret_cast<struct stat*>(target), flags);
    };
    if (path == nullptr || path[0] == '\0' || (flags & ~(AT_SYMLINK_NOFOLLOW | AT_NO_AUTOMOUNT)) != 0) return fallback();
    const uint32_t op = (flags & AT_SYMLINK_NOFOLLOW) ? fsproxy::OP_LSTAT : fsproxy::OP_STAT;
    return proxyStat(path, dirfd, target, op, fallback);
}

int fsAccess(const char* path, int mode) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origAccess) return origAccess(path, mode);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_ACCESS;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origAccess) return origAccess(path, mode);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsFaccessAt(int dirfd, const char* path, int mode, int flags) {
    if (path == nullptr || path[0] == '\0') {
        if (origFaccessAt) return origFaccessAt(dirfd, path, mode, flags);
        errno = ENOSYS;
        return -1;
    }
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origFaccessAt) return origFaccessAt(dirfd, path, mode, flags);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_FACCESSAT;
    request.flags = flags;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origFaccessAt) return origFaccessAt(dirfd, path, mode, flags);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsMkdir(const char* path, mode_t mode) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origMkdir) return origMkdir(path, mode);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_MKDIR;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origMkdir) return origMkdir(path, mode);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsMkdirAt(int dirfd, const char* path, mode_t mode) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origMkdirAt) return origMkdirAt(dirfd, path, mode);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_MKDIRAT;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origMkdirAt) return origMkdirAt(dirfd, path, mode);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsRmdir(const char* path) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origRmdir) return origRmdir(path);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_RMDIR;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origRmdir) return origRmdir(path);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsUnlink(const char* path) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origUnlink) return origUnlink(path);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_UNLINK;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origUnlink) return origUnlink(path);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsUnlinkAt(int dirfd, const char* path, int flags) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origUnlinkAt) return origUnlinkAt(dirfd, path, flags);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_UNLINKAT;
    request.flags = flags;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origUnlinkAt) return origUnlinkAt(dirfd, path, flags);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsRename(const char* from, const char* to) {
    std::string mappedFrom;
    std::string mappedTo;
    if (!mapPath(from, AT_FDCWD, mappedFrom) || !mapPath(to, AT_FDCWD, mappedTo)) {
        if (origRename) return origRename(from, to);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_RENAME;
    setPath(request.path, mappedFrom);
    setPath(request.path2, mappedTo);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origRename) return origRename(from, to);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsRenameAt(int oldDirfd, const char* from, int newDirfd, const char* to) {
    std::string mappedFrom;
    std::string mappedTo;
    if (!mapPath(from, oldDirfd, mappedFrom) || !mapPath(to, newDirfd, mappedTo)) {
        if (origRenameAt) return origRenameAt(oldDirfd, from, newDirfd, to);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_RENAMEAT;
    setPath(request.path, mappedFrom);
    setPath(request.path2, mappedTo);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origRenameAt) return origRenameAt(oldDirfd, from, newDirfd, to);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsChmod(const char* path, mode_t mode) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origChmod) return origChmod(path, mode);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_CHMOD;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origChmod) return origChmod(path, mode);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsFchmodAt(int dirfd, const char* path, mode_t mode, int flags) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origFchmodAt) return origFchmodAt(dirfd, path, mode, flags);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_FCHMODAT;
    request.flags = flags;
    request.mode = static_cast<uint32_t>(mode);
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origFchmodAt) return origFchmodAt(dirfd, path, mode, flags);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsTruncate(const char* path, off_t length) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origTruncate) return origTruncate(path, length);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_TRUNCATE;
    request.length = length;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origTruncate) return origTruncate(path, length);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsUtimensAt(int dirfd, const char* path, const struct timespec times[2], int flags) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origUtimensAt) return origUtimensAt(dirfd, path, times, flags);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_UTIMENSAT;
    request.flags = flags;
    request.times_null = times == nullptr ? 1 : 0;
    if (times != nullptr) {
        request.times[0] = times[0].tv_sec;
        request.times[1] = times[0].tv_nsec;
        request.times[2] = times[1].tv_sec;
        request.times[3] = times[1].tv_nsec;
    }
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origUtimensAt) return origUtimensAt(dirfd, path, times, flags);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsUtimes(const char* path, const struct timeval times[2]) {
    if (times == nullptr) return fsUtimensAt(AT_FDCWD, path, nullptr, 0);
    struct timespec converted[2];
    converted[0].tv_sec = times[0].tv_sec;
    converted[0].tv_nsec = times[0].tv_usec * 1000L;
    converted[1].tv_sec = times[1].tv_sec;
    converted[1].tv_nsec = times[1].tv_usec * 1000L;
    return fsUtimensAt(AT_FDCWD, path, converted, 0);
}

ssize_t copyReadlinkResult(char* buffer, size_t size, const char* value) {
    if (size == 0) return 0;
    const size_t length = strlen(value);
    const size_t copied = std::min(length, size);
    memcpy(buffer, value, copied);
    return static_cast<ssize_t>(copied);
}

ssize_t fsReadlink(const char* path, char* buffer, size_t size) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origReadlink) return origReadlink(path, buffer, size);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_READLINK;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origReadlink) return origReadlink(path, buffer, size);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    return copyReadlinkResult(buffer, size, reply.path);
}

ssize_t fsReadlinkAt(int dirfd, const char* path, char* buffer, size_t size) {
    std::string mapped;
    if (!mapPath(path, dirfd, mapped)) {
        if (origReadlinkAt) return origReadlinkAt(dirfd, path, buffer, size);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_READLINKAT;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origReadlinkAt) return origReadlinkAt(dirfd, path, buffer, size);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    return copyReadlinkResult(buffer, size, reply.path);
}

int fsSymlink(const char* target, const char* linkPath) {
    std::string mapped;
    if (!mapPath(linkPath, AT_FDCWD, mapped)) {
        if (origSymlink) return origSymlink(target, linkPath);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_SYMLINK;
    setPath(request.path, target);
    setPath(request.path2, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origSymlink) return origSymlink(target, linkPath);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsLink(const char* oldPath, const char* newPath) {
    std::string mappedOld;
    std::string mappedNew;
    if (!mapPath(oldPath, AT_FDCWD, mappedOld) || !mapPath(newPath, AT_FDCWD, mappedNew)) {
        if (origLink) return origLink(oldPath, newPath);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_LINK;
    setPath(request.path, mappedOld);
    setPath(request.path2, mappedNew);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origLink) return origLink(oldPath, newPath);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

int fsLinkAt(int oldDirfd, const char* oldPath, int newDirfd, const char* newPath, int flags) {
    std::string mappedOld;
    std::string mappedNew;
    if (!mapPath(oldPath, oldDirfd, mappedOld) || !mapPath(newPath, newDirfd, mappedNew)) {
        if (origLinkAt) return origLinkAt(oldDirfd, oldPath, newDirfd, newPath, flags);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_LINKAT;
    request.flags = flags;
    setPath(request.path, mappedOld);
    setPath(request.path2, mappedNew);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origLinkAt) return origLinkAt(oldDirfd, oldPath, newDirfd, newPath, flags);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) errno = reply.err;
    return reply.result;
}

char* fsRealpath(const char* path, char* resolved) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origRealpath) return origRealpath(path, resolved);
        errno = ENOSYS;
        return nullptr;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_REALPATH;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origRealpath) return origRealpath(path, resolved);
        errno = EIO;
        return nullptr;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return nullptr;
    }
    if (resolved != nullptr) {
        if (strlen(reply.path) >= kPathMax) {
            errno = ENAMETOOLONG;
            return nullptr;
        }
        strcpy(resolved, reply.path);
        return resolved;
    }
    return strdup(reply.path);
}

void fillStatFs(struct statfs& target, const fsproxy::StatFsData& source) {
    memset(&target, 0, sizeof(target));
    target.f_type = static_cast<long>(source.type);
    target.f_bsize = static_cast<long>(source.bsize);
    target.f_blocks = static_cast<unsigned long>(source.blocks);
    target.f_bfree = static_cast<unsigned long>(source.bfree);
    target.f_bavail = static_cast<unsigned long>(source.bavail);
    target.f_files = static_cast<unsigned long>(source.files);
    target.f_ffree = static_cast<unsigned long>(source.ffree);
    target.f_fsid.__val[0] = static_cast<int>(source.fsid0);
    target.f_fsid.__val[1] = static_cast<int>(source.fsid1);
    target.f_namelen = static_cast<long>(source.namelen);
    target.f_frsize = static_cast<long>(source.frsize);
    target.f_flags = static_cast<long>(source.flags);
}

int fsStatfs(const char* path, struct statfs* target) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origStatfs) return origStatfs(path, target);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_STATFS;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origStatfs) return origStatfs(path, target);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    fillStatFs(*target, reply.statfs);
    return 0;
}

void fillStatVfs(struct statvfs& target, const fsproxy::StatFsData& source) {
    memset(&target, 0, sizeof(target));
    target.f_bsize = static_cast<unsigned long>(source.bsize);
    target.f_frsize = static_cast<unsigned long>(source.frsize);
    target.f_blocks = static_cast<fsblkcnt_t>(source.blocks);
    target.f_bfree = static_cast<fsblkcnt_t>(source.bfree);
    target.f_bavail = static_cast<fsblkcnt_t>(source.bavail);
    target.f_files = static_cast<fsfilcnt_t>(source.files);
    target.f_ffree = static_cast<fsfilcnt_t>(source.ffree);
    target.f_favail = static_cast<fsfilcnt_t>(source.ffree);
    target.f_fsid = static_cast<unsigned long>(source.fsid0);
    target.f_flag = static_cast<unsigned long>(source.flags);
    target.f_namemax = static_cast<unsigned long>(source.namelen);
}

int fsStatvfs(const char* path, struct statvfs* target) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origStatvfs) return origStatvfs(path, target);
        errno = ENOSYS;
        return -1;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_STATVFS;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    if (!transact(request, reply, nullptr)) {
        if (origStatvfs) return origStatvfs(path, target);
        errno = EIO;
        return -1;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return -1;
    }
    fillStatVfs(*target, reply.statfs);
    return 0;
}

int fopenFlags(const char* mode) {
    if (mode == nullptr) return -1;
    bool plus = strchr(mode, '+') != nullptr;
    bool exclusive = strchr(mode, 'x') != nullptr;
    int flags = 0;
    switch (mode[0]) {
        case 'r':
            flags = plus ? O_RDWR : O_RDONLY;
            break;
        case 'w':
            flags = (plus ? O_RDWR : O_WRONLY) | O_CREAT | O_TRUNC;
            break;
        case 'a':
            flags = (plus ? O_RDWR : O_WRONLY) | O_CREAT | O_APPEND;
            break;
        default:
            return -1;
    }
    if (exclusive) flags |= O_EXCL;
    return flags | O_CLOEXEC;
}

std::string fdopenMode(const char* mode) {
    std::string cleaned;
    if (mode != nullptr) {
        for (const char* current = mode; *current != '\0'; ++current) {
            if (*current != 'x' && *current != 'e') cleaned.push_back(*current);
        }
    }
    if (cleaned.empty()) cleaned = "r";
    return cleaned;
}

FILE* fsFopen(const char* path, const char* mode) {
    const int flags = fopenFlags(mode);
    if (flags < 0) {
        if (origFopen) return origFopen(path, mode);
        errno = EINVAL;
        return nullptr;
    }
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origFopen) return origFopen(path, mode);
        errno = ENOSYS;
        return nullptr;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_FOPEN;
    request.flags = flags;
    request.mode = 0666;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    int fd = -1;
    if (!transact(request, reply, &fd)) {
        if (origFopen) return origFopen(path, mode);
        errno = EIO;
        return nullptr;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return nullptr;
    }
    const std::string openMode = fdopenMode(mode);
    FILE* file = fdopen(fd, openMode.c_str());
    if (file == nullptr) {
        close(fd);
    }
    return file;
}

FILE* fsFopen64(const char* path, const char* mode) {
    const int flags = fopenFlags(mode);
    if (flags < 0) {
        if (origFopen64) return origFopen64(path, mode);
        errno = EINVAL;
        return nullptr;
    }
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origFopen64) return origFopen64(path, mode);
        errno = ENOSYS;
        return nullptr;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_FOPEN;
    request.flags = flags;
    request.mode = 0666;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    int fd = -1;
    if (!transact(request, reply, &fd)) {
        if (origFopen64) return origFopen64(path, mode);
        errno = EIO;
        return nullptr;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return nullptr;
    }
    const std::string openMode = fdopenMode(mode);
    FILE* file = fdopen(fd, openMode.c_str());
    if (file == nullptr) {
        close(fd);
    }
    return file;
}

DIR* fsOpendir(const char* path) {
    std::string mapped;
    if (!mapPath(path, AT_FDCWD, mapped)) {
        if (origOpendir) return origOpendir(path);
        errno = ENOSYS;
        return nullptr;
    }
    fsproxy::Request request{};
    request.op = fsproxy::OP_OPENDIR;
    request.flags = O_RDONLY | O_DIRECTORY | O_CLOEXEC;
    setPath(request.path, mapped);
    fsproxy::Reply reply{};
    int fd = -1;
    if (!transact(request, reply, &fd)) {
        if (origOpendir) return origOpendir(path);
        errno = EIO;
        return nullptr;
    }
    if (reply.result < 0) {
        errno = reply.err;
        return nullptr;
    }
    DIR* directory = fdopendir(fd);
    if (directory == nullptr) {
        close(fd);
    }
    return directory;
}

template <typename Function>
void hook(void* libc, const char* name, void* replacement, Function& original, std::set<void*>& hooked) {
    void* symbol = dlsym(libc, name);
    if (symbol == nullptr || !hooked.insert(symbol).second) return;
    // The app's own folder is redirected by hooks on the same functions.
    if (chainNativePathHook(symbol, replacement, reinterpret_cast<void**>(&original))) return;
    const int result = DobbyHook(symbol, replacement, reinterpret_cast<void**>(&original));
    if (result != 0) {
        original = nullptr;
        __android_log_print(ANDROID_LOG_WARN, kTag, "Hook %s failed: %d", name, result);
    }
}

void installHooks() {
    static std::once_flag once;
    std::call_once(once, [] {
        void* libc = dlopen("libc.so", RTLD_NOW | RTLD_LOCAL);
        if (libc == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "libc unavailable");
            return;
        }
        std::set<void*> hooked;
        hook(libc, "open", reinterpret_cast<void*>(fsOpen), origOpen, hooked);
        hook(libc, "open64", reinterpret_cast<void*>(fsOpen64), origOpen64, hooked);
        hook(libc, "openat", reinterpret_cast<void*>(fsOpenAt), origOpenAt, hooked);
        hook(libc, "openat64", reinterpret_cast<void*>(fsOpenAt64), origOpenAt64, hooked);
        hook(libc, "__open_2", reinterpret_cast<void*>(fsOpen2), origOpen2, hooked);
        hook(libc, "__openat_2", reinterpret_cast<void*>(fsOpenAt2), origOpenAt2, hooked);
        hook(libc, "stat", reinterpret_cast<void*>(fsStat), origStat, hooked);
        hook(libc, "stat64", reinterpret_cast<void*>(fsStat64), origStat64, hooked);
        hook(libc, "lstat", reinterpret_cast<void*>(fsLstat), origLstat, hooked);
        hook(libc, "lstat64", reinterpret_cast<void*>(fsLstat64), origLstat64, hooked);
        hook(libc, "fstatat", reinterpret_cast<void*>(fsFstatAt), origFstatAt, hooked);
        hook(libc, "fstatat64", reinterpret_cast<void*>(fsFstatAt64), origFstatAt64, hooked);
        hook(libc, "access", reinterpret_cast<void*>(fsAccess), origAccess, hooked);
        hook(libc, "faccessat", reinterpret_cast<void*>(fsFaccessAt), origFaccessAt, hooked);
        hook(libc, "mkdir", reinterpret_cast<void*>(fsMkdir), origMkdir, hooked);
        hook(libc, "mkdirat", reinterpret_cast<void*>(fsMkdirAt), origMkdirAt, hooked);
        hook(libc, "rmdir", reinterpret_cast<void*>(fsRmdir), origRmdir, hooked);
        hook(libc, "unlink", reinterpret_cast<void*>(fsUnlink), origUnlink, hooked);
        hook(libc, "unlinkat", reinterpret_cast<void*>(fsUnlinkAt), origUnlinkAt, hooked);
        hook(libc, "rename", reinterpret_cast<void*>(fsRename), origRename, hooked);
        hook(libc, "renameat", reinterpret_cast<void*>(fsRenameAt), origRenameAt, hooked);
        hook(libc, "chmod", reinterpret_cast<void*>(fsChmod), origChmod, hooked);
        hook(libc, "fchmodat", reinterpret_cast<void*>(fsFchmodAt), origFchmodAt, hooked);
        hook(libc, "truncate", reinterpret_cast<void*>(fsTruncate), origTruncate, hooked);
        hook(libc, "utimensat", reinterpret_cast<void*>(fsUtimensAt), origUtimensAt, hooked);
        hook(libc, "utimes", reinterpret_cast<void*>(fsUtimes), origUtimes, hooked);
        hook(libc, "readlink", reinterpret_cast<void*>(fsReadlink), origReadlink, hooked);
        hook(libc, "readlinkat", reinterpret_cast<void*>(fsReadlinkAt), origReadlinkAt, hooked);
        hook(libc, "symlink", reinterpret_cast<void*>(fsSymlink), origSymlink, hooked);
        hook(libc, "link", reinterpret_cast<void*>(fsLink), origLink, hooked);
        hook(libc, "linkat", reinterpret_cast<void*>(fsLinkAt), origLinkAt, hooked);
        hook(libc, "realpath", reinterpret_cast<void*>(fsRealpath), origRealpath, hooked);
        hook(libc, "statfs", reinterpret_cast<void*>(fsStatfs), origStatfs, hooked);
        hook(libc, "statvfs", reinterpret_cast<void*>(fsStatvfs), origStatvfs, hooked);
        hook(libc, "fopen", reinterpret_cast<void*>(fsFopen), origFopen, hooked);
        hook(libc, "fopen64", reinterpret_cast<void*>(fsFopen64), origFopen64, hooked);
        hook(libc, "opendir", reinterpret_cast<void*>(fsOpendir), origOpendir, hooked);
        dlclose(libc);
        __android_log_print(ANDROID_LOG_INFO, kTag, "File proxy hooks installed");
    });
}

} // namespace

void installFsProxy(const char* socketName, const char* storageRoot,
                    const std::vector<std::string>& roots) {
    if (socketName == nullptr || storageRoot == nullptr || roots.empty()) return;
    {
        std::lock_guard<std::mutex> lock(gConfigMutex);
        gSocketName = socketName;
        gStorageRoot = trimTrailingSlash(storageRoot);
        gRoots.clear();
        for (const std::string& root : roots) {
            gRoots.push_back(trimTrailingSlash(root));
        }
    }
    installHooks();
    gEnabled.store(true);
    gLoggedPaths.store(0);
    __android_log_print(ANDROID_LOG_INFO, kTag, "Proxy enabled for %zu roots", roots.size());
}

void clearFsProxy() {
    gEnabled.store(false);
    std::lock_guard<std::mutex> lock(gConfigMutex);
    gRoots.clear();
    gSocketName.clear();
}
