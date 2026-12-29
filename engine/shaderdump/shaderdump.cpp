#include "shaderdump.h"
#include "store.h"
#include <android/log.h>

namespace robian::shader_dump {
namespace {
std::mutex gStartMutex;
// Never deleted: the game's threads and the writer may still be here while the process exits.
std::atomic<Store*> gStore{nullptr};

// It becomes a folder's name, so no path in it.
bool validPackage(const std::string& package) {
    if (package.empty() || package.size() > 255 || package.front() == '.') return false;
    for (const char c : package)
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' ||
              c == '-'))
            return false;
    return true;
}
}  // namespace

void start(const Options& options) {
    std::lock_guard<std::mutex> lock(gStartMutex);
    if (gStore.load(std::memory_order_relaxed)) return;
    if (!validPackage(options.package)) {
        __android_log_print(ANDROID_LOG_WARN, "ShaderDump", "off: \"%s\" is not a package name",
                            options.package.c_str());
        return;
    }
    gStore.store(new Store(options), std::memory_order_release);
}

Store* store() { return gStore.load(std::memory_order_acquire); }

bool active() {
    const Store* running = store();
    return running && running->open();
}

void flush() {
    if (Store* running = store()) running->flush();
}

}  // namespace robian::shader_dump
