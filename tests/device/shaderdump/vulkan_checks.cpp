// ShaderDump on the phone's Vulkan driver, and with made-up driver functions for what few phones
// have: pipeline binaries, ray tracing, module identifiers, pipelines put together from libraries.
#include "checks.h"
#include "renderlog/renderlog.h"
#include "shaderdump/shaderdump.h"
#include "shaderdump/vulkan_types.h"
#include <dlfcn.h>
#include <cstdlib>
#include <cstring>

namespace shaderdump_test {
namespace {
using robian::render_log::route;

template <class F>
F wrapped(const char* name, F function) {
    return reinterpret_cast<F>(route(name, reinterpret_cast<void*>(function)));
}
std::string bytesOf(const void* data, size_t size) { return {static_cast<const char*>(data), size}; }

// The smallest compute shader there is: "void main() {}". |mark| makes another one of it.
std::vector<uint32_t> computeShader(uint32_t mark) {
    return {
        0x07230203, 0x00010000, mark,       5,          0,     // magic, version 1.0, generator, bound
        0x00020011, 1,                                         // OpCapability Shader
        0x0003000e, 0,          1,                             // OpMemoryModel Logical GLSL450
        0x0005000f, 5,          4,          0x6e69616d, 0,     // OpEntryPoint GLCompute %4 "main"
        0x00060010, 4,          17,         1,          1, 1,  // OpExecutionMode %4 LocalSize 1 1 1
        0x00020013, 1,                                         // %1 = OpTypeVoid
        0x00030021, 2,          1,                             // %2 = OpTypeFunction %1
        0x00050036, 1,          4,          0,          2,     // %4 = OpFunction %1 None %2
        0x000200f8, 3,          0x000100fd, 0x00010038,        // %3 = OpLabel, OpReturn, OpFunctionEnd
    };
}
std::string expectSpirv(const std::vector<uint32_t>& code, const std::string& stage) {
    robian::shader_dump::flush();
    return expectItem(dumpFolder(), "vulkan", "spirv", bytesOf(code.data(), code.size() * 4), ".spv", stage, "-");
}

// ---- The phone's driver ----

#define SHADERDUMP_VULKAN(X)                                                                      \
    X(CreateShaderModule)                                                                         \
    X(DestroyShaderModule)                                                                        \
    X(CreatePipelineLayout) X(DestroyPipelineLayout) X(CreateComputePipelines) X(DestroyPipeline) \
        X(CreatePipelineCache) X(DestroyPipelineCache) X(GetPipelineCacheData) X(DestroyDevice)

class Device {
public:
    static Device& get() {
        static Device device;
        return device;
    }
    std::string error;
    VkDevice handle{};
    std::vector<VkExtensionProperties> extensions;
    bool shaderObjects = false, chainedModules = false;
    PFN_vkGetDeviceProcAddr getDeviceProcAddr = nullptr;

    template <class F>
    F function(const char* name, bool through) const {
        const auto found = reinterpret_cast<F>(getDeviceProcAddr(handle, name));
        return through && found ? wrapped(name, found) : found;
    }

private:
    Device() {
        const char* forced = std::getenv("SHADERDUMP_VULKAN_LIB");
        void* library = nullptr;
        for (const char* name : {forced               ? forced
                                 : sizeof(void*) == 8 ? "/system/lib64/libvulkan.so"
                                                      : "/system/lib/libvulkan.so",
                                 "libvulkan.so.1", "libvulkan.so"})
            if (!library) library = dlopen(name, RTLD_NOW);
        const auto getInstanceProcAddr =
            library ? reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(library, "vkGetInstanceProcAddr")) : nullptr;
        if (!getInstanceProcAddr) {
            error = "no Vulkan library";
            return;
        }
        const auto createInstance =
            reinterpret_cast<PFN_vkCreateInstance>(getInstanceProcAddr(nullptr, "vkCreateInstance"));
        VkApplicationInfo application{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        application.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        info.pApplicationInfo = &application;
        VkInstance instance{};
        if (!createInstance || createInstance(&info, nullptr, &instance) != VK_SUCCESS) {
            error = "no Vulkan 1.1 instance";
            return;
        }
        const auto find = [&](auto& function, const char* name) {
            function =
                reinterpret_cast<std::remove_reference_t<decltype(function)>>(getInstanceProcAddr(instance, name));
        };
        PFN_vkEnumeratePhysicalDevices enumerate;
        PFN_vkEnumerateDeviceExtensionProperties enumerateExtensions;
        PFN_vkGetPhysicalDeviceFeatures2 features;
        PFN_vkCreateDevice createDevice;
        find(enumerate, "vkEnumeratePhysicalDevices");
        find(enumerateExtensions, "vkEnumerateDeviceExtensionProperties");
        find(features, "vkGetPhysicalDeviceFeatures2");
        find(createDevice, "vkCreateDevice");
        find(getDeviceProcAddr, "vkGetDeviceProcAddr");
        uint32_t count = 1;
        VkPhysicalDevice physical{};
        if (enumerate(instance, &count, &physical) < 0 || !count) {
            error = "no Vulkan device";
            return;
        }
        enumerateExtensions(physical, nullptr, &count, nullptr);
        extensions.resize(count);
        enumerateExtensions(physical, nullptr, &count, extensions.data());

        VkPhysicalDeviceShaderObjectFeaturesEXT objects{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SHADER_OBJECT_FEATURES_EXT};
        VkPhysicalDeviceMaintenance5FeaturesKHR maintenance{
            VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_5_FEATURES_KHR};
        VkPhysicalDeviceDynamicRenderingFeatures rendering{
            VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES};
        VkPhysicalDeviceFeatures2 wanted{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
        std::vector<const char*> names;
        if (has("VK_KHR_dynamic_rendering")) {
            names.push_back("VK_KHR_dynamic_rendering");
            for (const char* needed : {"VK_KHR_depth_stencil_resolve", "VK_KHR_create_renderpass2"})
                if (has(needed)) names.push_back(needed);
            rendering.pNext = wanted.pNext;
            wanted.pNext = &rendering;
            if (has("VK_EXT_shader_object")) {
                names.push_back("VK_EXT_shader_object");
                objects.pNext = wanted.pNext;
                wanted.pNext = &objects;
            }
            if (has("VK_KHR_maintenance5")) {
                names.push_back("VK_KHR_maintenance5");
                maintenance.pNext = wanted.pNext;
                wanted.pNext = &maintenance;
            }
        }
        features(physical, &wanted);
        shaderObjects = objects.shaderObject;
        chainedModules = maintenance.maintenance5;
        wanted.features = {};
        const float priority = 1.f;
        VkDeviceQueueCreateInfo queue{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        queue.queueCount = 1;
        queue.pQueuePriorities = &priority;
        VkDeviceCreateInfo create{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        create.pNext = &wanted;
        create.queueCreateInfoCount = 1;
        create.pQueueCreateInfos = &queue;
        create.enabledExtensionCount = uint32_t(names.size());
        create.ppEnabledExtensionNames = names.data();
        const VkResult result = createDevice(physical, &create, nullptr, &handle);
        if (result != VK_SUCCESS) error = "no Vulkan device: " + std::to_string(result);
    }
    bool has(const char* name) const {
        for (const VkExtensionProperties& extension : extensions)
            if (!std::strcmp(extension.extensionName, name)) return true;
        return false;
    }
};

// A module, a cache filled by a compute pipeline, its data, and a cache made of that data.
struct Run {
    std::vector<int> results;
    std::string cache;
};
Run pipelineRun(bool through, const std::vector<uint32_t>& code) {
    const Device& device = Device::get();
#define SHADERDUMP_FIND(name) const auto name = device.function<PFN_vk##name>("vk" #name, through);
    SHADERDUMP_VULKAN(SHADERDUMP_FIND)
#undef SHADERDUMP_FIND
    (void)DestroyDevice;
    Run run;
    VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    info.codeSize = code.size() * 4;
    info.pCode = code.data();
    VkShaderModule module{};
    run.results.push_back(CreateShaderModule(device.handle, &info, nullptr, &module));
    VkPipelineLayoutCreateInfo layoutInfo{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    VkPipelineLayout layout{};
    run.results.push_back(CreatePipelineLayout(device.handle, &layoutInfo, nullptr, &layout));
    VkPipelineCacheCreateInfo cacheInfo{VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
    VkPipelineCache cache{}, second{};
    run.results.push_back(CreatePipelineCache(device.handle, &cacheInfo, nullptr, &cache));
    VkComputePipelineCreateInfo pipelineInfo{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    pipelineInfo.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    pipelineInfo.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    pipelineInfo.stage.module = module;
    pipelineInfo.stage.pName = "main";
    pipelineInfo.layout = layout;
    VkPipeline pipeline{};
    run.results.push_back(CreateComputePipelines(device.handle, cache, 1, &pipelineInfo, nullptr, &pipeline));
    size_t size = 0;
    run.results.push_back(GetPipelineCacheData(device.handle, cache, &size, nullptr));
    run.cache.resize(size);
    run.results.push_back(GetPipelineCacheData(device.handle, cache, &size, &run.cache[0]));
    run.cache.resize(size);
    run.results.push_back(int(size));
    cacheInfo.initialDataSize = run.cache.size();
    cacheInfo.pInitialData = run.cache.data();
    run.results.push_back(CreatePipelineCache(device.handle, &cacheInfo, nullptr, &second));
    DestroyPipelineCache(device.handle, second, nullptr);
    DestroyPipelineCache(device.handle, cache, nullptr);
    DestroyPipeline(device.handle, pipeline, nullptr);
    DestroyPipelineLayout(device.handle, layout, nullptr);
    DestroyShaderModule(device.handle, module, nullptr);
    return run;
}

std::string moduleAndCache() {
    if (!Device::get().error.empty()) return "skip: " + Device::get().error;
    const std::vector<uint32_t> code = computeShader(1);
    const Run plain = pipelineRun(false, code), through = pipelineRun(true, code);
    if (plain.results != through.results) return "other results";
    for (size_t i = 0; i < plain.results.size(); ++i)
        if (i != 6 && plain.results[i] != VK_SUCCESS)
            return "call " + std::to_string(i) + " answers " + std::to_string(plain.results[i]);
    const std::string answer = expectSpirv(code, "compute");
    if (!answer.empty()) return answer;
    return expectItem(dumpFolder(), "vulkan", "pipeline_cache", through.cache, ".bin", "-", "-");
}

// maintenance5: the pipeline's stage carries the code itself, with no module.
std::string chainedModule() {
    const Device& device = Device::get();
    if (!device.error.empty()) return "skip: " + device.error;
    if (!device.chainedModules) return "skip: this driver has no VK_KHR_maintenance5";
    const std::vector<uint32_t> code = computeShader(2);
    VkResult results[2];
    for (const bool through : {false, true}) {
        const auto createLayout = device.function<PFN_vkCreatePipelineLayout>("vkCreatePipelineLayout", through);
        const auto createPipelines = device.function<PFN_vkCreateComputePipelines>("vkCreateComputePipelines", through);
        VkPipelineLayoutCreateInfo layoutInfo{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        module.codeSize = code.size() * 4;
        module.pCode = code.data();
        VkComputePipelineCreateInfo info{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
        info.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
        info.stage.pNext = &module;
        info.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        info.stage.pName = "main";
        createLayout(device.handle, &layoutInfo, nullptr, &info.layout);
        VkPipeline pipeline{};
        results[through] = createPipelines(device.handle, VK_NULL_HANDLE, 1, &info, nullptr, &pipeline);
        device.function<PFN_vkDestroyPipeline>("vkDestroyPipeline", false)(device.handle, pipeline, nullptr);
        device.function<PFN_vkDestroyPipelineLayout>("vkDestroyPipelineLayout", false)(device.handle, info.layout,
                                                                                       nullptr);
    }
    if (results[0] != VK_SUCCESS || results[1] != VK_SUCCESS)
        return "results " + std::to_string(results[0]) + " and " + std::to_string(results[1]);
    return expectSpirv(code, "compute");
}

// A shader object from SPIR-V, and one from the driver's own binary of it.
std::string shaderObject() {
    const Device& device = Device::get();
    if (!device.error.empty()) return "skip: " + device.error;
    if (!device.shaderObjects) return "skip: this driver has no VK_EXT_shader_object";
    const std::vector<uint32_t> code = computeShader(3);
    const auto getBinary = device.function<PFN_vkGetShaderBinaryDataEXT>("vkGetShaderBinaryDataEXT", true);
    const auto destroy = device.function<PFN_vkDestroyShaderEXT>("vkDestroyShaderEXT", true);
    std::string binary;
    std::vector<int> results[2];
    for (const bool through : {false, true}) {
        const auto create = device.function<PFN_vkCreateShadersEXT>("vkCreateShadersEXT", through);
        VkShaderCreateInfoEXT info{VK_STRUCTURE_TYPE_SHADER_CREATE_INFO_EXT};
        info.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        info.codeType = VK_SHADER_CODE_TYPE_SPIRV_EXT;
        info.codeSize = code.size() * 4;
        info.pCode = code.data();
        info.pName = "main";
        VkShaderEXT shader{};
        results[through].push_back(create(device.handle, 1, &info, nullptr, &shader));
        size_t size = 0;
        getBinary(device.handle, shader, &size, nullptr);
        binary.resize(size + 16);
        // Its address must be a multiple of 16.
        char* aligned = &binary[0] + (16 - reinterpret_cast<uintptr_t>(&binary[0]) % 16) % 16;
        results[through].push_back(getBinary(device.handle, shader, &size, aligned));
        results[through].push_back(int(size));
        destroy(device.handle, shader, nullptr);
        info.codeType = VK_SHADER_CODE_TYPE_BINARY_EXT;
        info.codeSize = size;
        info.pCode = aligned;
        results[through].push_back(create(device.handle, 1, &info, nullptr, &shader));
        destroy(device.handle, shader, nullptr);
        binary = std::string(aligned, size);
    }
    if (results[0] != results[1]) return "other results";
    for (const int i : {0, 1, 3})
        if (results[1][size_t(i)] != VK_SUCCESS)
            return "call " + std::to_string(i) + " answers " + std::to_string(results[1][size_t(i)]);
    robian::shader_dump::flush();
    const std::string answer = expectItem(dumpFolder(), "vulkan", "shader_object",
                                          bytesOf(code.data(), code.size() * 4), ".spirv.bin", "compute", "-");
    return answer.empty() ? expectItem(dumpFolder(), "vulkan", "shader_object", binary, ".binary.bin", "compute", "-")
                          : answer;
}

// ---- Made-up driver functions ----

const void* gGiven = nullptr;  // the structure the driver function was called with
VKAPI_ATTR VkResult VKAPI_CALL graphicsPipelines(VkDevice, VkPipelineCache, uint32_t,
                                                 const VkGraphicsPipelineCreateInfo* infos,
                                                 const VkAllocationCallbacks*, VkPipeline*) {
    gGiven = infos;
    return VK_ERROR_OUT_OF_DEVICE_MEMORY;
}
VKAPI_ATTR VkResult VKAPI_CALL rayTracingPipelines(VkDevice, VkDeferredOperationKHR, VkPipelineCache, uint32_t,
                                                   const VkRayTracingPipelineCreateInfoKHR* infos,
                                                   const VkAllocationCallbacks*, VkPipeline*) {
    gGiven = infos;
    return VK_OPERATION_DEFERRED_KHR;
}
VKAPI_ATTR VkResult VKAPI_CALL createBinaries(VkDevice, const VkPipelineBinaryCreateInfoKHR* info,
                                              const VkAllocationCallbacks*, VkPipelineBinaryHandlesInfoKHR*) {
    gGiven = info;
    return VK_SUCCESS;
}
const char kBinary[] = "a pipeline's binary";
VKAPI_ATTR VkResult VKAPI_CALL getBinary(VkDevice, const VkPipelineBinaryDataInfoKHR*, VkPipelineBinaryKeyKHR* key,
                                         size_t* size, void* data) {
    key->keySize = 4;
    std::memcpy(key->key, "\x01\x20\xab\xff", 4);
    const size_t room = *size;
    *size = sizeof(kBinary);
    if (!data) return VK_SUCCESS;
    std::memcpy(data, kBinary, room < sizeof(kBinary) ? room : sizeof(kBinary));
    return room < sizeof(kBinary) ? VkResult(-1000483000) : VK_SUCCESS;  // VK_ERROR_NOT_ENOUGH_SPACE_KHR
}
VKAPI_ATTR VkResult VKAPI_CALL getCache(VkDevice, VkPipelineCache, size_t* size, void* data) {
    if (data) std::memcpy(data, "a cache cut short", *size);
    return VK_INCOMPLETE;
}
template <int N>
VKAPI_ATTR VkResult VKAPI_CALL createModule(VkDevice, const VkShaderModuleCreateInfo*, const VkAllocationCallbacks*,
                                            VkShaderModule*) {
    return VkResult(N);
}

VkPipelineShaderStageCreateInfo stageWith(const void* next, VkShaderStageFlagBits stage) {
    VkPipelineShaderStageCreateInfo info{VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};
    info.pNext = next;
    info.stage = stage;
    info.pName = "main";
    return info;
}

std::string graphicsStages() {
    const auto create = wrapped("vkCreateGraphicsPipelines", &graphicsPipelines);
    if (create == &graphicsPipelines) return "not wrapped";
    const std::vector<uint32_t> code = computeShader(4), ignored = computeShader(5);
    VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    module.codeSize = code.size() * 4;
    module.pCode = code.data();
    // With a module the chained code does not count.
    VkShaderModuleCreateInfo unused = module;
    unused.pCode = ignored.data();
    const uint8_t name[] = {0xde, 0xad, 0x00, 0x42};
    VkPipelineShaderStageModuleIdentifierCreateInfoEXT identifier{
        VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_MODULE_IDENTIFIER_CREATE_INFO_EXT};
    identifier.identifierSize = sizeof(name);
    identifier.pIdentifier = name;
    VkPipelineShaderStageCreateInfo stages[] = {stageWith(&module, VK_SHADER_STAGE_VERTEX_BIT),
                                                stageWith(&identifier, VK_SHADER_STAGE_FRAGMENT_BIT),
                                                stageWith(&unused, VK_SHADER_STAGE_FRAGMENT_BIT)};
    std::memset(&stages[2].module, 1, sizeof(stages[2].module));
    VkGraphicsPipelineCreateInfo info{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
    info.stageCount = 3;
    info.pStages = stages;
    const int before = logged("vulkan module_identifier dead0042 stage fragment");
    for (int i = 0; i < 2; ++i)
        if (create({}, {}, 1, &info, nullptr, nullptr) != VK_ERROR_OUT_OF_DEVICE_MEMORY || gGiven != &info)
            return "the call is not passed on as it is";
    std::string answer = expectSpirv(code, "compute");  // the entry point's stage, whatever the pipeline says
    if (!answer.empty()) return answer;
    if (find(indexOf(dumpFolder()), "spirv", hashOf(bytesOf(ignored.data(), ignored.size() * 4))))
        return "code the driver ignores is dumped";
    const int lines = logged("vulkan module_identifier dead0042 stage fragment") - before;
    return lines == 1 ? "" : "the identifier is logged " + std::to_string(lines) + " times";
}

// A pipeline that has no stages of its own may have anything in pStages.
std::string libraryPipelines() {
    const auto create = wrapped("vkCreateGraphicsPipelines", &graphicsPipelines);
    const auto* garbage = reinterpret_cast<const VkPipelineShaderStageCreateInfo*>(uintptr_t(0x10));
    VkGraphicsPipelineCreateInfo info{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
    info.stageCount = 2;
    info.pStages = garbage;
    VkGraphicsPipelineLibraryCreateInfoEXT part{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_LIBRARY_CREATE_INFO_EXT};
    part.flags = VK_GRAPHICS_PIPELINE_LIBRARY_VERTEX_INPUT_INTERFACE_BIT_EXT;
    info.pNext = &part;
    create({}, {}, 1, &info, nullptr, nullptr);
    VkPipelineLibraryCreateInfoKHR linked{VK_STRUCTURE_TYPE_PIPELINE_LIBRARY_CREATE_INFO_KHR};
    linked.libraryCount = 1;
    info.pNext = &linked;
    create({}, {}, 1, &info, nullptr, nullptr);
    VkPipelineCreateFlags2CreateInfoKHR flags{VK_STRUCTURE_TYPE_PIPELINE_CREATE_FLAGS_2_CREATE_INFO_KHR};
    flags.flags = VK_PIPELINE_CREATE_2_LIBRARY_BIT_KHR;
    info.pNext = &flags;
    create({}, {}, 1, &info, nullptr, nullptr);
    info.pNext = nullptr;
    info.flags = VK_PIPELINE_CREATE_LIBRARY_BIT_KHR;
    create({}, {}, 1, &info, nullptr, nullptr);
    // One with the fragment shader of a pipeline does have them.
    const std::vector<uint32_t> code = computeShader(6);
    VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    module.codeSize = code.size() * 4;
    module.pCode = code.data();
    const VkPipelineShaderStageCreateInfo stage = stageWith(&module, VK_SHADER_STAGE_FRAGMENT_BIT);
    part.flags = VK_GRAPHICS_PIPELINE_LIBRARY_FRAGMENT_SHADER_BIT_EXT;
    info.pNext = &part;
    info.stageCount = 1;
    info.pStages = &stage;
    create({}, {}, 1, &info, nullptr, nullptr);
    return expectSpirv(code, "compute");
}

std::string rayTracing() {
    const auto create = wrapped("vkCreateRayTracingPipelinesKHR", &rayTracingPipelines);
    if (create == &rayTracingPipelines) return "not wrapped";
    std::vector<uint32_t> code = computeShader(7);
    code[11] = 5313;  // the entry point's stage: RayGenerationKHR
    VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    module.codeSize = code.size() * 4;
    module.pCode = code.data();
    const VkPipelineShaderStageCreateInfo stage = stageWith(&module, VK_SHADER_STAGE_RAYGEN_BIT_KHR);
    VkRayTracingPipelineCreateInfoKHR info{VK_STRUCTURE_TYPE_RAY_TRACING_PIPELINE_CREATE_INFO_KHR};
    info.stageCount = 1;
    info.pStages = &stage;
    if (create({}, {}, {}, 1, &info, nullptr, nullptr) != VK_OPERATION_DEFERRED_KHR || gGiven != &info)
        return "the call is not passed on as it is";
    return expectSpirv(code, "raygen");
}

std::string pipelineBinaries() {
    const auto create = wrapped("vkCreatePipelineBinariesKHR", &createBinaries);
    const auto get = wrapped("vkGetPipelineBinaryDataKHR", &getBinary);
    if (create == &createBinaries || get == &getBinary) return "not wrapped";
    VkPipelineBinaryKeyKHR keys[2]{};
    keys[0].keySize = 2;
    keys[0].key[0] = 0x0f;
    keys[0].key[1] = 0xf0;
    keys[1].keySize = 1000;  // more than a key holds
    std::memset(keys[1].key, 0x11, sizeof(keys[1].key));
    std::string bytes[] = {"first binary", "second binary"};
    const VkPipelineBinaryDataKHR data[] = {{bytes[0].size(), &bytes[0][0]}, {bytes[1].size(), &bytes[1][0]}};
    const VkPipelineBinaryKeysAndDataKHR given{2, keys, data};
    VkPipelineBinaryCreateInfoKHR info{};
    info.pKeysAndDataInfo = &given;
    if (create({}, &info, nullptr, nullptr) != VK_SUCCESS || gGiven != &info)
        return "the call is not passed on as it is";
    VkPipelineBinaryCreateInfoKHR ofPipeline{};
    create({}, &ofPipeline, nullptr, nullptr);
    // A size with nothing behind it is for the driver to refuse.
    const VkPipelineBinaryDataKHR nothing{64, nullptr};
    const VkPipelineBinaryKeysAndDataKHR empty{1, keys, &nothing};
    ofPipeline.pKeysAndDataInfo = &empty;
    create({}, &ofPipeline, nullptr, nullptr);

    VkPipelineBinaryKeyKHR key{};
    size_t size = 0;
    get({}, nullptr, &key, &size, nullptr);
    char room[sizeof(kBinary)] = {};
    size = 5;
    get({}, nullptr, &key, &size, room);  // too small
    robian::shader_dump::flush();
    if (find(indexOf(dumpFolder()), "pipeline_binary", hashOf(std::string(room, 5)))) return "a failed read is dumped";
    size = sizeof(room);
    if (get({}, nullptr, &key, &size, room) != VK_SUCCESS || std::memcmp(room, kBinary, sizeof(room)))
        return "the data is not the driver's";
    robian::shader_dump::flush();
    std::string sixtyFour;
    for (int i = 0; i < 32; ++i) sixtyFour += "11";
    for (const std::string& answer :
         {expectItem(dumpFolder(), "vulkan", "pipeline_binary", bytes[0], ".bin", "-", "0ff0"),
          expectItem(dumpFolder(), "vulkan", "pipeline_binary", bytes[1], ".bin", "-", sixtyFour),
          expectItem(dumpFolder(), "vulkan", "pipeline_binary", std::string(kBinary, sizeof(kBinary)), ".bin", "-",
                     "0120abff")})
        if (!answer.empty()) return answer;
    return "";
}

std::string incompleteCache() {
    const auto get = wrapped("vkGetPipelineCacheData", &getCache);
    char room[8];
    size_t size = sizeof(room);
    if (get({}, {}, &size, room) != VK_INCOMPLETE || size != sizeof(room)) return "the call answers otherwise";
    robian::shader_dump::flush();
    return find(indexOf(dumpFolder()), "pipeline_cache", hashOf(std::string(room, 8))) ? "a cut cache is dumped" : "";
}

// A game with a second driver, or with the instance's and the device's address of one function.
std::string manyAddresses() {
    const std::vector<PFN_vkCreateShaderModule> functions = {&createModule<1>, &createModule<2>, &createModule<3>,
                                                             &createModule<4>, &createModule<5>};
    int through = 0;
    for (size_t i = 0; i < functions.size(); ++i) {
        const auto create = wrapped("vkCreateShaderModule", functions[i]);
        if (wrapped("vkCreateShaderModule", functions[i]) != create) return "a second lookup answers otherwise";
        if (wrapped("vkCreateShaderModule", create) != create) return "a wrapper is wrapped again";
        const std::vector<uint32_t> code = computeShader(uint32_t(100 + i));
        VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        info.codeSize = code.size() * 4;
        info.pCode = code.data();
        if (create({}, &info, nullptr, nullptr) != VkResult(i + 1)) return "a call goes to another address";
        if (create == functions[i]) continue;
        ++through;
        const std::string answer = expectSpirv(code, "compute");
        if (!answer.empty()) return answer;
    }
    // The driver's own took one of the four when its checks ran.
    return through >= 3 ? "" : "only " + std::to_string(through) + " addresses are wrapped";
}

// Words that are no SPIR-V, or that end in the middle, must not be read past their end.
std::string brokenCode() {
    const auto create = wrapped("vkCreateShaderModule", &createModule<1>);
    std::vector<uint32_t> cut = computeShader(8);
    cut.resize(12);  // in the middle of the entry point
    std::vector<uint32_t> endless = {0x07230203, 0x00010000, 9, 5, 0, 0x00000011, 0xFFFF000f};
    const std::vector<uint32_t> text = {0x64636261, 0x64636261};
    for (const std::vector<uint32_t>& code : {cut, endless, text}) {
        VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        info.codeSize = code.size() * 4;
        info.pCode = code.data();
        create({}, &info, nullptr, nullptr);
        const std::string answer = expectSpirv(code, "-");
        if (!answer.empty()) return answer;
    }
    return "";
}
}  // namespace

std::vector<Check> vulkanChecks() {
    return {{"vulkan.module_and_cache", moduleAndCache},
            {"vulkan.chained_module", chainedModule},
            {"vulkan.shader_object", shaderObject},
            {"vulkan.graphics_stages", graphicsStages},
            {"vulkan.library_pipelines", libraryPipelines},
            {"vulkan.ray_tracing", rayTracing},
            {"vulkan.pipeline_binaries", pipelineBinaries},
            {"vulkan.incomplete_cache", incompleteCache},
            {"vulkan.broken_code", brokenCode},
            {"vulkan.many_addresses", manyAddresses}};
}
}  // namespace shaderdump_test
