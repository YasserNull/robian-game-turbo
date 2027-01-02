#pragma once

// Maps guest filesystem paths into their virtual destinations before libc accesses storage.
void installSandboxPaths(const char* destination);
void installNativePathRedirect(const char* source, const char* destination);

// Dobby hooks a function once. Puts |replacement| behind this file's hook of |symbol|, where it gets
// paths already mapped, and gives it the original. False when this file does not hook |symbol|.
bool chainNativePathHook(void* symbol, void* replacement, void** original);
