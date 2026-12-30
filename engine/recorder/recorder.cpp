// The recorder's settings and the life of a recording.
#include "recorder.h"
#include <atomic>
#include <mutex>

namespace robian::recorder {
namespace {
std::mutex gLock;
Settings gSettings;  // under gLock
std::atomic<bool> gWanted{false};
}  // namespace

Settings settings() {
    std::lock_guard<std::mutex> lock(gLock);
    return gSettings;
}

bool wanted() { return gWanted.load(std::memory_order_relaxed); }

void configure(const Settings& read) {
    std::lock_guard<std::mutex> lock(gLock);
    Settings settings = read;
    if (!settings.hasSession) settings.session = gSettings.session;
    settings.hasSession = true;
    if (settings == gSettings) return;
    gSettings = settings;
    gWanted.store(settings.enabled, std::memory_order_relaxed);
}

}  // namespace robian::recorder
