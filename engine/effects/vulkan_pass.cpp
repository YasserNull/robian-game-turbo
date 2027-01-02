// What every Vulkan effect pass uses: images, layouts, copies, samplers, pipelines, descriptors and the submit of a
// pass.
#include "vulkan_internal.h"
#include "../renderlog/renderlog.h"

namespace virtual_blur {
namespace vulkan_effects {
// The swapchain's images, and for each a command buffer, a fence (signaled) and
// a semaphore. False when the presenting queue cannot run the passes.
bool Effect::attach() {
    auto& a = device->api;
    auto d = device->handle;
    const auto required = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT;
    if (device->protectedQueues || family >= device->families.size() ||
        (device->families[family].queueFlags & required) != required ||
        (!sharing.empty() && std::find(sharing.begin(), sharing.end(), family) == sharing.end()))
        return false;
    uint32_t count = 0;
    if (a.GetSwapchainImagesKHR(d, handle, &count, nullptr) != VK_SUCCESS || !count) return false;
    images.resize(count);
    if (a.GetSwapchainImagesKHR(d, handle, &count, images.data()) != VK_SUCCESS) return false;
    VkCommandPoolCreateInfo pool{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    pool.queueFamilyIndex = family;
    pool.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    if (a.CreateCommandPool(d, &pool, nullptr, &commands) != VK_SUCCESS) return false;
    slots.resize(count);
    for (auto& slot : slots) {
        VkCommandBufferAllocateInfo command{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        command.commandPool = commands;
        command.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        command.commandBufferCount = 1;
        VkFenceCreateInfo fence{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT;
        VkSemaphoreCreateInfo semaphore{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (a.AllocateCommandBuffers(d, &command, &slot.command) != VK_SUCCESS ||
            a.CreateFence(d, &fence, nullptr, &slot.fence) != VK_SUCCESS ||
            a.CreateSemaphore(d, &semaphore, nullptr, &slot.ready) != VK_SUCCESS)
            return false;
    }
    return true;
}
// Undoes attach(). An effect's images may be destroyed after it.
void Effect::detach() {
    if (!device) return;
    auto& a = device->api;
    auto d = device->handle;
    // Retirement is outside the per-frame path. Drain both submissions and present waits.
    if (submitted) a.DeviceWaitIdle(d);
    for (auto& s : slots) {
        if (s.fence) a.DestroyFence(d, s.fence, nullptr);
        if (s.ready) a.DestroySemaphore(d, s.ready, nullptr);
    }
    slots.clear();
    if (commands) a.DestroyCommandPool(d, commands, nullptr);
    commands = VK_NULL_HANDLE;
    prepared = initialized = submitted = false;
}
// Waits for every pass submitted.
bool Effect::idle() {
    std::vector<VkFence> fences;
    for (auto& slot : slots) fences.push_back(slot.fence);
    return fences.empty() || device->api.WaitForFences(device->handle, uint32_t(fences.size()), fences.data(), VK_TRUE,
                                                       1000000000ULL) == VK_SUCCESS;
}
void barrier(const Api& api, VkCommandBuffer cmd, VkImage image, VkImageLayout from, VkImageLayout to,
             VkAccessFlags destination) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.oldLayout = from;
    b.newLayout = to;
    b.srcAccessMask = from == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
    b.dstAccessMask = destination;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    api.CmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr,
                           0, nullptr, 1, &b);
}
Transfer transferOf(VkFormat format) {
    switch (format) {
        case VK_FORMAT_R8G8B8A8_UNORM:
        case VK_FORMAT_R8G8B8A8_SRGB:
        case VK_FORMAT_B8G8R8A8_UNORM:
        case VK_FORMAT_B8G8R8A8_SRGB:
            return Transfer::Copy;
        case VK_FORMAT_R5G6B5_UNORM_PACK16:
        case VK_FORMAT_B5G6R5_UNORM_PACK16:
        case VK_FORMAT_A2B10G10R10_UNORM_PACK32:
        case VK_FORMAT_A2R10G10B10_UNORM_PACK32:
        case VK_FORMAT_R16G16B16A16_SFLOAT:
            return Transfer::Blit;
        default:
            return Transfer::None;
    }
}
bool swapsChannels(VkFormat format) { return format == VK_FORMAT_B8G8R8A8_UNORM || format == VK_FORMAT_B8G8R8A8_SRGB; }
static void transfer(const Effect& e, VkCommandBuffer cmd, VkImage from, VkImageLayout fromLayout, VkImage to,
                     VkImageLayout toLayout) {
    const VkImageSubresourceLayers layers{VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    if (transferOf(e.format) == Transfer::Copy) {
        VkImageCopy whole{};
        whole.srcSubresource = whole.dstSubresource = layers;
        whole.extent = {e.extent.width, e.extent.height, 1};
        e.device->api.CmdCopyImage(cmd, from, fromLayout, to, toLayout, 1, &whole);
    } else {
        VkImageBlit whole{};
        whole.srcSubresource = whole.dstSubresource = layers;
        whole.srcOffsets[1] = whole.dstOffsets[1] = {int32_t(e.extent.width), int32_t(e.extent.height), 1};
        e.device->api.CmdBlitImage(cmd, from, fromLayout, to, toLayout, 1, &whole, VK_FILTER_NEAREST);
    }
}
// The presented |image| into |target| (general layout), left readable by
// shaders. |image| must go through copyIn or keepImage next.
void copyOut(const Effect& e, VkCommandBuffer cmd, VkImage image, VkImage target) {
    auto& a = e.device->api;
    barrier(a, cmd, image, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            VK_ACCESS_TRANSFER_READ_BIT);
    barrier(a, cmd, target, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL, VK_ACCESS_TRANSFER_WRITE_BIT);
    transfer(e, cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target, VK_IMAGE_LAYOUT_GENERAL);
    barrier(a, cmd, target, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL,
            VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT);
}
// |result|, readable by transfers, over the presented |image|.
void copyIn(const Effect& e, VkCommandBuffer cmd, VkImage result, VkImage image) {
    auto& a = e.device->api;
    barrier(a, cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            VK_ACCESS_TRANSFER_WRITE_BIT);
    transfer(e, cmd, result, VK_IMAGE_LAYOUT_GENERAL, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    barrier(a, cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, 0);
}
// The frame is shown as it was copied out.
void keepImage(const Effect& e, VkCommandBuffer cmd, VkImage image) {
    barrier(e.device->api, cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, 0);
}
// Gives new images the general layout.
void initializeLayouts(const Api& a, VkCommandBuffer cmd, std::initializer_list<VkImage> images) {
    for (VkImage image : images)
        if (image)
            barrier(a, cmd, image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                    VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
}
std::shared_ptr<UpscaleChain> findUpscale(VkSwapchainKHR chain) {
    std::lock_guard<std::mutex> lock(registry);
    auto found = swapchains.find(chain);
    return found == swapchains.end() ? nullptr : found->second.upscale;
}
// |orderedFormat|: also a view with that format (Image::ordered). |budget|:
// bytes left to use, none allocated past it.
bool allocateDeviceImage(const Device& device, Image& image, VkExtent2D extent, VkFormat format,
                         VkImageUsageFlags usage, VkFormat viewFormat, VkFormat orderedFormat, uint64_t* budget) {
    auto& a = device.api;
    auto d = device.handle;
    VkImageCreateInfo info{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    info.imageType = VK_IMAGE_TYPE_2D;
    info.format = format;
    if (viewFormat != format || (orderedFormat != VK_FORMAT_UNDEFINED && orderedFormat != format))
        info.flags = VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;
    info.extent = {extent.width, extent.height, 1};
    info.mipLevels = info.arrayLayers = 1;
    info.samples = VK_SAMPLE_COUNT_1_BIT;
    info.tiling = VK_IMAGE_TILING_OPTIMAL;
    info.usage = usage;
    info.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    if (a.CreateImage(d, &info, nullptr, &image.handle) != VK_SUCCESS) {
        image.handle = VK_NULL_HANDLE;
        return false;
    }
    VkMemoryRequirements req{};
    a.GetImageMemoryRequirements(d, image.handle, &req);
    if (budget) {
        if (req.size > *budget) return false;
        *budget -= req.size;
    }
    uint32_t memory = UINT32_MAX;
    for (uint32_t i = 0; i < device.memory.memoryTypeCount; ++i)
        if ((req.memoryTypeBits & (1u << i)) &&
            (device.memory.memoryTypes[i].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) {
            memory = i;
            break;
        }
    if (memory == UINT32_MAX) return false;
    VkMemoryAllocateInfo allocation{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    allocation.allocationSize = req.size;
    allocation.memoryTypeIndex = memory;
    if (a.AllocateMemory(d, &allocation, nullptr, &image.memory) != VK_SUCCESS) {
        image.memory = VK_NULL_HANDLE;
        return false;
    }
    if (a.BindImageMemory(d, image.handle, image.memory, 0) != VK_SUCCESS) return false;
    VkImageViewCreateInfo view{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    view.image = image.handle;
    view.viewType = VK_IMAGE_VIEW_TYPE_2D;
    view.format = viewFormat;
    view.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    if (a.CreateImageView(d, &view, nullptr, &image.view) != VK_SUCCESS) {
        image.view = VK_NULL_HANDLE;
        return false;
    }
    if (orderedFormat == VK_FORMAT_UNDEFINED) return true;
    view.format = orderedFormat;
    if (a.CreateImageView(d, &view, nullptr, &image.ordered) != VK_SUCCESS) {
        image.ordered = VK_NULL_HANDLE;
        return false;
    }
    return true;
}
// An RGBA8 image of |extent|, for the copy of a presented image or what comes of it.
bool allocateWorkImage(const Device& device, Image& image, VkExtent2D extent, VkImageUsageFlags usage,
                       VkFormat orderedFormat, uint64_t* budget) {
    return allocateDeviceImage(device, image, extent, VK_FORMAT_R8G8B8A8_UNORM, usage, VK_FORMAT_R8G8B8A8_UNORM,
                               orderedFormat, budget);
}
VkFormat orderedFormat(VkFormat swapchain) {
    return swapsChannels(swapchain) ? VK_FORMAT_B8G8R8A8_UNORM : VK_FORMAT_UNDEFINED;
}
bool createSampler(const Device& device, VkFilter filter, VkSampler& out) {
    VkSamplerCreateInfo sample{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sample.minFilter = sample.magFilter = filter;
    sample.addressModeU = sample.addressModeV = sample.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (device.api.CreateSampler(device.handle, &sample, nullptr, &out) == VK_SUCCESS) return true;
    out = VK_NULL_HANDLE;
    return false;
}
bool computePipeline(const Device& device, VkPipelineLayout layout, const uint32_t* code, size_t bytes,
                     VkPipeline& out) {
    // The engine's own shader, made inside the game's calls (vkCreateSwapchainKHR, a present).
    robian::render_log::Mute logMute;
    auto& a = device.api;
    auto d = device.handle;
    VkShaderModule module = VK_NULL_HANDLE;
    VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    info.codeSize = bytes;
    info.pCode = code;
    if (a.CreateShaderModule(d, &info, nullptr, &module) != VK_SUCCESS) return false;
    VkComputePipelineCreateInfo p{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    p.stage = {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};
    p.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    p.stage.module = module;
    p.stage.pName = "main";
    p.layout = layout;
    VkResult result = a.CreateComputePipelines(d, VK_NULL_HANDLE, 1, &p, nullptr, &out);
    a.DestroyShaderModule(d, module, nullptr);
    if (result != VK_SUCCESS) {
        out = VK_NULL_HANDLE;
        return false;
    }
    return true;
}
// The FXAA dispatch over a width x height image whose descriptor set is bound:
// binding 0 samples the input, binding 1 is the output.
void dispatchFxaa(const Api& a, VkCommandBuffer cmd, VkPipelineLayout layout, uint32_t width, uint32_t height) {
    float constants[6];
    fxaaParameters(settings(), constants);
    constants[4] = float(width);
    constants[5] = float(height);
    a.CmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(constants), constants);
    a.CmdDispatch(cmd, (width + 7) / 8, (height + 7) / 8, 1);
}
const char* antiAliasName(int mode) { return mode == AntiAliasSmaa ? "SMAA" : "FXAA"; }
constexpr unsigned kMostBindings = 8;
static VkDescriptorType bindingType(unsigned storage, unsigned i) {
    return storage >> i & 1 ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
}
// A descriptor set layout of |count| compute bindings: storage images where
// the bits of |storage| are set, combined image samplers elsewhere; its
// pipeline layout with |constants| bytes of push constants; and a pool for
// |sets| sets.
bool descriptorLayout(const Device& device, unsigned count, unsigned storage, uint32_t constants, uint32_t sets,
                      VkDescriptorSetLayout& descriptors, VkPipelineLayout& layout, VkDescriptorPool& pool) {
    auto& a = device.api;
    auto d = device.handle;
    VkDescriptorSetLayoutBinding bindings[kMostBindings]{};
    unsigned stored = 0;
    for (unsigned i = 0; i < count; ++i) {
        bindings[i].binding = i;
        bindings[i].descriptorCount = 1;
        bindings[i].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
        bindings[i].descriptorType = bindingType(storage, i);
        stored += storage >> i & 1;
    }
    VkDescriptorSetLayoutCreateInfo setLayout{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    setLayout.bindingCount = count;
    setLayout.pBindings = bindings;
    if (a.CreateDescriptorSetLayout(d, &setLayout, nullptr, &descriptors) != VK_SUCCESS) return false;
    VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT, 0, constants};
    VkPipelineLayoutCreateInfo pipelineLayout{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    pipelineLayout.setLayoutCount = 1;
    pipelineLayout.pSetLayouts = &descriptors;
    pipelineLayout.pushConstantRangeCount = 1;
    pipelineLayout.pPushConstantRanges = &range;
    if (a.CreatePipelineLayout(d, &pipelineLayout, nullptr, &layout) != VK_SUCCESS) return false;
    const VkDescriptorPoolSize sizes[] = {{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, stored * sets},
                                          {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, (count - stored) * sets}};
    VkDescriptorPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    poolInfo.maxSets = sets;
    poolInfo.poolSizeCount = count > stored ? 2 : 1;
    poolInfo.pPoolSizes = sizes;
    return a.CreateDescriptorPool(d, &poolInfo, nullptr, &pool) == VK_SUCCESS;
}
// Writes |count| bindings of |set|: |images[i]| with |samplers[i]|, or as
// storage images where the bits of |storage| are set.
void writeSet(const Device& device, VkDescriptorSet set, unsigned count, unsigned storage, const VkImageView* images,
              const VkSampler* samplers) {
    VkDescriptorImageInfo infos[kMostBindings]{};
    VkWriteDescriptorSet writes[kMostBindings]{};
    for (unsigned i = 0; i < count; ++i) {
        infos[i] = {storage >> i & 1 ? VK_NULL_HANDLE : samplers[i], images[i], VK_IMAGE_LAYOUT_GENERAL};
        writes[i] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        writes[i].dstSet = set;
        writes[i].dstBinding = i;
        writes[i].descriptorCount = 1;
        writes[i].descriptorType = bindingType(storage, i);
        writes[i].pImageInfo = &infos[i];
    }
    device.api.UpdateDescriptorSets(device.handle, count, writes, 0, nullptr);
}
bool allocateSets(const Device& device, VkDescriptorPool pool, VkDescriptorSetLayout layout, uint32_t count,
                  VkDescriptorSet* out) {
    const VkDescriptorSetLayout layouts[4] = {layout, layout, layout, layout};
    VkDescriptorSetAllocateInfo info{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    info.descriptorPool = pool;
    info.descriptorSetCount = count;
    info.pSetLayouts = layouts;
    return device.api.AllocateDescriptorSets(device.handle, &info, out) == VK_SUCCESS;
}
}  // namespace vulkan_effects
}  // namespace virtual_blur
