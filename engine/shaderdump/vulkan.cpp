// ShaderDump for Vulkan: SPIR-V however it is handed over (modules, chained to a pipeline's stage,
// shader objects), and the compiled forms (shader object binaries, pipeline binaries, pipeline caches).
#include "store.h"
#include "vulkan_types.h"
#include <android/log.h>
#include <cstring>
#include <vector>

namespace robian::shader_dump {
#include "../renderlog/generated/vulkan_shader_observers.inc"
namespace {
template <class T>
const T* chained(const void* next, VkStructureType type) {
    for (auto* entry = static_cast<const VkBaseInStructure*>(next); entry; entry = entry->pNext)
        if (entry->sType == type) return reinterpret_cast<const T*>(entry);
    return nullptr;
}

const char* stageName(VkShaderStageFlagBits stage) {
    switch (stage) {
        case VK_SHADER_STAGE_VERTEX_BIT:
            return "vertex";
        case VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT:
            return "tess_control";
        case VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT:
            return "tess_evaluation";
        case VK_SHADER_STAGE_GEOMETRY_BIT:
            return "geometry";
        case VK_SHADER_STAGE_FRAGMENT_BIT:
            return "fragment";
        case VK_SHADER_STAGE_COMPUTE_BIT:
            return "compute";
        case VK_SHADER_STAGE_TASK_BIT_EXT:
            return "task";
        case VK_SHADER_STAGE_MESH_BIT_EXT:
            return "mesh";
        case VK_SHADER_STAGE_RAYGEN_BIT_KHR:
            return "raygen";
        case VK_SHADER_STAGE_ANY_HIT_BIT_KHR:
            return "any_hit";
        case VK_SHADER_STAGE_CLOSEST_HIT_BIT_KHR:
            return "closest_hit";
        case VK_SHADER_STAGE_MISS_BIT_KHR:
            return "miss";
        case VK_SHADER_STAGE_INTERSECTION_BIT_KHR:
            return "intersection";
        case VK_SHADER_STAGE_CALLABLE_BIT_KHR:
            return "callable";
        default:
            return "unknown";
    }
}

// The same for SPIR-V's execution models.
const char* modelName(uint32_t model) {
    switch (model) {
        case 0:
            return "vertex";
        case 1:
            return "tess_control";
        case 2:
            return "tess_evaluation";
        case 3:
            return "geometry";
        case 4:
            return "fragment";
        case 5:
            return "compute";
        case 5267:  // NV, then EXT
        case 5364:
            return "task";
        case 5268:
        case 5365:
            return "mesh";
        case 5313:
            return "raygen";
        case 5314:
            return "intersection";
        case 5315:
            return "any_hit";
        case 5316:
            return "closest_hit";
        case 5317:
            return "miss";
        case 5318:
            return "callable";
        default:
            return "unknown";
    }
}

// A module does not say its stage; its entry points do, and they come within the first few words.
std::string spirvStages(const uint32_t* code, size_t bytes) {
    constexpr uint32_t kMagic = 0x07230203;
    constexpr uint32_t kExtension = 10, kImport = 11, kMemoryModel = 14, kEntryPoint = 15, kCapability = 17;
    const size_t words = bytes / 4;
    std::string stages;
    if (words < 5 || code[0] != kMagic) return stages;
    for (size_t at = 5; at < words;) {
        const uint32_t operation = code[at] & 0xffff, length = code[at] >> 16;
        if (length == 0 || length > words - at) break;
        if (operation == kEntryPoint && length > 1) {
            const std::string name = modelName(code[at + 1]);
            if (("," + stages + ",").find("," + name + ",") == std::string::npos)
                stages += (stages.empty() ? "" : ",") + name;
        } else if (operation != kExtension && operation != kImport && operation != kMemoryModel &&
                   operation != kEntryPoint && operation != kCapability) {
            break;  // past the entry points
        }
        at += length;
    }
    return stages;
}

void spirv(const VkShaderModuleCreateInfo& info) {
    if (Store* out = store(); out && info.pCode)
        out->add(Kind::Spirv, info.pCode, info.codeSize, ".spv", spirvStages(info.pCode, info.codeSize));
}

std::string hexBytes(const uint8_t* bytes, uint32_t size) {
    static const char digits[] = "0123456789abcdef";
    std::string text;
    for (uint32_t i = 0; i < size; ++i) {
        text += digits[bytes[i] >> 4];
        text += digits[bytes[i] & 15];
    }
    return text;
}

// An identifier stands for a shader the driver already has in a cache: there is no code to save.
void identifier(const VkPipelineShaderStageModuleIdentifierCreateInfoEXT& info, VkShaderStageFlagBits stage) {
    Store* out = store();
    if (!out || !info.pIdentifier || !info.identifierSize) return;
    out->countIdentifier();
    static std::mutex mutex;
    static auto* logged = new std::set<std::string>();
    const std::string text = hexBytes(info.pIdentifier, info.identifierSize);
    {
        std::lock_guard<std::mutex> lock(mutex);
        if (!logged->insert(text).second) return;
    }
    out->log(ANDROID_LOG_INFO, "vulkan module_identifier %s stage %s: a pipeline names the shader without its code",
             text.c_str(), stageName(stage));
}

void stage(const VkPipelineShaderStageCreateInfo& info) {
    // With a module its code was seen as the module was made, and what is chained does not count.
    if (info.module != VK_NULL_HANDLE) return;
    if (const auto* code = chained<VkShaderModuleCreateInfo>(info.pNext, VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO))
        spirv(*code);
    if (const auto* named = chained<VkPipelineShaderStageModuleIdentifierCreateInfoEXT>(
            info.pNext, VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_MODULE_IDENTIFIER_CREATE_INFO_EXT))
        identifier(*named, info.stage);
}

// Whether the driver reads the stages. A pipeline put together from libraries, or one with only the
// vertex input or the fragment output of one, may leave garbage in pStages.
bool hasStages(const VkGraphicsPipelineCreateInfo& info) {
    if (const auto* library = chained<VkGraphicsPipelineLibraryCreateInfoEXT>(
            info.pNext, VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_LIBRARY_CREATE_INFO_EXT))
        return library->flags & (VK_GRAPHICS_PIPELINE_LIBRARY_PRE_RASTERIZATION_SHADERS_BIT_EXT |
                                 VK_GRAPHICS_PIPELINE_LIBRARY_FRAGMENT_SHADER_BIT_EXT);
    const auto* flags = chained<VkPipelineCreateFlags2CreateInfoKHR>(
        info.pNext, VK_STRUCTURE_TYPE_PIPELINE_CREATE_FLAGS_2_CREATE_INFO_KHR);
    if (flags ? (flags->flags & VK_PIPELINE_CREATE_2_LIBRARY_BIT_KHR) != 0
              : (info.flags & VK_PIPELINE_CREATE_LIBRARY_BIT_KHR) != 0)
        return false;
    const auto* linked =
        chained<VkPipelineLibraryCreateInfoKHR>(info.pNext, VK_STRUCTURE_TYPE_PIPELINE_LIBRARY_CREATE_INFO_KHR);
    return !linked || linked->libraryCount == 0;
}

void pipelineBinary(const VkPipelineBinaryKeyKHR* key, const void* data, size_t size) {
    if (Store* out = store())
        out->add(Kind::PipelineBinary, data, size, ".bin", {},
                 key ? hexBytes(key->key, key->keySize < sizeof(key->key) ? key->keySize : uint32_t(sizeof(key->key)))
                     : std::string());
}
}  // namespace

// ---- What the game hands over: read before the driver has it, so it is kept whatever comes of the call ----

void before_vkCreateShaderModule(VkDevice, const VkShaderModuleCreateInfo* info, const VkAllocationCallbacks*,
                                 VkShaderModule*) {
    if (info) spirv(*info);
}
void before_vkCreateGraphicsPipelines(VkDevice, VkPipelineCache, uint32_t count,
                                      const VkGraphicsPipelineCreateInfo* infos, const VkAllocationCallbacks*,
                                      VkPipeline*) {
    for (uint32_t i = 0; infos && i < count; ++i)
        if (hasStages(infos[i]))
            for (uint32_t s = 0; infos[i].pStages && s < infos[i].stageCount; ++s) stage(infos[i].pStages[s]);
}
void before_vkCreateComputePipelines(VkDevice, VkPipelineCache, uint32_t count,
                                     const VkComputePipelineCreateInfo* infos, const VkAllocationCallbacks*,
                                     VkPipeline*) {
    for (uint32_t i = 0; infos && i < count; ++i) stage(infos[i].stage);
}
void before_vkCreateRayTracingPipelinesKHR(VkDevice, VkDeferredOperationKHR, VkPipelineCache, uint32_t count,
                                           const VkRayTracingPipelineCreateInfoKHR* infos, const VkAllocationCallbacks*,
                                           VkPipeline*) {
    for (uint32_t i = 0; infos && i < count; ++i)
        for (uint32_t s = 0; infos[i].pStages && s < infos[i].stageCount; ++s) stage(infos[i].pStages[s]);
}
void before_vkCreateShadersEXT(VkDevice, uint32_t count, const VkShaderCreateInfoEXT* infos,
                               const VkAllocationCallbacks*, VkShaderEXT*) {
    Store* out = store();
    for (uint32_t i = 0; out && infos && i < count; ++i)
        out->add(Kind::ShaderObject, infos[i].pCode, infos[i].codeSize,
                 infos[i].codeType == VK_SHADER_CODE_TYPE_SPIRV_EXT ? ".spirv.bin" : ".binary.bin",
                 stageName(infos[i].stage));
}
void before_vkCreatePipelineBinariesKHR(VkDevice, const VkPipelineBinaryCreateInfoKHR* info,
                                        const VkAllocationCallbacks*, VkPipelineBinaryHandlesInfoKHR*) {
    const VkPipelineBinaryKeysAndDataKHR* given = info ? info->pKeysAndDataInfo : nullptr;
    if (!given || !given->pPipelineBinaryData) return;
    for (uint32_t i = 0; i < given->binaryCount; ++i)
        pipelineBinary(given->pPipelineBinaryKeys ? &given->pPipelineBinaryKeys[i] : nullptr,
                       given->pPipelineBinaryData[i].pData, given->pPipelineBinaryData[i].dataSize);
}
void before_vkCreatePipelineCache(VkDevice, const VkPipelineCacheCreateInfo* info, const VkAllocationCallbacks*,
                                  VkPipelineCache*) {
    if (Store* out = store(); out && info)
        out->addUnhashed(Kind::PipelineCache, info->pInitialData, info->initialDataSize, ".bin");
}

// ---- What the driver gives back ----

void after_vkGetPipelineBinaryDataKHR(VkResult result, VkDevice, const VkPipelineBinaryDataInfoKHR*,
                                      VkPipelineBinaryKeyKHR* key, size_t* size, void* data) {
    if (result == VK_SUCCESS && size && data) pipelineBinary(key, data, *size);
}
void after_vkGetPipelineCacheData(VkResult result, VkDevice, VkPipelineCache, size_t* size, void* data) {
    // VK_INCOMPLETE is a cache cut short to the game's buffer, not one a driver would load.
    if (Store* out = store(); out && result == VK_SUCCESS && size && data)
        out->addUnhashed(Kind::PipelineCache, data, *size, ".bin");
}

}  // namespace robian::shader_dump
