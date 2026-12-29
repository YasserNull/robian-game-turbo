#pragma once
// What a changed Vulkan call hands the driver, kept until the call is over. The generated wrappers have one.
#include <cstdint>
#include <vector>
#include <vulkan/vulkan.h>

namespace robian::shader_mods {

struct VulkanKept {
    VkShaderModuleCreateInfo info{};
    const VkShaderModuleCreateInfo* original = nullptr;  // null when nothing was changed
    std::vector<uint32_t> code;
};

}  // namespace robian::shader_mods
