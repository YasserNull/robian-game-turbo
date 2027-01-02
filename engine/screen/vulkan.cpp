// Vulkan surfaces, swapchains and presents.
#include "internal.h"

namespace robian::screen {
VkResult createdVk(VkInstance instance, const VkAndroidSurfaceCreateInfoKHR* info,
                   const VkAllocationCallbacks* allocator, VkSurfaceKHR* surface) {
    if (!info || !info->window || !surface) return createVk(instance, info, allocator, surface);
    nextLiveConfigCheckNs = 0;
    refreshLiveConfig();
    // HWUI can render with Vulkan too; only game windows are upscaled.
    auto window = std::make_shared<Window>(info->window, !onHwuiRenderThread(), true);
    DIAG("Render API: Vulkan surface owner=%s engine=%s window=%dx%d resolution=%dx%d", surfaceOwner(), engineName(),
         window->sourceWidth, window->sourceHeight, window->width, window->height);
    // Same rule as EGL: generation has to be on when the surface is created, or have been on before.
    if (presenterWanted()) window->startFrameGen();
    window->apply();
    VkResult result = VK_ERROR_INITIALIZATION_FAILED;
    if (window->frameGen) {
        VkAndroidSurfaceCreateInfoKHR redirected = *info;
        redirected.window = framegen::sessionWindow(window->frameGen);
        result = createVk(instance, &redirected, allocator, surface);
        if (result != VK_SUCCESS) {
            __android_log_print(ANDROID_LOG_WARN, "VirtualFrameGen",
                                "Vulkan surface on the redirect failed (%d); presenting directly", result);
            framegen::destroySession(window->frameGen);
            window->syncUpscale();
            window->apply();
        }
    }
    if (!window->frameGen) result = createVk(instance, info, allocator, surface);
    if (result == VK_SUCCESS) {
        window->apply();
        std::lock_guard<std::mutex> lock(registry);
        vkWindows[*surface] = window;
    }
    return result;
}
void destroyedVk(VkInstance instance, VkSurfaceKHR surface, const VkAllocationCallbacks* allocator) {
    destroyVk(instance, surface, allocator);
    std::shared_ptr<Window> window;
    {
        std::lock_guard<std::mutex> lock(registry);
        auto found = vkWindows.find(surface);
        if (found != vkWindows.end()) {
            window = found->second;
            vkWindows.erase(found);
        }
    }
    if (window) framegen::destroySession(window->frameGen);
}
static std::atomic<int> loggedVkExtents{0};
// Android reports the window's own size as the surface's current extent, and
// a game that sizes its swapchain by it renders at full size. A game window
// with a reduced resolution reports that resolution instead, turned the way
// the platform turned the extent (swapped for a pre-rotated window); the
// compositor scales the smaller images up to the window. A frame generation
// redirect keeps the size it was made at: once the window is rotated, its
// extent is the size the game renders at now.
static void reportReducedExtent(const Window& window, VkSurfaceCapabilitiesKHR& caps) {
    if (!window.gameWindow) return;
    const bool redirected = window.frameGen != nullptr, reduced = window.width > 0 && window.height > 0;
    if (!reduced && (!redirected || window.gameWidth.load() > 0)) return;
    const VkExtent2D platform = caps.currentExtent;
    if (platform.width == 0xFFFFFFFFu || platform.width == 0 || platform.height == 0) return;
    uint32_t width = uint32_t(reduced ? window.width : window.measuredWidth);
    uint32_t height = uint32_t(reduced ? window.height : window.measuredHeight);
    if (width == 0 || height == 0) return;
    if (!redirected && (platform.width > platform.height) != (width > height)) std::swap(width, height);
    if (redirected ? width == platform.width && height == platform.height
                   : width >= platform.width && height >= platform.height)
        return;
    caps.currentExtent = {width, height};
    caps.minImageExtent.width = std::min(caps.minImageExtent.width, width);
    caps.minImageExtent.height = std::min(caps.minImageExtent.height, height);
    caps.maxImageExtent.width = std::max(caps.maxImageExtent.width, width);
    caps.maxImageExtent.height = std::max(caps.maxImageExtent.height, height);
    if (loggedVkExtents.fetch_add(1) < 4)
        DIAG("Vulkan surface extent %ux%u reported to the game as %ux%u (window %dx%d)", platform.width,
             platform.height, width, height, window.sourceWidth, window.sourceHeight);
}
VkResult queriedVk(VkPhysicalDevice device, VkSurfaceKHR surface, VkSurfaceCapabilitiesKHR* out) {
    auto window = findVk(surface);
    if (window) {
        window->followWindowSize();
        window->apply();
    }
    VkResult result = capsVk(device, surface, out);
    if (result == VK_SUCCESS && out && window) reportReducedExtent(*window, *out);
    return result;
}
VkResult queried2Vk(VkPhysicalDevice device, const VkPhysicalDeviceSurfaceInfo2KHR* info,
                    VkSurfaceCapabilities2KHR* out) {
    auto window = info ? findVk(info->surface) : nullptr;
    if (window) {
        window->followWindowSize();
        window->apply();
    }
    VkResult result = caps2Vk(device, info, out);
    if (result == VK_SUCCESS && out && window) reportReducedExtent(*window, out->surfaceCapabilities);
    return result;
}
VkResult swapchainCreated(VkDevice device, const VkSwapchainCreateInfoKHR* info, const VkAllocationCallbacks* allocator,
                          VkSwapchainKHR* out) {
    // Never rewrite an app's swapchain extent after it has allocated matching render targets.
    // Geometry is applied before capabilities queries so the renderer chooses the actual size.
    // An upscaled window asks for full-size images; the game still renders
    // the reduced extent it chose, into their top-left corner.
    auto window = info ? findVk(info->surface) : nullptr;
    if (window) window->followWindowSize();
    const VkExtent2D upscaleTo = window ? window->fullVkExtent(info->imageExtent) : VkExtent2D{0, 0};
    bool upscaled = false;
    VkResult result = virtual_blur::createSwapchain(device, info, allocator, out, swapchainVk, upscaleTo, &upscaled);
    if (result == VK_SUCCESS && window && window->gameWindow && window->width > 0) {
        // A game that rotates its pictures for the display itself draws them turned.
        const bool turned =
            info->preTransform & (VK_SURFACE_TRANSFORM_ROTATE_90_BIT_KHR | VK_SURFACE_TRANSFORM_ROTATE_270_BIT_KHR);
        observeGameSpace(int(turned ? info->imageExtent.height : info->imageExtent.width),
                         int(turned ? info->imageExtent.width : info->imageExtent.height), window->width,
                         window->height, window->sourceWidth, window->sourceHeight, "Vulkan swapchain");
    }
    if (result == VK_SUCCESS && info && out) {
        std::lock_guard<std::mutex> lock(registry);
        if (window && (window->frameGen || !window->gameWindow))
            vkSwapchains[*out] = window;
        else
            vkSwapchains.erase(*out);
        if (window && window->upscaleEligible)
            vkUpscaleTargets[*out] = {window, upscaled};
        else
            vkUpscaleTargets.erase(*out);
    }
    if (info)
        DIAG(
            "Vulkan swapchain owner=%s engine=%s game extent=%ux%u images=%ux%u window=%dx%d resolution=%dx%d format=%d result=%d",
            surfaceOwner(), engineName(), info->imageExtent.width, info->imageExtent.height,
            upscaled ? upscaleTo.width : info->imageExtent.width,
            upscaled ? upscaleTo.height : info->imageExtent.height, window ? window->sourceWidth : 0,
            window ? window->sourceHeight : 0, window ? window->width : 0, window ? window->height : 0,
            int(info->imageFormat), result);
    if (info)
        __android_log_print(ANDROID_LOG_INFO, "VirtualRender", "Vulkan swapchain actual=%ux%u images=%ux%u result=%d",
                            info->imageExtent.width, info->imageExtent.height,
                            upscaled ? upscaleTo.width : info->imageExtent.width,
                            upscaled ? upscaleTo.height : info->imageExtent.height, result);
    return result;
}
VkResult acquiredVk(VkDevice device, VkSwapchainKHR swapchain, uint64_t timeout, VkSemaphore semaphore, VkFence fence,
                    uint32_t* index) {
    const int64_t start = nowNs();
    const VkResult result = acquireVk(device, swapchain, timeout, semaphore, fence, index);
    lastAcquireNs = nowNs() - start;
    return result;
}

VkResult presentedVk(VkQueue queue, const VkPresentInfoKHR* info) {
    robian::render_log::frameEnd("vulkan");
    robian::render_log::Mute logMute;
    const int64_t presentStart = nowNs();
    refreshLiveConfig();
    std::shared_ptr<Pacer> pacer;
    bool overGame = false;
    {
        std::lock_guard<std::mutex> lock(registry);
        overGame = info && info->swapchainCount > 0;
        for (uint32_t i = 0; overGame && i < info->swapchainCount; ++i) {
            auto found = vkSwapchains.find(info->pSwapchains[i]);
            auto window = found == vkSwapchains.end() ? nullptr : found->second.lock();
            overGame = window && window->overGame();
        }
        auto& entry = vkPacers[queue];
        if (!entry) entry = std::make_shared<Pacer>();
        pacer = entry;
    }
    if (overGame) return presentVk(queue, info);
    pacer->wait();
    const bool holds = lowLatency.load() && !onHwuiRenderThread();
    virtual_blur::VulkanMarks marks(queue);
    if (holds) pacer->handing(marks, lastAcquireNs);
    if (info) robian::scene_capture::presenting(*info, nowNs());
    robian::scene_capture::Internal sceneInternal;
    // A swapchain created full size keeps its pass when the upscaler is turned
    // off: Off then blits bilinearly, as the compositor would.
    // Frame generation shows these frames itself, with the output effects.
    bool frameGenerated = false;
    {
        std::lock_guard<std::mutex> lock(registry);
        for (uint32_t i = 0; info && i < info->swapchainCount; ++i) {
            auto found = vkSwapchains.find(info->pSwapchains[i]);
            if (found == vkSwapchains.end()) continue;
            auto window = found->second.lock();
            if (window && window->frameGen) frameGenerated = true;
        }
    }
    VkResult result = virtual_blur::present(queue, info, presentVk, upscalerMode.load(), !frameGenerated);
    if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) return result;
    recordFps(false);
    // Follow the live upscaler setting. A swapchain whose size no longer
    // matches it is reported suboptimal, so the game recreates it at the
    // size the surface now asks for.
    std::vector<std::pair<std::shared_ptr<Window>, bool>> upscaleTargets;
    {
        std::lock_guard<std::mutex> lock(registry);
        for (uint32_t i = 0; info && i < info->swapchainCount; ++i) {
            auto found = vkUpscaleTargets.find(info->pSwapchains[i]);
            if (found == vkUpscaleTargets.end()) continue;
            if (auto window = found->second.window.lock()) upscaleTargets.emplace_back(window, found->second.upscaled);
        }
    }
    for (const auto& target : upscaleTargets) {
        const bool before = target.first->upscale.load();
        target.first->syncUpscale();
        const bool after = target.first->upscale.load();
        if (before != after && after != target.second && result == VK_SUCCESS) {
            result = VK_SUBOPTIMAL_KHR;
            if (info->pResults && info->swapchainCount == 1) info->pResults[0] = result;
        }
    }
    // Redirected swapchains present into the reader: wait for the presenter
    // to take the frame, as the display queue would.
    std::vector<std::shared_ptr<framegen::Session>> sessions;
    {
        std::lock_guard<std::mutex> lock(registry);
        for (uint32_t i = 0; info && i < info->swapchainCount; ++i) {
            auto found = vkSwapchains.find(info->pSwapchains[i]);
            if (found == vkSwapchains.end()) continue;
            auto window = found->second.lock();
            if (window && window->frameGen) sessions.push_back(window->frameGen);
        }
    }
    const int64_t presentNs = nowNs() - presentStart;
    for (const auto& session : sessions) {
        framegen::sourceQueued(session);
        framegen::sourceWaits(session, lastAcquireNs, presentNs);
    }
    lastAcquireNs = 0;
    if (holds)
        pacer->hold(marks);
    else
        pacer->release();
    return result;
}
}  // namespace robian::screen
