// Built instead of the Vulkan checks where vulkan/vulkan.h is missing.
#include "checks.h"
#include "renderlog/internal.h"

namespace robian::render_log {
const Table& vulkanTable() {
    static const Table table{Api::Vulkan, "vulkan", nullptr, 0, nullptr, nullptr};
    return table;
}
void vulkanFrameEnd(bool) {}
void vulkanMapRequest() {}
}  // namespace robian::render_log
namespace shaderdump_test {
std::vector<Check> vulkanChecks() {
    return {{"vulkan", [] { return std::string("skip: built without vulkan/vulkan.h (pkg install vulkan-headers)"); }}};
}
}  // namespace shaderdump_test
