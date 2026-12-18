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
    VkCommandBuffer commandBuffer = VK_NULL_HANDLE;
    VkFence submitFence = VK_NULL_HANDLE;

    VkShaderModule level0Shader = VK_NULL_HANDLE;
    VkShaderModule kawaseDownShader = VK_NULL_HANDLE;
    VkShaderModule kawaseUpShader = VK_NULL_HANDLE;

    VkDescriptorSetLayout level0DescLayout = VK_NULL_HANDLE;
    VkDescriptorSetLayout kawaseDescLayout = VK_NULL_HANDLE;
    VkPipelineLayout level0PipeLayout = VK_NULL_HANDLE;
    VkPipelineLayout kawasePipeLayout = VK_NULL_HANDLE;

    VkPipeline level0Pipeline = VK_NULL_HANDLE;
    VkPipeline kawaseDownPipeline = VK_NULL_HANDLE;
    VkPipeline kawaseUpPipeline = VK_NULL_HANDLE;

    VkDescriptorPool descriptorPool = VK_NULL_HANDLE;
    VkDescriptorSet level0DescSet = VK_NULL_HANDLE;
    VkDescriptorSet kawaseDescSet = VK_NULL_HANDLE;
    VkBuffer diffStatsBuffer = VK_NULL_HANDLE;
};

void destroyShader(VkDevice device, VkShaderModule& module) noexcept {
    if (module != VK_NULL_HANDLE) {
        vkDestroyShaderModule(device, module, nullptr);
        module = VK_NULL_HANDLE;
    }
}

void destroyPipeline(VkDevice device, VkPipeline& pipeline) noexcept {
    if (pipeline != VK_NULL_HANDLE) {
        vkDestroyPipeline(device, pipeline, nullptr);
        pipeline = VK_NULL_HANDLE;
    }
}

void destroyPipelineLayout(VkDevice device, VkPipelineLayout& layout) noexcept {
    if (layout != VK_NULL_HANDLE) {
        vkDestroyPipelineLayout(device, layout, nullptr);
        layout = VK_NULL_HANDLE;
    }
}

void destroyDescLayout(VkDevice device, VkDescriptorSetLayout& layout) noexcept {
    if (layout != VK_NULL_HANDLE) {
        vkDestroyDescriptorSetLayout(device, layout, nullptr);
        layout = VK_NULL_HANDLE;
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

VkPipeline createComputePipeline(VkDevice device,
                                 VkShaderModule shader,
                                 VkPipelineLayout layout) noexcept {
    VkPipelineShaderStageCreateInfo stage{};
    stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    stage.module = shader;
    stage.pName = "main";

    VkComputePipelineCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    ci.stage = stage;
    ci.layout = layout;

    VkPipeline pipeline = VK_NULL_HANDLE;
    if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &ci, nullptr, &pipeline) != VK_SUCCESS) {
        return VK_NULL_HANDLE;
    }
    return pipeline;
}

bool createPipelineResources(VulkanState& s) noexcept {
    // Level 0 bindings: sampler2D, storageImage, DiffStats SSBO, ModelInput SSBO.
    const std::array<VkDescriptorSetLayoutBinding, 4> level0Bindings{{
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    }};
    VkDescriptorSetLayoutCreateInfo l0LayoutCi{};
    l0LayoutCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    l0LayoutCi.bindingCount = static_cast<uint32_t>(level0Bindings.size());
    l0LayoutCi.pBindings = level0Bindings.data();
    if (vkCreateDescriptorSetLayout(s.device, &l0LayoutCi, nullptr, &s.level0DescLayout) != VK_SUCCESS) {
        return false;
    }

    // Dual Kawase bindings: sampler2D uSrc, storageImage uDst.
    const std::array<VkDescriptorSetLayoutBinding, 2> kawaseBindings{{
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr},
    }};
    VkDescriptorSetLayoutCreateInfo kwLayoutCi{};
    kwLayoutCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    kwLayoutCi.bindingCount = static_cast<uint32_t>(kawaseBindings.size());
    kwLayoutCi.pBindings = kawaseBindings.data();
    if (vkCreateDescriptorSetLayout(s.device, &kwLayoutCi, nullptr, &s.kawaseDescLayout) != VK_SUCCESS) {
        return false;
    }

    VkPushConstantRange l0Push{};
    l0Push.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    l0Push.offset = 0;
    l0Push.size = sizeof(Level0PushConstants);

    VkPipelineLayoutCreateInfo l0PipeLayoutCi{};
    l0PipeLayoutCi.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    l0PipeLayoutCi.setLayoutCount = 1;
    l0PipeLayoutCi.pSetLayouts = &s.level0DescLayout;
    l0PipeLayoutCi.pushConstantRangeCount = 1;
    l0PipeLayoutCi.pPushConstantRanges = &l0Push;
    if (vkCreatePipelineLayout(s.device, &l0PipeLayoutCi, nullptr, &s.level0PipeLayout) != VK_SUCCESS) {
        return false;
    }

    VkPushConstantRange kwPush{};
    kwPush.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    kwPush.offset = 0;
    kwPush.size = sizeof(KawasePushConstants);

    VkPipelineLayoutCreateInfo kwPipeLayoutCi{};
    kwPipeLayoutCi.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    kwPipeLayoutCi.setLayoutCount = 1;
    kwPipeLayoutCi.pSetLayouts = &s.kawaseDescLayout;
    kwPipeLayoutCi.pushConstantRangeCount = 1;
    kwPipeLayoutCi.pPushConstantRanges = &kwPush;
    if (vkCreatePipelineLayout(s.device, &kwPipeLayoutCi, nullptr, &s.kawasePipeLayout) != VK_SUCCESS) {
        return false;
    }

    s.level0Pipeline = createComputePipeline(s.device, s.level0Shader, s.level0PipeLayout);
    s.kawaseDownPipeline = createComputePipeline(s.device, s.kawaseDownShader, s.kawasePipeLayout);
    s.kawaseUpPipeline = createComputePipeline(s.device, s.kawaseUpShader, s.kawasePipeLayout);
    if (s.level0Pipeline == VK_NULL_HANDLE ||
        s.kawaseDownPipeline == VK_NULL_HANDLE ||
        s.kawaseUpPipeline == VK_NULL_HANDLE) {
        return false;
    }

    const std::array<VkDescriptorPoolSize, 3> poolSizes{{
        {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2},
        {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 2},
        {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2},
    }};
    VkDescriptorPoolCreateInfo poolCi{};
    poolCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    poolCi.maxSets = 2;
    poolCi.poolSizeCount = static_cast<uint32_t>(poolSizes.size());
    poolCi.pPoolSizes = poolSizes.data();
    if (vkCreateDescriptorPool(s.device, &poolCi, nullptr, &s.descriptorPool) != VK_SUCCESS) {
        return false;
    }

    const std::array<VkDescriptorSetLayout, 2> layouts{{s.level0DescLayout, s.kawaseDescLayout}};
    std::array<VkDescriptorSet, 2> sets{};
    VkDescriptorSetAllocateInfo allocCi{};
    allocCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    allocCi.descriptorPool = s.descriptorPool;
    allocCi.descriptorSetCount = static_cast<uint32_t>(layouts.size());
    allocCi.pSetLayouts = layouts.data();
    if (vkAllocateDescriptorSets(s.device, &allocCi, sets.data()) != VK_SUCCESS) {
        return false;
    }
    s.level0DescSet = sets[0];
    s.kawaseDescSet = sets[1];
    return true;
}

void destroyPipelineResources(VulkanState& s) noexcept {
    if (s.descriptorPool != VK_NULL_HANDLE) {
        vkDestroyDescriptorPool(s.device, s.descriptorPool, nullptr);
        s.descriptorPool = VK_NULL_HANDLE;
        s.level0DescSet = VK_NULL_HANDLE;
        s.kawaseDescSet = VK_NULL_HANDLE;
    }
    destroyPipeline(s.device, s.level0Pipeline);
    destroyPipeline(s.device, s.kawaseDownPipeline);
    destroyPipeline(s.device, s.kawaseUpPipeline);
    destroyPipelineLayout(s.device, s.level0PipeLayout);
    destroyPipelineLayout(s.device, s.kawasePipeLayout);
    destroyDescLayout(s.device, s.level0DescLayout);
    destroyDescLayout(s.device, s.kawaseDescLayout);
}

bool submitCompute(VulkanState& s,
                   VkPipeline pipeline,
                   VkPipelineLayout layout,
                   VkDescriptorSet descSet,
                   const void* pushData,
                   uint32_t pushSize,
                   uint32_t groupsX,
                   uint32_t groupsY,
                   VkBuffer resetStatsBuffer = VK_NULL_HANDLE) noexcept {
    vkResetCommandBuffer(s.commandBuffer, 0);

    VkCommandBufferBeginInfo beginCi{};
    beginCi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    beginCi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    if (vkBeginCommandBuffer(s.commandBuffer, &beginCi) != VK_SUCCESS) {
        return false;
    }

    if (resetStatsBuffer != VK_NULL_HANDLE) {
        // Zero DiffStats (changedPixels, totalDiffSum) before atomicAdd in shader.
        vkCmdFillBuffer(s.commandBuffer, resetStatsBuffer, 0, sizeof(uint32_t) * 2, 0);
        VkBufferMemoryBarrier barrier{};
        barrier.sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER;
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.buffer = resetStatsBuffer;
        barrier.offset = 0;
        barrier.size = sizeof(uint32_t) * 2;
        vkCmdPipelineBarrier(s.commandBuffer,
                             VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             0, 0, nullptr, 1, &barrier, 0, nullptr);
    }

    vkCmdBindPipeline(s.commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
    vkCmdBindDescriptorSets(s.commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                            layout, 0, 1, &descSet, 0, nullptr);
    vkCmdPushConstants(s.commandBuffer, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pushSize, pushData);
    vkCmdDispatch(s.commandBuffer, groupsX, groupsY, 1);

    if (vkEndCommandBuffer(s.commandBuffer) != VK_SUCCESS) {
        return false;
    }

    // Reset fence only after command buffer recording succeeded.
    if (vkResetFences(s.device, 1, &s.submitFence) != VK_SUCCESS) {
        return false;
    }

    VkSubmitInfo submitCi{};
    submitCi.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submitCi.commandBufferCount = 1;
    submitCi.pCommandBuffers = &s.commandBuffer;

    if (vkQueueSubmit(s.computeQueue, 1, &submitCi, s.submitFence) != VK_SUCCESS) {
        return false;
    }
    return vkWaitForFences(s.device, 1, &s.submitFence, VK_TRUE, UINT64_MAX) == VK_SUCCESS;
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

    VkCommandBufferAllocateInfo cmdCi{};
    cmdCi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cmdCi.commandPool = state->commandPool;
    cmdCi.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cmdCi.commandBufferCount = 1;
    if (vkAllocateCommandBuffers(state->device, &cmdCi, &state->commandBuffer) != VK_SUCCESS) {
        vkDestroyCommandPool(state->device, state->commandPool, nullptr);
        vkDestroyDevice(state->device, nullptr);
        vkDestroyInstance(state->instance, nullptr);
        delete state;
        return false;
    }

    VkFenceCreateInfo fenceCi{};
    fenceCi.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    if (vkCreateFence(state->device, &fenceCi, nullptr, &state->submitFence) != VK_SUCCESS) {
        vkDestroyCommandPool(state->device, state->commandPool, nullptr);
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
            destroyPipelineResources(*state);
            destroyShader(state->device, state->level0Shader);
            destroyShader(state->device, state->kawaseDownShader);
            destroyShader(state->device, state->kawaseUpShader);
            if (state->submitFence != VK_NULL_HANDLE) {
                vkDestroyFence(state->device, state->submitFence, nullptr);
            }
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
    pipelinesReady_ = false;
    shadersLoaded_ = false;
    level0Bound_ = false;
    kawaseBound_ = false;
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
    destroyPipelineResources(*state);
    destroyShader(state->device, state->level0Shader);
    destroyShader(state->device, state->kawaseDownShader);
    destroyShader(state->device, state->kawaseUpShader);

    state->level0Shader = createShaderModule(state->device, level0Spv);
    state->kawaseDownShader = createShaderModule(state->device, kawaseDownSpv);
    state->kawaseUpShader = createShaderModule(state->device, kawaseUpSpv);

    shadersLoaded_ = (state->level0Shader != VK_NULL_HANDLE &&
                      state->kawaseDownShader != VK_NULL_HANDLE &&
                      state->kawaseUpShader != VK_NULL_HANDLE);
    if (!shadersLoaded_) {
        return false;
    }

    pipelinesReady_ = createPipelineResources(*state);
    level0Bound_ = false;
    kawaseBound_ = false;
    if (!pipelinesReady_) {
        destroyPipelineResources(*state);
    }
    return pipelinesReady_;
#else
    (void)level0Spv;
    (void)kawaseDownSpv;
    (void)kawaseUpSpv;
    return false;
#endif
}

bool VulkanPipeline::bindLevel0Descriptors(uint64_t currentSampler,
                                           uint64_t currentImageView,
                                           uint64_t prevLuma64ImageView,
                                           uint64_t diffStatsBuffer,
                                           uint64_t modelInputBuffer,
                                           uint64_t modelInputBytes) noexcept {
#if HISN_USE_VULKAN
    if (!pipelinesReady_ || vkState_ == nullptr ||
        currentSampler == 0 || currentImageView == 0 ||
        prevLuma64ImageView == 0 || diffStatsBuffer == 0 || modelInputBuffer == 0) {
        return false;
    }
    auto* state = static_cast<VulkanState*>(vkState_);
    const VkDescriptorImageInfo curInfo{
        reinterpret_cast<VkSampler>(currentSampler),
        reinterpret_cast<VkImageView>(currentImageView),
        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
    };
    const VkDescriptorImageInfo prevInfo{
        VK_NULL_HANDLE,
        reinterpret_cast<VkImageView>(prevLuma64ImageView),
        VK_IMAGE_LAYOUT_GENERAL
    };
    const VkDescriptorBufferInfo statsInfo{
        reinterpret_cast<VkBuffer>(diffStatsBuffer), 0, sizeof(uint32_t) * 2
    };
    const VkDescriptorBufferInfo inputInfo{
        reinterpret_cast<VkBuffer>(modelInputBuffer), 0, modelInputBytes
    };

    std::array<VkWriteDescriptorSet, 4> writes{};
    writes[0].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[0].dstSet = state->level0DescSet;
    writes[0].dstBinding = 0;
    writes[0].descriptorCount = 1;
    writes[0].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    writes[0].pImageInfo = &curInfo;

    writes[1].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[1].dstSet = state->level0DescSet;
    writes[1].dstBinding = 1;
    writes[1].descriptorCount = 1;
    writes[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    writes[1].pImageInfo = &prevInfo;

    writes[2].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[2].dstSet = state->level0DescSet;
    writes[2].dstBinding = 2;
    writes[2].descriptorCount = 1;
    writes[2].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    writes[2].pBufferInfo = &statsInfo;

    writes[3].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[3].dstSet = state->level0DescSet;
    writes[3].dstBinding = 3;
    writes[3].descriptorCount = 1;
    writes[3].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    writes[3].pBufferInfo = &inputInfo;

    vkUpdateDescriptorSets(state->device, static_cast<uint32_t>(writes.size()), writes.data(), 0, nullptr);
    state->diffStatsBuffer = reinterpret_cast<VkBuffer>(diffStatsBuffer);
    level0Bound_ = true;
    return true;
#else
    (void)currentSampler;
    (void)currentImageView;
    (void)prevLuma64ImageView;
    (void)diffStatsBuffer;
    (void)modelInputBuffer;
    (void)modelInputBytes;
    return false;
#endif
}

bool VulkanPipeline::bindKawaseDescriptors(uint64_t srcSampler,
                                           uint64_t srcImageView,
                                           uint64_t dstImageView) noexcept {
#if HISN_USE_VULKAN
    if (!pipelinesReady_ || vkState_ == nullptr ||
        srcSampler == 0 || srcImageView == 0 || dstImageView == 0) {
        return false;
    }
    auto* state = static_cast<VulkanState*>(vkState_);
    const VkDescriptorImageInfo srcInfo{
        reinterpret_cast<VkSampler>(srcSampler),
        reinterpret_cast<VkImageView>(srcImageView),
        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
    };
    const VkDescriptorImageInfo dstInfo{
        VK_NULL_HANDLE,
        reinterpret_cast<VkImageView>(dstImageView),
        VK_IMAGE_LAYOUT_GENERAL
    };

    std::array<VkWriteDescriptorSet, 2> writes{};
    writes[0].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[0].dstSet = state->kawaseDescSet;
    writes[0].dstBinding = 0;
    writes[0].descriptorCount = 1;
    writes[0].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    writes[0].pImageInfo = &srcInfo;

    writes[1].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[1].dstSet = state->kawaseDescSet;
    writes[1].dstBinding = 1;
    writes[1].descriptorCount = 1;
    writes[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    writes[1].pImageInfo = &dstInfo;

    vkUpdateDescriptorSets(state->device, static_cast<uint32_t>(writes.size()), writes.data(), 0, nullptr);
    kawaseBound_ = true;
    return true;
#else
    (void)srcSampler;
    (void)srcImageView;
    (void)dstImageView;
    return false;
#endif
}

bool VulkanPipeline::dispatchLevel0(const Level0PushConstants& pc) noexcept {
#if HISN_USE_VULKAN
    if (!pipelinesReady_ || !level0Bound_ || vkState_ == nullptr) {
        return false;
    }
    auto* state = static_cast<VulkanState*>(vkState_);
    const uint32_t dimW = pc.runPreprocess ? std::max<uint32_t>(64u, pc.dstWidth) : 64u;
    const uint32_t dimH = pc.runPreprocess ? std::max<uint32_t>(64u, pc.dstHeight) : 64u;
    const uint32_t gx = (dimW + 7u) / 8u;
    const uint32_t gy = (dimH + 7u) / 8u;
    return submitCompute(*state, state->level0Pipeline, state->level0PipeLayout,
                         state->level0DescSet, &pc, sizeof(pc), gx, gy,
                         state->diffStatsBuffer);
#else
    (void)pc;
    return false;
#endif
}

bool VulkanPipeline::dispatchKawasePass(bool upsample,
                                        uint32_t dstWidth,
                                        uint32_t dstHeight,
                                        float offset) noexcept {
#if HISN_USE_VULKAN
    if (!pipelinesReady_ || !kawaseBound_ || vkState_ == nullptr || dstWidth == 0 || dstHeight == 0) {
        return false;
    }
    auto* state = static_cast<VulkanState*>(vkState_);
    KawasePushConstants pc{};
    pc.dstTexelWidth = 1.0f / static_cast<float>(dstWidth);
    pc.dstTexelHeight = 1.0f / static_cast<float>(dstHeight);
    pc.offset = offset;
    VkPipeline pipe = upsample ? state->kawaseUpPipeline : state->kawaseDownPipeline;
    const uint32_t gx = (dstWidth + 7u) / 8u;
    const uint32_t gy = (dstHeight + 7u) / 8u;
    return submitCompute(*state, pipe, state->kawasePipeLayout,
                         state->kawaseDescSet, &pc, sizeof(pc), gx, gy);
#else
    (void)upsample;
    (void)dstWidth;
    (void)dstHeight;
    (void)offset;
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
