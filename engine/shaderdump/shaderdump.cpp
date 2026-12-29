#include "shaderdump.h"
#include "store.h"

namespace robian::shader_dump {
namespace {
std::mutex gStartMutex;
// Never deleted: the game's threads and the writer may still be here while the process exits.
std::atomic<Store*> gStore{nullptr};
}  // namespace

void start(const Options& options) {
    std::lock_guard<std::mutex> lock(gStartMutex);
    if (options.folder.empty() || gStore.load(std::memory_order_relaxed)) return;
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
