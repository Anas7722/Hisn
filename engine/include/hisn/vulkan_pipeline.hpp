#pragma once

#include "hisn/types.hpp"

#include <cstdint>
#include <span>

namespace hisn {

// RAII Vulkan compute pipeline wrapper for:
// - Level 0 fast gate (64x64 frame diff)
// - Resize & normalize preprocess (320x320 or 416x416)
// - Dual Kawase Blur (downsample + upsample)
class VulkanPipeline {
public:
    VulkanPipeline();
    ~VulkanPipeline();

    VulkanPipeline(const VulkanPipeline&) = delete;
    VulkanPipeline& operator=(const VulkanPipeline&) = delete;

    // Initializes Vulkan instance, physical/logical device, and compute queue.
    bool initialize(uint32_t inputSize);
    void shutdown() noexcept;

    bool isReady() const noexcept { return initialized_; }

    // Loads compiled SPIR-V shaders from disk or embedded byte spans.
    bool loadShaderModules(std::span<const uint8_t> level0Spv,
                           std::span<const uint8_t> kawaseDownSpv,
                           std::span<const uint8_t> kawaseUpSpv);

    // Evaluates Level 0 gate from 64x64 luma snapshots (CPU fallback path for host tests).
    // Returns changed pixel ratio [0..1].
    float computeFrameDiffRatio(std::span<const uint8_t> currentLuma64,
                                uint32_t diffThreshold) noexcept;

    bool hasValidShaders() const noexcept { return shadersLoaded_; }

private:
    bool initialized_ = false;
    bool shadersLoaded_ = false;
    uint32_t inputSize_ = 320;
    uint8_t prevLuma64_[64 * 64]{};
    bool hasPrevFrame_ = false;

    // Opaque Vulkan handles kept out of public header to stay lightweight.
    void* vkState_ = nullptr;
};

} // namespace hisn
