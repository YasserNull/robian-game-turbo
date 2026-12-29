#include "driver.h"
#include <dlfcn.h>

namespace robian::render_log {
namespace {
void* (*gLookup)(const char*) = nullptr;
}

void* driverFunction(const char* name) {
    if (gLookup) return gLookup(name);
    static void* const libraries[] = {dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL),
                                      dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL),
                                      dlopen("libEGL.so", RTLD_NOW | RTLD_LOCAL)};
    for (void* library : libraries)
        if (void* symbol = library ? dlsym(library, name) : nullptr) return symbol;
    return nullptr;
}

void setDriverLookup(void* (*lookup)(const char* name)) { gLookup = lookup; }

}  // namespace robian::render_log
