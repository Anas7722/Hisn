#pragma once

#include "hisn/image_hash_cache.hpp"
#include "hisn/inference_engine.hpp"
#include "hisn/nms.hpp"
#include "hisn/types.hpp"
#include "hisn/vulkan_pipeline.hpp"

#include <cstdint>
#include <span>
#include <string>
#include <vector>

namespace hisn {

// Main Phase 1 Speed Core orchestrator.
// Zero dynamic allocations inside `processFrame`.
class HisnEngine {
public:
    explicit HisnEngine(EngineConfig config = {});
    ~HisnEngine();

    HisnEngine(const HisnEngine&) = delete;
    HisnEngine& operator=(const HisnEngine&) = delete;

    bool initialize(const std::string& modelPath, const FallbackPolicy& policy = {});
    void shutdown() noexcept;

    void setConfig(const EngineConfig& config) noexcept { config_ = config; }
    const EngineConfig& config() const noexcept { return config_; }

    // Processes a frame using pre-allocated buffers.
    // Writes final NMS-filtered boxes to `outBoxes` and fills `timings`.
    size_t processFrame(std::span<const uint8_t> luma64,
                        std::span<const float> inputRgb,
                        std::span<BoundingBox> outBoxes,
                        FrameTimings& timings) noexcept;

    InferenceBackend activeBackend() const noexcept { return inference_.activeBackend(); }
    bool isModelLoaded() const noexcept { return inference_.isLoaded(); }
    bool isVulkanReady() const noexcept { return vulkan_.isReady(); }
    VulkanPipeline& vulkan() noexcept { return vulkan_; }
    ImageHashCache& hashCache() noexcept { return hashCache_; }
    const ImageHashCache& hashCache() const noexcept { return hashCache_; }

private:
    EngineConfig config_;
    VulkanPipeline vulkan_;
    InferenceEngine inference_;
    NonMaxSuppression nms_;
    ImageHashCache hashCache_;
    std::vector<BoundingBox> rawCandidates_;
    std::vector<BoundingBox> filteredCandidates_;
};

} // namespace hisn
