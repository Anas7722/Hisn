#include "hisn/vulkan_pipeline.hpp"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <cstring>

#if defined(__ANDROID__)
#define HISN_USE_VULKAN 1
#include <vulkan/vulkan.h>
#else
#define HISN_USE_VULKAN 0
#endif

namespace hisn {

namespace {

#if HISN_USE_VULKAN
struct VulkanState {
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue computeQueue = VK_NULL_HANDLE;
    uint32_t queueFamilyIndex = 0;
    VkCommandPool commandPool = VK_NULL_HANDLE;
    VkShaderModule level0Shader = VK_NULL_HANDLE;
    VkShaderModule kawaseDownShader = VK_NULL_HANDLE;
    VkShaderModule kawaseUpShader = VK_NULL_HANDLE;
};

void destroyShader(VkDevice device, VkShaderModule& module) noexcept {
    if (module != VK_NULL_HANDLE) {
        vkDestroyShaderModule(device, module, nullptr);
        module = VK_NULL_HANDLE;
    }
}

VkShaderModule createShaderModule(VkDevice device, std::span<const uint8_t> spv) noexcept {
    if (spv.empty() || (spv.size() % 4) != 0) {
        return VK_NULL_HANDLE;
    }
    VkShaderModuleCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    ci.codeSize = spv.size();
    ci.pCode = reinterpret_cast<const uint32_t*>(spv.data());
    VkShaderModule mod = VK_NULL_HANDLE;
    if (vkCreateShaderModule(device, &ci, nullptr, &mod) != VK_SUCCESS) {
        return VK_NULL_HANDLE;
    }
    return mod;
}
#endif

} // namespace

VulkanPipeline::VulkanPipeline() = default;

VulkanPipeline::~VulkanPipeline() {
    shutdown();
}

bool VulkanPipeline::initialize(uint32_t inputSize) {
    shutdown();
    inputSize_ = inputSize;

#if HISN_USE_VULKAN
    auto* state = new VulkanState();

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "Hisn";
    appInfo.applicationVersion = VK_MAKE_VERSION(0, 1, 0);
    appInfo.apiVersion = VK_API_VERSION_1_1;

    VkInstanceCreateInfo instInfo{};
    instInfo.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    instInfo.pApplicationInfo = &appInfo;

    if (vkCreateInstance(&instInfo, nullptr, &state->instance) != VK_SUCCESS) {
        delete state;
        return false;
    }

    uint32_t deviceCount = 0;
    vkEnumeratePhysicalDevices(state->instance, &deviceCount, nullptr);
    if (deviceCount == 0) {
        vkDestroyInstance(state->instance, nullptr);
        delete state;
        return false;
    }

    std::array<VkPhysicalDevice, 8> devices{};
    uint32_t queryCount = std::min<uint32_t>(deviceCount, static_cast<uint32_t>(devices.size()));
    vkEnumeratePhysicalDevices(state->instance, &queryCount, devices.data());
    state->physicalDevice = devices[0];

    uint32_t queueFamilyCount = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(state->physicalDevice, &queueFamilyCount, nullptr);
    std::array<VkQueueFamilyProperties, 16> families{};
    uint32_t famQuery = std::min<uint32_t>(queueFamilyCount, static_cast<uint32_t>(families.size()));
    vkGetPhysicalDeviceQueueFamilyProperties(state->physicalDevice, &famQuery, families.data());

    bool foundCompute = false;
    for (uint32_t i = 0; i < famQuery; ++i) {
        if ((families[i].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0) {
            state->queueFamilyIndex = i;
            foundCompute = true;
            break;
        }
    }
    if (!foundCompute) {
        vkDestroyInstance(state->instance, nullptr);
        delete state;
        return false;
    }

    const float queuePriority = 1.0f;
    VkDeviceQueueCreateInfo queueInfo{};
    queueInfo.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    queueInfo.queueFamilyIndex = state->queueFamilyIndex;
    queueInfo.queueCount = 1;
    queueInfo.pQueuePriorities = &queuePriority;

    VkDeviceCreateInfo devInfo{};
    devInfo.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    devInfo.queueCreateInfoCount = 1;
    devInfo.pQueueCreateInfos = &queueInfo;

    if (vkCreateDevice(state->physicalDevice, &devInfo, nullptr, &state->device) != VK_SUCCESS) {
        vkDestroyInstance(state->instance, nullptr);
        delete state;
        return false;
    }

    vkGetDeviceQueue(state->device, state->queueFamilyIndex, 0, &state->computeQueue);

    VkCommandPoolCreateInfo poolInfo{};
    poolInfo.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolInfo.queueFamilyIndex = state->queueFamilyIndex;
    poolInfo.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;

    if (vkCreateCommandPool(state->device, &poolInfo, nullptr, &state->commandPool) != VK_SUCCESS) {
        vkDestroyDevice(state->device, nullptr);
        vkDestroyInstance(state->instance, nullptr);
        delete state;
        return false;
    }

    vkState_ = state;
    initialized_ = true;
    return true;
#else
    initialized_ = false;
    return false;
#endif
}

void VulkanPipeline::shutdown() noexcept {
#if HISN_USE_VULKAN
    if (vkState_ != nullptr) {
        auto* state = static_cast<VulkanState*>(vkState_);
        if (state->device != VK_NULL_HANDLE) {
            vkDeviceWaitIdle(state->device);
            destroyShader(state->device, state->level0Shader);
            destroyShader(state->device, state->kawaseDownShader);
            destroyShader(state->device, state->kawaseUpShader);
            if (state->commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(state->device, state->commandPool, nullptr);
            }
            vkDestroyDevice(state->device, nullptr);
        }
        if (state->instance != VK_NULL_HANDLE) {
            vkDestroyInstance(state->instance, nullptr);
        }
        delete state;
        vkState_ = nullptr;
    }
#endif
    shadersLoaded_ = false;
    initialized_ = false;
    hasPrevFrame_ = false;
}

bool VulkanPipeline::loadShaderModules(std::span<const uint8_t> level0Spv,
                                       std::span<const uint8_t> kawaseDownSpv,
                                       std::span<const uint8_t> kawaseUpSpv) {
#if HISN_USE_VULKAN
    if (!initialized_ || vkState_ == nullptr) {
        return false;
    }
    auto* state = static_cast<VulkanState*>(vkState_);
    destroyShader(state->device, state->level0Shader);
    destroyShader(state->device, state->kawaseDownShader);
    destroyShader(state->device, state->kawaseUpShader);

    state->level0Shader = createShaderModule(state->device, level0Spv);
    state->kawaseDownShader = createShaderModule(state->device, kawaseDownSpv);
    state->kawaseUpShader = createShaderModule(state->device, kawaseUpSpv);

    shadersLoaded_ = (state->level0Shader != VK_NULL_HANDLE &&
                      state->kawaseDownShader != VK_NULL_HANDLE &&
                      state->kawaseUpShader != VK_NULL_HANDLE);
    return shadersLoaded_;
#else
    (void)level0Spv;
    (void)kawaseDownSpv;
    (void)kawaseUpSpv;
    return false;
#endif
}

float VulkanPipeline::computeFrameDiffRatio(std::span<const uint8_t> currentLuma64,
                                            uint32_t diffThreshold) noexcept {
    constexpr size_t kCount = 64 * 64;
    if (currentLuma64.size() < kCount) {
        return 1.0f;
    }

    if (!hasPrevFrame_) {
        std::memcpy(prevLuma64_, currentLuma64.data(), kCount);
        hasPrevFrame_ = true;
        return 1.0f;
    }

    uint32_t changed = 0;
    for (size_t i = 0; i < kCount; ++i) {
        const int delta = std::abs(static_cast<int>(currentLuma64[i]) - static_cast<int>(prevLuma64_[i]));
        if (static_cast<uint32_t>(delta) > diffThreshold) {
            ++changed;
        }
        prevLuma64_[i] = currentLuma64[i];
    }

    return static_cast<float>(changed) / static_cast<float>(kCount);
}

} // namespace hisn
