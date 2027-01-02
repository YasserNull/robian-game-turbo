// ShaderMods in vkCreateShaderModule, with a made-up driver function that tells what it was given.
#include "checks.h"
#include "renderlog/renderlog.h"
#include <vulkan/vulkan.h>
#include <cstring>

namespace shadermods_test {
namespace {
// One entry point "main" of a compute shader, and a name to tell the modules apart.
std::vector<uint32_t> module(uint32_t name, bool constant = false) {
    std::vector<uint32_t> code{0x07230203, 0x00010000, 0, 100,          0,  5u << 16 | 15, 5,
                               1,          0x6e69616d, 0, 3u << 16 | 5, 90, name};
    if (constant)
        for (const uint32_t word : {4u << 16 | 71, 11u, 1u, 3u, 3u << 16 | 22, 3u, 32u, 4u << 16 | 50, 3u, 11u, 0u})
            code.push_back(word);
    return code;
}
const std::vector<uint32_t> kGame = module(1), kModded = module(2, true), kRefusedGame = module(3),
                            kRefused = module(4), kUntouched = module(5);

struct Given {
    const VkShaderModuleCreateInfo* info;  // to compare only: gone after the call
    VkShaderModuleCreateFlags flags;
    std::vector<uint32_t> code;
};
std::vector<Given> gGiven;
VkResult VKAPI_CALL driver(VkDevice, const VkShaderModuleCreateInfo* info, const VkAllocationCallbacks*,
                           VkShaderModule* made) {
    gGiven.push_back({info, info->flags, {info->pCode, info->pCode + info->codeSize / 4}});
    if (gGiven.back().code == kRefused) return VK_ERROR_INVALID_SHADER_NV;
    std::memset(made, 7, sizeof(*made));
    return VK_SUCCESS;
}

VkResult create(const std::vector<uint32_t>& code, VkShaderModuleCreateInfo& info) {
    static const auto wrapped = reinterpret_cast<PFN_vkCreateShaderModule>(
        robian::render_log::route("vkCreateShaderModule", reinterpret_cast<void*>(driver)));
    gGiven.clear();
    info = {VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    info.flags = 5;
    info.codeSize = code.size() * 4;
    info.pCode = code.data();
    VkShaderModule made{};
    return wrapped(VkDevice{}, &info, nullptr, &made);
}

std::string changes() {
    VkShaderModuleCreateInfo info;
    if (create(kGame, info) != VK_SUCCESS || gGiven.size() != 1) return "another answer than the driver's";
    std::vector<uint32_t> want = kModded;
    want.back() = 0x3f400000;  // 0.75, of the setting
    if (gGiven[0].code != want) return "the driver has not the mod's module with its constant";
    if (gGiven[0].info == &info || gGiven[0].flags != 5) return "the rest of the game's structure is lost";
    if (info.pCode != kGame.data() || info.codeSize != kGame.size() * 4) return "the game's structure is changed";
    if (create(kUntouched, info) != VK_SUCCESS || gGiven.size() != 1 || gGiven[0].info != &info)
        return "a module of no mod is not passed on as it is";
    return "";
}
std::string givesBack() {
    VkShaderModuleCreateInfo info;
    if (create(kRefusedGame, info) != VK_SUCCESS) return "the game sees the mod's module fail";
    if (gGiven.size() != 2 || gGiven[0].code != kRefused || gGiven[1].info != &info)
        return "the game's own is not made after it";
    return logged("refuses a changed module") ? "" : "no line about it";
}
std::string wrongCalls() {
    VkShaderModuleCreateInfo info;
    std::vector<uint32_t> none;
    return create(none, info) == VK_SUCCESS && gGiven[0].info == &info ? "" : "an empty module is not passed on";
}
}  // namespace

std::vector<TestMod> vulkanMods() {
    return {{"vulkan", Plan("vulkan")
                           .line("setting size float 0.75 0 1")
                           .line("constant size 3")
                           .block("spirv " + hashOf(bytesOf(kGame)), bytesOf(kModded))
                           .block("spirv " + hashOf(bytesOf(kRefusedGame)), bytesOf(kRefused))
                           .end()}};
}
std::vector<Check> vulkanChecks() {
    return {{"vulkan/changes-modules", changes},
            {"vulkan/module-the-driver-refuses", givesBack},
            {"vulkan/wrong-calls", wrongCalls}};
}

}  // namespace shadermods_test
