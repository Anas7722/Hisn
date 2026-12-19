#pragma once

#include "hisn/image_hash_cache.hpp"
#include "hisn/inference_engine.hpp"
#include "hisn/nms.hpp"
#include "hisn/tracker.hpp"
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

    void setConfig(const EngineConfig& config) noexcept;
    const EngineConfig& config() const noexcept { return config_; }

    // Processes a frame using pre-allocated buffers.
    // Writes final NMS-filtered boxes to `outBoxes` and fills `timings`.
    size_t processFrame(std::span<const uint8_t> luma64,
                        std::span<const float> inputRgb,
                        std::span<BoundingBox> outBoxes,
                        FrameTimings& timings) noexcept;

    // Evaluates a decoded RGBA8 image for the embedded browser (Phase 2).
    // Uses dHash LRU cache first; on miss runs inference if model is loaded.
    ImageEvalResult evaluateRgbaImage(std::span<const uint8_t> rgba,
                                      uint32_t width,
                                      uint32_t height,
                                      uint32_t strideBytes) noexcept;

    float lastDecisionMs() const noexcept { return lastDecisionMs_; }

    InferenceBackend activeBackend() const noexcept { return inference_.activeBackend(); }
    bool isModelLoaded() const noexcept { return inference_.isLoaded(); }
    bool isVulkanReady() const noexcept { return vulkan_.isReady(); }
    VulkanPipeline& vulkan() noexcept { return vulkan_; }
    ImageHashCache& hashCache() noexcept { return hashCache_; }
    const ImageHashCache& hashCache() const noexcept { return hashCache_; }
    ByteTracker& tracker() noexcept { return tracker_; }
    const ByteTracker& tracker() const noexcept { return tracker_; }
    void resetTracker() noexcept { tracker_.reset(); }

    uint64_t detectorRuns() const noexcept { return tracker_.stats().detectorRuns; }
    uint64_t trackedFrames() const noexcept { return tracker_.stats().trackedFrames; }
    uint32_t activeTracks() const noexcept { return tracker_.activeTrackCount(); }
    float lastTrackerMs() const noexcept { return tracker_.stats().lastTrackerMs; }

private:
    EngineConfig config_;
    VulkanPipeline vulkan_;
    InferenceEngine inference_;
    NonMaxSuppression nms_;
    ByteTracker tracker_;
    ImageHashCache hashCache_;
    float lastDecisionMs_ = 0.0f;
    std::vector<float> evalInputRgb_;
    std::vector<BoundingBox> evalOutBoxes_;
    std::vector<BoundingBox> rawCandidates_;
    std::vector<BoundingBox> filteredCandidates_;
};

} // namespace hisn
