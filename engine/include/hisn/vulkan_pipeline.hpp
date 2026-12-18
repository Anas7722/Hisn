#pragma once

#include "hisn/types.hpp"

#include <cstdint>
#include <span>

namespace hisn {

struct Level0PushConstants {
    uint32_t dstWidth = 320;
    uint32_t dstHeight = 320;
    uint32_t diffThreshold = 12;
    uint32_t runPreprocess = 0;
};

struct KawasePushConstants {
    float dstTexelWidth = 0.0f;
    float dstTexelHeight = 0.0f;
    float offset = 1.0f;
};

// RAII Vulkan compute pipeline wrapper for:
// - Level 0 fast gate (64x64 frame diff) + optional resize/normalize preprocess
// - Dual Kawase Blur (downsample + upsample)
class VulkanPipeline {
public:
    VulkanPipeline();
    ~VulkanPipeline();

    VulkanPipeline(const VulkanPipeline&) = delete;
    VulkanPipeline& operator=(const VulkanPipeline&) = delete;

    // Initializes Vulkan instance, physical/logical device, compute queue, and command pool.
    bool initialize(uint32_t inputSize);
    void shutdown() noexcept;

    bool isReady() const noexcept { return initialized_; }

    // Loads compiled SPIR-V shaders and creates descriptor layouts, pipeline layouts, and compute pipelines.
    bool loadShaderModules(std::span<const uint8_t> level0Spv,
                           std::span<const uint8_t> kawaseDownSpv,
                           std::span<const uint8_t> kawaseUpSpv);

    // Records and submits Level 0 compute dispatch using pre-allocated command buffer & fence.
    // Returns false if GPU pipelines or descriptor sets are not bound via vkUpdateDescriptorSets.
    bool dispatchLevel0(const Level0PushConstants& pc) noexcept;

    // Records and submits Dual Kawase Blur downsample or upsample pass.
    // Returns false if GPU pipelines or descriptor sets are not bound via vkUpdateDescriptorSets.
    bool dispatchKawasePass(bool upsample,
                            uint32_t dstWidth,
                            uint32_t dstHeight,
                            float offset) noexcept;

    // Binds concrete Vulkan resources via vkUpdateDescriptorSets before dispatching.
    // Handles are passed as opaque uint64_t (VkSampler/VkImageView/VkBuffer) to keep header lightweight.
    // Requirement: `diffStatsBuffer` MUST be created with VK_BUFFER_USAGE_TRANSFER_DST_BIT
    // because dispatchLevel0() zeroes it via vkCmdFillBuffer before each shader dispatch.
    bool bindLevel0Descriptors(uint64_t currentSampler,
                               uint64_t currentImageView,
                               uint64_t prevLuma64ImageView,
                               uint64_t diffStatsBuffer,
                               uint64_t modelInputBuffer,
                               uint64_t modelInputBytes) noexcept;

    bool bindKawaseDescriptors(uint64_t srcSampler,
                               uint64_t srcImageView,
                               uint64_t dstImageView) noexcept;

    // Evaluates Level 0 gate from 64x64 luma snapshots (CPU fallback path for host tests).
    // Returns changed pixel ratio [0..1].
    float computeFrameDiffRatio(std::span<const uint8_t> currentLuma64,
                                uint32_t diffThreshold) noexcept;

    bool hasValidShaders() const noexcept { return shadersLoaded_; }
    bool hasComputePipelines() const noexcept { return pipelinesReady_; }

private:
    bool initialized_ = false;
    bool shadersLoaded_ = false;
    bool pipelinesReady_ = false;
    bool level0Bound_ = false;
    bool kawaseBound_ = false;
    uint32_t inputSize_ = 320;
    uint8_t prevLuma64_[64 * 64]{};
    bool hasPrevFrame_ = false;

    // Opaque Vulkan handles kept out of public header to stay lightweight.
    void* vkState_ = nullptr;
};

} // namespace hisn
