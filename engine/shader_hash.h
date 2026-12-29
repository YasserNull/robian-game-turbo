#pragma once
// The hash that names a shader everywhere in the engine: in RenderLog's lines and
// in the names of the files ShaderDump writes. One function, so the two always agree.
#include <cstddef>
#include <cstdint>

namespace robian::engine {
// 64-bit FNV-1a, printed as 16 hex digits. The starting value is the one RenderLog has always
// used, which is not the published offset basis (14695981039346656037): a hash from another tool
// will not match. Changing it renames every shader in older logs and dumps.
constexpr uint64_t kShaderHashStart = 1469598103934665603ull;

// |hash| continues an earlier part, so data in several pieces hashes as if it were joined.
inline uint64_t shaderHash(const void* data, size_t size, uint64_t hash = kShaderHashStart) {
    const auto* bytes = static_cast<const unsigned char*>(data);
    for (size_t i = 0; bytes && i < size; ++i) hash = (hash ^ bytes[i]) * 1099511628211ull;
    return hash;
}
}  // namespace robian::engine
