// ShaderMods for Vulkan: the SPIR-V of a shader module.
#include "journal.h"
#include "state.h"
#include "vulkan_kept.h"
#include "../shader_hash.h"
#include "../shaderdump/vulkan_types.h"
#include <android/log.h>

namespace robian::shader_mods {
#include "../renderlog/generated/vulkan_mod_changes.inc"

void change_vkCreateShaderModule(VulkanKept& kept, VkDevice&, const VkShaderModuleCreateInfo*& info,
                                 const VkAllocationCallbacks*&, VkShaderModule*&) {
    if (!info || !info->pCode || info->codeSize % 4) return;
    const State& mods = *state();
    const std::string by = changeSpirv(mods.mods, mods.values, engine::shaderHash(info->pCode, info->codeSize),
                                       info->pCode, info->codeSize / 4, kept.code, note);
    if (journal::on())
        journal::detail("shader vulkan %016llx, %zu bytes: %s%s",
                        static_cast<unsigned long long>(engine::shaderHash(info->pCode, info->codeSize)),
                        size_t(info->codeSize), by.empty() ? "left alone" : "changed by ", by.c_str());
    if (by.empty()) return;
    kept.original = info;
    kept.info = *info;
    kept.info.pCode = kept.code.data();
    kept.info.codeSize = kept.code.size() * 4;
    info = &kept.info;
}
void done_vkCreateShaderModule(VulkanKept& kept, PFN_vkCreateShaderModule create, VkResult& result, VkDevice& device,
                               const VkShaderModuleCreateInfo*& info, const VkAllocationCallbacks*& allocator,
                               VkShaderModule*& module) {
    if (!kept.original) return;
    info = kept.original;
    if (result == VK_SUCCESS) return;
    log(ANDROID_LOG_ERROR, "the driver refuses a changed module (%d); the game gets its own", int(result));
    result = create(device, info, allocator, module);
}

}  // namespace robian::shader_mods
