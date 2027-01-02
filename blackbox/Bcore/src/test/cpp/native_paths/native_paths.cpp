// The file hooks of SandboxPaths.cpp on the real libc and Dobby, in a program without Android:
// each call names the app's folder as the phone has it, and must reach the virtual one.
#include "Utils/SandboxPaths.h"

#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <filesystem>
#include <string>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <sys/vfs.h>
#include <unistd.h>
#ifndef SYS_newfstatat
#define SYS_newfstatat SYS_fstatat64
#endif

#undef DobbyHook
extern "C" {
int DobbyHook(void*, void*, void**);
void dobby_enable_near_branch_trampoline();
int VirtualGatedDobbyHook(void* address, void* replacement, void** original) {
    return DobbyHook(address, replacement, original);
}
int __android_log_print(int, const char* tag, const char* format, ...) {
    if (std::strcmp(tag, "VirtualPathFailure") != 0) return 0;
    va_list args;
    va_start(args, format);
    std::vprintf(format, args);
    va_end(args);
    std::puts("");
    return 0;
}
int __android_log_vprint(int, const char*, const char*, va_list) { return 0; }
int __android_log_write(int, const char*, const char*) { return 0; }
// The program is static, so it has no libc.so to look functions up in.
int __open_2(const char*, int);
int __openat_2(int, const char*, int);
void* __wrap_dlopen(const char*, int) { return reinterpret_cast<void*>(1); }
int __wrap_dlclose(void*) { return 0; }
void* __wrap_dlsym(void*, const char* name) {
#define FUNCTION(function) \
    if (!std::strcmp(name, #function)) return reinterpret_cast<void*>(function);
#define OVERLOADED(function, type) \
    if (!std::strcmp(name, #function)) return reinterpret_cast<void*>(static_cast<type>(function));
    FUNCTION(mkdir) FUNCTION(mkdirat) FUNCTION(__open_2) FUNCTION(__openat_2) FUNCTION(access)
    FUNCTION(fopen) FUNCTION(opendir) FUNCTION(rename) FUNCTION(unlink) FUNCTION(unlinkat)
    FUNCTION(renameat) FUNCTION(symlinkat) FUNCTION(linkat) FUNCTION(readlinkat)
    FUNCTION(fchmodat) FUNCTION(fchownat) FUNCTION(utimensat) FUNCTION(truncate) FUNCTION(truncate64)
    FUNCTION(ftruncate) FUNCTION(lstat) FUNCTION(fstatat)
    OVERLOADED(open, int (*)(const char*, int, ...))
    OVERLOADED(openat, int (*)(int, const char*, int, ...))
    OVERLOADED(stat, int (*)(const char*, struct stat*))
    OVERLOADED(statfs, int (*)(const char*, struct statfs*))
    OVERLOADED(statvfs, int (*)(const char*, struct statvfs*))
    return nullptr;
}
}
void initializeVirtualShortHooks() { dobby_enable_near_branch_trampoline(); }

namespace {
int failures = 0;
#define CHECK(condition) \
    do { \
        errno = 0; \
        if (condition) break; \
        std::printf("FAILED line %d: %s (%s)\n", __LINE__, #condition, std::strerror(errno)); \
        ++failures; \
    } while (false)

// Past every hook.
bool exists(const std::string& path) {
    struct stat status;
    return syscall(SYS_newfstatat, AT_FDCWD, path.c_str(), &status, AT_SYMLINK_NOFOLLOW) == 0;
}

int (*chainedOriginal)(int, const char*, int);
std::string chainedPath;
int chained(int dir, const char* path, int flags) {
    chainedPath = path;
    return chainedOriginal(dir, path, flags);
}
}

int main(int, char** arguments) {
    std::setbuf(stdout, nullptr);
    const std::string real = arguments[1];
    const std::string guest = "/data/data/org.example.guest";
    initializeVirtualShortHooks();
    installNativePathRedirect(guest.c_str(), real.c_str());
    installNativePathRedirect("/data/user/0/org.example.guest", real.c_str());
    const std::string folder = guest + "/files", file = folder + "/a", link = folder + "/link";
    const std::string second = folder + "/b", third = "/data/user/0/org.example.guest/files/c";
    struct stat status;

    CHECK(mkdir(folder.c_str(), 0700) == 0 && exists(real + "/files"));
    const int fd = open(file.c_str(), O_CREAT | O_RDWR, 0600);
    CHECK(fd >= 0 && write(fd, "hello", 5) == 5);
    close(fd);
    CHECK(chmod(file.c_str(), 0755) == 0);
    CHECK(stat(file.c_str(), &status) == 0 && (status.st_mode & 0777) == 0755);
    CHECK(chown(file.c_str(), getuid(), getgid()) == 0 && lchown(file.c_str(), getuid(), getgid()) == 0);
    CHECK(truncate(file.c_str(), 2) == 0 && stat(file.c_str(), &status) == 0 && status.st_size == 2);
    const timeval times[2] = {{1000, 0}, {1000, 0}};
    CHECK(utimes(file.c_str(), times) == 0 && stat(file.c_str(), &status) == 0 && status.st_mtime == 1000);

    // The kernel follows a link past the hooks: its target must be the real path.
    CHECK(symlink(file.c_str(), link.c_str()) == 0);
    char text[4096];
    const ssize_t length = readlink(link.c_str(), text, sizeof(text));
    CHECK(length > 0 && std::string(text, length) == real + "/files/a");
    CHECK(syscall(SYS_openat, AT_FDCWD, (real + "/files/link").c_str(), O_RDONLY) >= 0);
    CHECK(realpath(file.c_str(), text) && real + "/files/a" == text);
    CHECK(unlink(link.c_str()) == 0 && !exists(real + "/files/link") && exists(real + "/files/a"));

    CHECK(::link(file.c_str(), second.c_str()) == 0 && access(second.c_str(), X_OK) == 0);
    CHECK(renameat(AT_FDCWD, second.c_str(), AT_FDCWD, third.c_str()) == 0 && exists(real + "/files/c"));
    CHECK(rename(third.c_str(), second.c_str()) == 0 && exists(real + "/files/b"));
    CHECK(remove(second.c_str()) == 0 && !exists(real + "/files/b"));
    struct statvfs space;
    CHECK(statvfs(folder.c_str(), &space) == 0 && space.f_blocks > 0);

    // What java.nio and std::filesystem do to empty a folder.
    CHECK(mkdir((folder + "/usr").c_str(), 0700) == 0);
    const int dir = open(folder.c_str(), O_RDONLY | O_DIRECTORY);
    CHECK(dir >= 0 && unlinkat(dir, "usr", AT_REMOVEDIR) == 0 && !exists(real + "/files/usr"));
    CHECK(mkdir((folder + "/usr").c_str(), 0700) == 0 && rmdir((folder + "/usr").c_str()) == 0);
    std::error_code error;
    std::filesystem::create_directories(folder + "/x/y/z", error);
    CHECK(!error && exists(real + "/files/x/y/z"));
    CHECK(std::filesystem::remove_all(folder + "/x", error) == 3 && !exists(real + "/files/x"));

    // Another app whose name starts the same, and everything else, stays as it is.
    CHECK(access((guest + "2").c_str(), F_OK) != 0 && access((guest + ".api").c_str(), F_OK) != 0);
    CHECK(access("/proc/self/maps", R_OK) == 0);

    // The file proxy's hook goes behind this one, and gets the path already mapped.
    const auto original = reinterpret_cast<void**>(&chainedOriginal);
    CHECK(chainNativePathHook(reinterpret_cast<void*>(unlinkat), reinterpret_cast<void*>(chained), original));
    CHECK(unlink(file.c_str()) == 0 && !exists(real + "/files/a") && chainedPath == real + "/files/a");
    CHECK(!chainNativePathHook(reinterpret_cast<void*>(main), reinterpret_cast<void*>(chained), original));

    std::printf("%d failed\n", failures);
    return failures != 0;
}
