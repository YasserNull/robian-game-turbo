// RenderLog for Vulkan: the generated wrappers, frame ends at the present, and
// the objects frame generation cares about: images (depth formats), render
// passes with their load/store ops, framebuffers, pipelines (depth test),
// shader modules, mapped memory and push constants, plus draws and render
// passes per frame. The order of a frame's passes is RenderLogVulkanMap's.
#include "internal.h"
#include "vulkan_map.h"
#include "../shader_hash.h"
#include "../shaderdump/vulkan_types.h"
#include "../shadermods/vulkan_kept.h"
#include <vulkan/vulkan.h>
#include <algorithm>
#include <string>
#include <vector>

namespace robian::shader_dump {
#include "generated/vulkan_shader_observers.inc"
}
namespace robian::shader_mods {
#include "generated/vulkan_mod_changes.inc"
}

namespace robian::render_log {
namespace vulkan {
namespace {
constexpr Api kApi = Api::Vulkan;
}
#include "generated/vulkan_observers.inc"
namespace {
void* gOriginals[512][kSlots];
void* gTargets[512][kExports];
void* original(int index, int slot) { return gOriginals[index][slot]; }
#include "generated/vulkan_calls.inc"
static_assert(kCount <= kMaxPerApi, "raise kMaxPerApi");

// Handles as numbers: pointers on 64-bit, uint64_t on 32-bit ARM.
template <class H>
unsigned long long id(H handle) {
    if constexpr (std::is_pointer_v<H>)
        return static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(handle));
    else
        return static_cast<unsigned long long>(handle);
}

using frame_map::isDepth;
std::atomic<long long> gDraws{0}, gVertices{0}, gPasses{0}, gSubmits{0}, gDepthPasses{0};

void countDraw(VkCommandBuffer buffer, long long draws, long long vertices) {
    gDraws.fetch_add(draws, std::memory_order_relaxed);
    gVertices.fetch_add(vertices, std::memory_order_relaxed);
    frame_map::draw(buffer, draws, vertices);
}
}  // namespace

void before_vkQueuePresentKHR(VkQueue, const VkPresentInfoKHR*) { frameEnd("vulkan"); }
void before_vkQueueSubmit(VkQueue, uint32_t submitCount, const VkSubmitInfo* submits, VkFence) {
    gSubmits += submitCount;
    if (!frame_map::recording() || !submits) return;
    std::vector<VkCommandBuffer> buffers;
    for (uint32_t i = 0; i < submitCount; ++i)
        buffers.insert(buffers.end(), submits[i].pCommandBuffers,
                       submits[i].pCommandBuffers + submits[i].commandBufferCount);
    frame_map::submit(buffers);
}
void before_vkQueueSubmit2(VkQueue, uint32_t submitCount, const VkSubmitInfo2* submits, VkFence) {
    gSubmits += submitCount;
    if (!frame_map::recording() || !submits) return;
    std::vector<VkCommandBuffer> buffers;
    for (uint32_t i = 0; i < submitCount; ++i)
        for (uint32_t j = 0; j < submits[i].commandBufferInfoCount; ++j)
            buffers.push_back(submits[i].pCommandBufferInfos[j].commandBuffer);
    frame_map::submit(buffers);
}

void after_vkCreateSwapchainKHR(VkResult result, VkDevice, const VkSwapchainCreateInfoKHR* info,
                                const VkAllocationCallbacks*, VkSwapchainKHR* swapchain) {
    if (result == VK_SUCCESS && info && swapchain) frame_map::swapchain(*swapchain, *info);
}
void after_vkGetSwapchainImagesKHR(VkResult result, VkDevice, VkSwapchainKHR swapchain, uint32_t* count,
                                   VkImage* images) {
    if ((result == VK_SUCCESS || result == VK_INCOMPLETE) && count && images)
        frame_map::swapchainImages(swapchain, *count, images);
}

void after_vkCreateImage(VkResult result, VkDevice, const VkImageCreateInfo* info, const VkAllocationCallbacks*,
                         VkImage* image) {
    if (result != VK_SUCCESS || !info || !image) return;
    frame_map::image(*image, *info);
    emitf("vk image %llx %ux%ux%u format %d samples %u usage 0x%x mips %u layers %u%s", id(*image), info->extent.width,
          info->extent.height, info->extent.depth, int(info->format), unsigned(info->samples), unsigned(info->usage),
          info->mipLevels, info->arrayLayers, isDepth(info->format) ? " DEPTH" : "");
}
void after_vkCreateImageView(VkResult result, VkDevice, const VkImageViewCreateInfo* info, const VkAllocationCallbacks*,
                             VkImageView* view) {
    if (result != VK_SUCCESS || !info || !view) return;
    frame_map::view(*view, info->image);
}
void after_vkCreateRenderPass(VkResult result, VkDevice, const VkRenderPassCreateInfo* info,
                              const VkAllocationCallbacks*, VkRenderPass* pass) {
    if (result != VK_SUCCESS || !info || !pass) return;
    frame_map::renderPass(*pass, *info);
    emitf("vk render pass %llx subpasses %u attachments%s", id(*pass), info->subpassCount,
          frame_map::renderPassText(*pass, nullptr).c_str());
}
void after_vkCreateRenderPass2(VkResult result, VkDevice, const VkRenderPassCreateInfo2* info,
                               const VkAllocationCallbacks*, VkRenderPass* pass) {
    if (result != VK_SUCCESS || !info || !pass) return;
    frame_map::renderPass(*pass, *info);
    emitf("vk render pass2 %llx subpasses %u attachments%s", id(*pass), info->subpassCount,
          frame_map::renderPassText(*pass, nullptr).c_str());
}
void after_vkCreateFramebuffer(VkResult result, VkDevice, const VkFramebufferCreateInfo* info,
                               const VkAllocationCallbacks*, VkFramebuffer* fb) {
    if (result != VK_SUCCESS || !info || !fb) return;
    frame_map::framebuffer(*fb, *info);
    std::string text;
    if (!(info->flags & VK_FRAMEBUFFER_CREATE_IMAGELESS_BIT))
        for (uint32_t i = 0; info->pAttachments && i < info->attachmentCount; ++i)
            text += " [" + frame_map::viewText(info->pAttachments[i]) + "]";
    emitf("vk framebuffer %llx %ux%u render pass %llx%s", id(*fb), info->width, info->height, id(info->renderPass),
          text.c_str());
}
void after_vkCreateShaderModule(VkResult result, VkDevice, const VkShaderModuleCreateInfo* info,
                                const VkAllocationCallbacks*, VkShaderModule* module) {
    if (result != VK_SUCCESS || !info || !module) return;
    // So the same shader can be recognised across runs, and found among the files ShaderDump writes.
    const uint64_t hash = engine::shaderHash(info->pCode, info->codeSize);
    emitf("vk shader module %llx %zu bytes spirv hash %016llx", id(*module), info->codeSize, (unsigned long long)hash);
}
void after_vkCreateGraphicsPipelines(VkResult result, VkDevice, VkPipelineCache, uint32_t count,
                                     const VkGraphicsPipelineCreateInfo* infos, const VkAllocationCallbacks*,
                                     VkPipeline* pipelines) {
    if (result != VK_SUCCESS || !infos || !pipelines) return;
    for (uint32_t i = 0; i < count; ++i) {
        const auto& info = infos[i];
        const auto* depth = info.pDepthStencilState;
        frame_map::pipeline(pipelines[i], info);
        emitf("vk pipeline %llx stages %u render pass %llx subpass %u depth test %d write %d compare %d",
              id(pipelines[i]), info.stageCount, id(info.renderPass), info.subpass,
              depth ? int(depth->depthTestEnable) : -1, depth ? int(depth->depthWriteEnable) : -1,
              depth ? int(depth->depthCompareOp) : -1);
    }
}
void after_vkMapMemory(VkResult result, VkDevice, VkDeviceMemory memory, VkDeviceSize offset, VkDeviceSize size,
                       VkMemoryMapFlags, void** data) {
    if (result != VK_SUCCESS || !data) return;
    emitf("vk map memory %llx offset %llu size %llu -> %p", id(memory), (unsigned long long)offset,
          (unsigned long long)size, *data);
}
void before_vkUpdateDescriptorSets(VkDevice, uint32_t writes, const VkWriteDescriptorSet* list, uint32_t,
                                   const VkCopyDescriptorSet*) {
    if (!capturing() || !list) return;
    for (uint32_t i = 0; i < writes && i < 64; ++i) {
        const auto& w = list[i];
        if ((w.descriptorType == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER ||
             w.descriptorType == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC) &&
            w.pBufferInfo)
            emitf("vk descriptor set %llx binding %u uniform buffer %llx offset %llu range %llu", id(w.dstSet),
                  w.dstBinding, id(w.pBufferInfo[0].buffer), (unsigned long long)w.pBufferInfo[0].offset,
                  (unsigned long long)w.pBufferInfo[0].range);
    }
}
void before_vkBeginCommandBuffer(VkCommandBuffer buffer, const VkCommandBufferBeginInfo*) { frame_map::begin(buffer); }
void before_vkCmdExecuteCommands(VkCommandBuffer buffer, uint32_t count, const VkCommandBuffer* secondaries) {
    frame_map::execute(buffer, count, secondaries);
}
void before_vkCmdBindPipeline(VkCommandBuffer buffer, VkPipelineBindPoint point, VkPipeline pipeline) {
    if (point == VK_PIPELINE_BIND_POINT_GRAPHICS) frame_map::bindPipeline(buffer, pipeline);
}
void before_vkCmdSetViewport(VkCommandBuffer buffer, uint32_t first, uint32_t count, const VkViewport* viewports) {
    if (first == 0 && count > 0 && viewports) frame_map::viewport(buffer, viewports[0]);
}
void before_vkCmdDispatch(VkCommandBuffer buffer, uint32_t, uint32_t, uint32_t) { frame_map::dispatch(buffer); }
void before_vkCmdDispatchIndirect(VkCommandBuffer buffer, VkBuffer, VkDeviceSize) { frame_map::dispatch(buffer); }
void before_vkCmdCopyImage(VkCommandBuffer buffer, VkImage from, VkImageLayout, VkImage to, VkImageLayout, uint32_t,
                           const VkImageCopy*) {
    frame_map::copy(buffer, "copy", from, to);
}
void before_vkCmdBlitImage(VkCommandBuffer buffer, VkImage from, VkImageLayout, VkImage to, VkImageLayout, uint32_t,
                           const VkImageBlit*, VkFilter) {
    frame_map::copy(buffer, "blit", from, to);
}
void before_vkCmdResolveImage(VkCommandBuffer buffer, VkImage from, VkImageLayout, VkImage to, VkImageLayout, uint32_t,
                              const VkImageResolve*) {
    frame_map::copy(buffer, "resolve", from, to);
}
void before_vkCmdPipelineBarrier(VkCommandBuffer buffer, VkPipelineStageFlags, VkPipelineStageFlags, VkDependencyFlags,
                                 uint32_t, const VkMemoryBarrier*, uint32_t, const VkBufferMemoryBarrier*,
                                 uint32_t count, const VkImageMemoryBarrier* barriers) {
    for (uint32_t i = 0; barriers && i < count; ++i)
        frame_map::transition(buffer, barriers[i].image, barriers[i].oldLayout, barriers[i].newLayout);
}
void before_vkCmdPipelineBarrier2(VkCommandBuffer buffer, const VkDependencyInfo* info) {
    for (uint32_t i = 0; info && info->pImageMemoryBarriers && i < info->imageMemoryBarrierCount; ++i) {
        const auto& barrier = info->pImageMemoryBarriers[i];
        frame_map::transition(buffer, barrier.image, barrier.oldLayout, barrier.newLayout);
    }
}
void before_vkCmdPushConstants(VkCommandBuffer, VkPipelineLayout layout, VkShaderStageFlags stages, uint32_t offset,
                               uint32_t size, const void* values) {
    if (!capturing() || !values) return;
    char line[700];
    int length = std::snprintf(line, sizeof(line), "vk push constants layout %llx stages 0x%x offset %u size %u floats",
                               id(layout), unsigned(stages), offset, size);
    const float* f = static_cast<const float*>(values);
    for (uint32_t i = 0; i < size / 4 && i < 32 && length < int(sizeof(line)) - 16; ++i)
        length += std::snprintf(line + length, sizeof(line) - length, " %.6g", f[i]);
    emit(line);
}
void before_vkCmdDraw(VkCommandBuffer buffer, uint32_t vertices, uint32_t instances, uint32_t, uint32_t) {
    countDraw(buffer, 1, (long long)vertices * instances);
}
void before_vkCmdDrawIndexed(VkCommandBuffer buffer, uint32_t indices, uint32_t instances, uint32_t, int32_t,
                             uint32_t) {
    countDraw(buffer, 1, (long long)indices * instances);
}
void before_vkCmdDrawIndirect(VkCommandBuffer buffer, VkBuffer, VkDeviceSize, uint32_t draws, uint32_t) {
    countDraw(buffer, draws, 0);
}
void before_vkCmdDrawIndexedIndirect(VkCommandBuffer buffer, VkBuffer, VkDeviceSize, uint32_t draws, uint32_t) {
    countDraw(buffer, draws, 0);
}
void before_vkCmdDrawIndirectCount(VkCommandBuffer buffer, VkBuffer, VkDeviceSize, VkBuffer, VkDeviceSize, uint32_t,
                                   uint32_t) {
    countDraw(buffer, 1, 0);
}
void before_vkCmdDrawIndexedIndirectCount(VkCommandBuffer buffer, VkBuffer, VkDeviceSize, VkBuffer, VkDeviceSize,
                                          uint32_t, uint32_t) {
    countDraw(buffer, 1, 0);
}
void before_vkCmdBeginRenderPass(VkCommandBuffer buffer, const VkRenderPassBeginInfo* info, VkSubpassContents) {
    ++gPasses;
    if (!info) return;
    bool depth = false;
    const std::string attachments = frame_map::renderPassText(info->renderPass, &depth);
    if (depth) ++gDepthPasses;
    frame_map::beginPass(buffer, *info);
    if (capturing())
        emitf("vk begin render pass %llx framebuffer %llx area %d,%d %ux%u%s", id(info->renderPass),
              id(info->framebuffer), info->renderArea.offset.x, info->renderArea.offset.y,
              info->renderArea.extent.width, info->renderArea.extent.height, attachments.c_str());
}
void before_vkCmdBeginRenderPass2(VkCommandBuffer buffer, const VkRenderPassBeginInfo* info,
                                  const VkSubpassBeginInfo* subpass) {
    before_vkCmdBeginRenderPass(buffer, info, subpass ? subpass->contents : VK_SUBPASS_CONTENTS_INLINE);
}
void before_vkCmdBeginRendering(VkCommandBuffer buffer, const VkRenderingInfo* info) {
    ++gPasses;
    if (!info) return;
    const bool depth = info->pDepthAttachment && info->pDepthAttachment->imageView != VK_NULL_HANDLE;
    if (depth) ++gDepthPasses;
    frame_map::beginRendering(buffer, *info);
    if (!capturing()) return;
    std::string text;
    {
        for (uint32_t i = 0; info->pColorAttachments && i < info->colorAttachmentCount; ++i)
            text += " [color " + frame_map::viewText(info->pColorAttachments[i].imageView) + "]";
        if (depth) text += " [depth " + frame_map::viewText(info->pDepthAttachment->imageView) + "]";
    }
    emitf("vk begin rendering area %d,%d %ux%u%s", info->renderArea.offset.x, info->renderArea.offset.y,
          info->renderArea.extent.width, info->renderArea.extent.height, text.c_str());
}
}  // namespace vulkan

const Table& vulkanTable() {
    static const Table table{Api::Vulkan,    "vulkan",           vulkan::kEntries,
                             vulkan::kCount, vulkan::gOriginals, vulkan::gTargets};
    return table;
}

void vulkanFrameEnd(bool report) {
    using namespace vulkan;
    const long long draws = gDraws.exchange(0), vertices = gVertices.exchange(0), passes = gPasses.exchange(0),
                    submits = gSubmits.exchange(0), depthPasses = gDepthPasses.exchange(0);
    // Command buffers recorded once and submitted every frame show no draws
    // here: the counts are of recording.
    if (report && (draws || passes || submits))
        emitf(
            "frame f%lld vulkan: recorded %lld render passes (%lld with depth), %lld draws, %lld vertices; %lld submits",
            frameNumber(), passes, depthPasses, draws, vertices, submits);
    frame_map::frameEnd(frameNumber());
}
void vulkanMapRequest() { frame_map::request(); }

}  // namespace robian::render_log
