#pragma once

#include "hisn/image_hash_cache.hpp"
#include "hisn/inference_engine.hpp"
#include "hisn/nms.hpp"
#include "hisn/tracker.hpp"
#include "hisn/types.hpp"
#include "hisn/vulkan_pipeline.hpp"

#include <array>
#include <atomic>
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

    static constexpr std::size_t kPackedOverlayBoxFloats = 7; // [x1, y1, x2, y2, score, classId, trackId]
    static constexpr std::size_t kMaxOverlayBoxes = ByteTracker::kMaxTracks;
    static constexpr std::size_t kMosaicGrid = 8;
    static constexpr std::size_t kMosaicCells = kMosaicGrid * kMosaicGrid; // 64 ARGB cells per box
    static constexpr uint32_t kSettleStaticFrames = 3; // static frames after motion before 1 settle eval
    static constexpr float kAutoSceneCutDiffRatio = 0.35f; // auto reset on app switch / Recents

    // Processes an overlay frame through Level 0 gate -> cadence -> detector or Kalman predict.
    // Writes confirmed active tracks into `outPacked` (7 floats per box). Zero allocations.
    // Returns number of packed boxes written to `outPacked`.
    std::size_t processOverlayFrame(std::span<const uint8_t> luma64,
                                    std::span<const float> inputRgb,
                                    bool readingMode,
                                    bool forceSceneCut,
                                    std::span<float> outPacked,
                                    FrameTimings& timings) noexcept;

    // Zero-allocation overlay entry point accepting a locked RGBA8 buffer.
    // 1. Downsamples 64x64 luma for Level 0 frame-diff gate (0 NPU when static/reading mode).
    // 2. On detector frames, resizes directly into pre-allocated model input buffer
    //    matching inference_.inputSize() and inference_.inputLayout() (CHW or NHWC).
    // 3. Runs inference -> NMS -> ByteTracker (confirmHits=1) -> packed [0,1] 7-float boxes.
    std::size_t processOverlayRgbaBuffer(std::span<const uint8_t> rgba,
                                         uint32_t width,
                                         uint32_t height,
                                         uint32_t strideBytes,
                                         bool readingMode,
                                         bool forceSceneCut,
                                         std::span<float> outPacked,
                                         FrameTimings& timings) noexcept;

    // Same as processOverlayRgbaBuffer, additionally computing an 8x8 live-color
    // ARGB (0xFFRRGGBB) mosaic grid per detected box directly from the locked RGBA frame.
    std::size_t processOverlayRgbaBufferWithMosaic(std::span<const uint8_t> rgba,
                                                   uint32_t width,
                                                   uint32_t height,
                                                   uint32_t strideBytes,
                                                   bool readingMode,
                                                   bool forceSceneCut,
                                                   std::span<float> outPacked,
                                                   std::span<int32_t> outMosaicArgb,
                                                   FrameTimings& timings) noexcept;

    // Computes an 8x8 average-color ARGB (0xFFRRGGBB) mosaic per normalized [x1,y1,x2,y2]
    // box in `packedBoxes` (stride kPackedOverlayBoxFloats) using a fast 3x3 sub-grid per cell.
    // Returns number of boxes whose mosaic cells were written into `outArgb`.
    static std::size_t computeBoxMosaicColors(std::span<const uint8_t> rgba,
                                              uint32_t width,
                                              uint32_t height,
                                              uint32_t strideBytes,
                                              const float* packedBoxes,
                                              std::size_t boxCount,
                                              std::span<int32_t> outArgb) noexcept;

    // Serializes confirmed TrackedBox entries into packed 7-float tuples:
    // [x1, y1, x2, y2, score, classId, trackId]. Truncates safely to `outPacked`.
    static std::size_t packTrackedBoxes(std::span<const TrackedBox> tracks,
                                        std::span<float> outPacked) noexcept;

    // Resizes RGBA8 pixels into normalized float32 [0..1] RGB buffer matching `layout`
    // (CHW [3, dstSide, dstSide] or NHWC [dstSide, dstSide, 3]). Zero allocations.
    static void resizeRgbaToRgb(std::span<const uint8_t> rgba,
                                uint32_t width,
                                uint32_t height,
                                uint32_t strideBytes,
                                uint32_t dstSide,
                                TensorLayout layout,
                                std::span<float> dstRgb) noexcept;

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
    uint64_t level0Skipped() const noexcept { return level0SkippedCount_.load(std::memory_order_relaxed); }
    uint64_t settleDetections() const noexcept { return settleDetectionsCount_.load(std::memory_order_relaxed); }
    float lastTrackerMs() const noexcept { return tracker_.stats().lastTrackerMs; }

private:
    EngineConfig config_;
    VulkanPipeline vulkan_;
    InferenceEngine inference_;
    NonMaxSuppression nms_;
    ByteTracker tracker_;
    ImageHashCache hashCache_;
    float lastDecisionMs_ = 0.0f;
    std::atomic<uint64_t> level0SkippedCount_{0};
    std::atomic<uint64_t> settleDetectionsCount_{0};
    bool motionSeenSinceLastDetect_ = false;
    bool hasPrevLuma64_ = false;
    uint32_t staticStreak_ = 0;
    std::array<uint8_t, 64 * 64> overlayLuma64_{};
    std::array<BoundingBox, kMaxOverlayBoxes> overlayOutBoxes_{};
    std::array<TrackedBox, kMaxOverlayBoxes> overlayTrackedBoxes_{};
    std::array<int32_t, kMaxOverlayBoxes * kMosaicCells> cachedOverlayMosaic_{};
    std::size_t cachedOverlayMosaicCount_ = 0;
    std::vector<float> evalInputRgb_;
    std::vector<BoundingBox> evalOutBoxes_;
    std::vector<BoundingBox> rawCandidates_;
    std::vector<BoundingBox> filteredCandidates_;
};

} // namespace hisn
