#pragma once
// The driver's own GLES and EGL functions, for what the wrappers call and that calls the driver itself
// (ShaderDump, ShaderMods). By name: the Magisk build turns the GL names into macros.

namespace robian::render_log {

void* driverFunction(const char* name);
// Tests: where driverFunction looks instead. Call it before anything asks for a function.
void setDriverLookup(void* (*lookup)(const char* name));

// Sets |function| to the driver's |name|; false when there is none.
template <class F>
bool findDriver(F& function, const char* name) {
    void* symbol = driverFunction(name);
    function = reinterpret_cast<F>(symbol);
    return symbol != nullptr;
}

}  // namespace robian::render_log
