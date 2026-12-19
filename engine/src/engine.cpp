#include "hisn/engine.hpp"

#include <algorithm>
#include <chrono>

namespace hisn {

namespace {

using Clock = std::chrono::steady_clock;

float elapsedMs(Clock::time_point start, Clock::time_point end) noexcept {
    return std::chrono::duration<float, std::milli>(end - start).count();
}

TrackerConfig makeTrackerConfig(const EngineConfig& cfg) noexcept {
    TrackerConfig tc{};
    tc.detectInterval = cfg.detectInterval;
    tc.highScoreThreshold = cfg.scoreThreshold;
    tc.lowScoreThreshold = std::min(cfg.trackerLowScoreThreshold, cfg.scoreThreshold);
    tc.matchIouThreshold = cfg.trackerMatchIouThreshold;
    tc.maxMissed = cfg.trackerMaxMissed;
    return tc;
}

} // namespace

HisnEngine::HisnEngine(EngineConfig config)
    : config_(config),
      nms_(4096),
      tracker_(makeTrackerConfig(config_)),
      hashCache_(512, 4) {
    const std::size_t side = config_.inputSize > 0 ? config_.inputSize : 320u;
    evalInputRgb_.resize(side * side * 3u);
    evalOutBoxes_.resize(config_.maxBoxes > 0 ? config_.maxBoxes : 64u);
    rawCandidates_.resize(4096);
    filteredCandidates_.resize(4096);
}

HisnEngine::~HisnEngine() {
    shutdown();
}

void HisnEngine::setConfig(const EngineConfig& config) noexcept {
    config_ = config;
    tracker_.setConfig(makeTrackerConfig(config_));
}

bool HisnEngine::initialize(const std::string& modelPath, const FallbackPolicy& policy) {
    // Initialize Vulkan compute pipeline first; if unavailable, host/CPU diff still works.
    vulkan_.initialize(config_.inputSize);

    if (!modelPath.empty()) {
        const bool ok = inference_.loadModel(modelPath, config_.inputSize, policy);
        if (ok) {
            // Pre-allocate input tensor buffer ONCE to match the loaded model's true input size
            // (e.g., 640x640 for YOLO11n, 320x320 for 320 models) — zero per-frame allocations.
            const std::size_t modelSide = inference_.inputSize() > 0 ? inference_.inputSize() : 320u;
            const std::size_t needed = modelSide * modelSide * 3u;
            if (evalInputRgb_.size() < needed) {
                evalInputRgb_.resize(needed);
            }
        }
        return ok;
    }
    return false;
}

void HisnEngine::shutdown() noexcept {
    inference_.unload();
    vulkan_.shutdown();
}

size_t HisnEngine::processFrame(std::span<const uint8_t> luma64,
                                std::span<const float> inputRgb,
                                std::span<BoundingBox> outBoxes,
                                FrameTimings& timings) noexcept {
    const auto tStart = Clock::now();
    timings = {};

    // Level 0 fast gate: skip immediately in reading mode or when frame is static.
    const auto t0 = Clock::now();
    const float changedRatio = config_.readingMode
        ? 0.0f
        : vulkan_.computeFrameDiffRatio(luma64, config_.diffThreshold);
    const auto t1 = Clock::now();
    timings.level0DiffMs = elapsedMs(t0, t1);

    if (config_.readingMode || changedRatio < config_.minChangedRatio) {
        timings.skippedByGate = true;
        timings.detectorRan = false;
        level0SkippedCount_.fetch_add(1, std::memory_order_relaxed);
        timings.totalMs = elapsedMs(tStart, t1);
        return 0;
    }

    // Preprocess timing placeholder when GPU buffer path runs on device.
    const auto t2 = Clock::now();
    timings.preprocessMs = elapsedMs(t1, t2);

    // ByteTrack cadence: on intermediate frames, predict existing tracks with zero detector calls.
    if (!tracker_.shouldRunDetector()) {
        const size_t outCount = tracker_.predict(outBoxes);
        const auto t3 = Clock::now();
        timings.inferenceMs = 0.0f;
        timings.trackerMs = elapsedMs(t2, t3);
        timings.postprocessMs = timings.trackerMs;
        timings.detectorRan = false;
        timings.blurMs = 0.0f;
        timings.totalMs = elapsedMs(tStart, t3);
        return outCount;
    }

    // Hybrid inference (NPU -> GPU -> CPU).
    const size_t rawCount = inference_.infer(inputRgb, rawCandidates_);
    const auto t3 = Clock::now();
    timings.inferenceMs = elapsedMs(t2, t3);

    // Filter disabled classes in-place before NMS (zero allocations).
    size_t enabledCount = 0;
    for (size_t i = 0; i < rawCount; ++i) {
        const auto idx = static_cast<size_t>(rawCandidates_[i].classId);
        if (idx < config_.enabledClasses.size() && config_.enabledClasses[idx]) {
            filteredCandidates_[enabledCount++] = rawCandidates_[i];
        }
    }

    // Keep low-score candidates above trackerLowScoreThreshold so ByteTrack stage 2 can recover tracks.
    const float nmsScoreFloor = std::min(config_.scoreThreshold, config_.trackerLowScoreThreshold);
    const size_t maxNmsOut = std::min(evalOutBoxes_.size(), ByteTracker::kMaxDetections);
    const size_t nmsCount = nms_.apply(
        std::span<const BoundingBox>(filteredCandidates_.data(), enabledCount),
        nmsScoreFloor,
        config_.iouThreshold,
        std::span<BoundingBox>(evalOutBoxes_.data(), maxNmsOut));
    const auto tNms = Clock::now();

    const size_t outCount = tracker_.update(
        std::span<const BoundingBox>(evalOutBoxes_.data(), nmsCount),
        outBoxes);
    const auto t4 = Clock::now();
    timings.trackerMs = elapsedMs(tNms, t4);
    timings.postprocessMs = elapsedMs(t3, t4);
    timings.detectorRan = true;

    // Dual Kawase Blur dispatch timing executes on the Vulkan overlay surface on device.
    timings.blurMs = 0.0f;
    timings.totalMs = elapsedMs(tStart, t4);
    return outCount;
}

std::size_t HisnEngine::packTrackedBoxes(std::span<const TrackedBox> tracks,
                                         std::span<float> outPacked) noexcept {
    const std::size_t maxBoxes = outPacked.size() / kPackedOverlayBoxFloats;
    std::size_t written = 0;
    for (std::size_t i = 0; i < tracks.size() && written < maxBoxes; ++i) {
        const TrackedBox& tb = tracks[i];
        if (!tb.confirmed) {
            continue;
        }
        // Keep packed boxes and live-color mosaic arrays strictly 1:1 aligned.
        if (!(tb.box.x2 > tb.box.x1 && tb.box.y2 > tb.box.y1)) {
            continue;
        }
        const std::size_t base = written * kPackedOverlayBoxFloats;
        outPacked[base + 0] = tb.box.x1;
        outPacked[base + 1] = tb.box.y1;
        outPacked[base + 2] = tb.box.x2;
        outPacked[base + 3] = tb.box.y2;
        outPacked[base + 4] = tb.box.score;
        outPacked[base + 5] = static_cast<float>(tb.box.classId);
        outPacked[base + 6] = static_cast<float>(tb.trackId);
        ++written;
    }
    return written;
}

std::size_t HisnEngine::processOverlayFrame(std::span<const uint8_t> luma64,
                                            std::span<const float> inputRgb,
                                            bool readingMode,
                                            bool forceSceneCut,
                                            std::span<float> outPacked,
                                            FrameTimings& timings) noexcept {
    if (forceSceneCut) {
        tracker_.reset();
        motionSeenSinceLastDetect_ = false;
        staticStreak_ = 0;
        cachedOverlayMosaicCount_ = 0;
    }

    if (readingMode || config_.readingMode) {
        motionSeenSinceLastDetect_ = false;
        staticStreak_ = 0;
        cachedOverlayMosaicCount_ = 0;
        timings = {};
        timings.skippedByGate = true;
        timings.detectorRan = false;
        level0SkippedCount_.fetch_add(1, std::memory_order_relaxed);
        return 0;
    }

    processFrame(luma64, inputRgb, overlayOutBoxes_, timings);
    if (timings.skippedByGate) {
        // Static screen (not reading mode): keep existing confirmed tracks visible with 0 NPU.
        const std::size_t trackCount = tracker_.getActiveTracks(overlayTrackedBoxes_);
        return packTrackedBoxes(
            std::span<const TrackedBox>(overlayTrackedBoxes_.data(), trackCount),
            outPacked);
    }

    staticStreak_ = 0;
    motionSeenSinceLastDetect_ = !timings.detectorRan;

    const std::size_t trackCount = tracker_.getActiveTracks(overlayTrackedBoxes_);
    return packTrackedBoxes(
        std::span<const TrackedBox>(overlayTrackedBoxes_.data(), trackCount),
        outPacked);
}

std::size_t HisnEngine::processOverlayRgbaBuffer(std::span<const uint8_t> rgba,
                                                 uint32_t width,
                                                 uint32_t height,
                                                 uint32_t strideBytes,
                                                 bool readingMode,
                                                 bool forceSceneCut,
                                                 std::span<float> outPacked,
                                                 FrameTimings& timings) noexcept {
    const auto tStart = Clock::now();
    timings = {};

    if (forceSceneCut) {
        tracker_.reset();
        motionSeenSinceLastDetect_ = false;
        staticStreak_ = 0;
        cachedOverlayMosaicCount_ = 0;
    }

    if (readingMode || config_.readingMode) {
        motionSeenSinceLastDetect_ = false;
        staticStreak_ = 0;
        cachedOverlayMosaicCount_ = 0;
        timings.skippedByGate = true;
        timings.detectorRan = false;
        level0SkippedCount_.fetch_add(1, std::memory_order_relaxed);
        return 0;
    }

    if (rgba.empty() || width == 0 || height == 0 ||
        strideBytes < static_cast<uint64_t>(width) * 4u) {
        timings.skippedByGate = true;
        timings.detectorRan = false;
        return 0;
    }

    const std::size_t minBytes =
        static_cast<std::size_t>(height - 1u) * strideBytes + static_cast<std::size_t>(width) * 4u;
    if (rgba.size() < minBytes) {
        timings.skippedByGate = true;
        timings.detectorRan = false;
        return 0;
    }

    // Downsample RGBA8 directly into pre-allocated 64x64 luma buffer for Level 0 gate.
    const auto t0 = Clock::now();
    for (uint32_t y = 0; y < 64; ++y) {
        const uint32_t sy = static_cast<uint32_t>(
            (static_cast<uint64_t>(y) * height) / 64u);
        const uint8_t* row = rgba.data() + static_cast<std::size_t>(sy) * strideBytes;
        for (uint32_t x = 0; x < 64; ++x) {
            const uint32_t sx = static_cast<uint32_t>(
                (static_cast<uint64_t>(x) * width) / 64u);
            const uint8_t* px = row + static_cast<std::size_t>(sx) * 4u;
            // Fast integer BT.601 luma approximation: (77*R + 150*G + 29*B) >> 8
            overlayLuma64_[y * 64u + x] = static_cast<uint8_t>(
                (77u * px[0] + 150u * px[1] + 29u * px[2]) >> 8u);
        }
    }

    const float changedRatio = vulkan_.computeFrameDiffRatio(overlayLuma64_, config_.diffThreshold);
    const auto t1 = Clock::now();
    timings.level0DiffMs = elapsedMs(t0, t1);

    // Auto scene-cut reset on app switch / Recents transition so stale full-screen boxes never linger.
    const bool autoSceneCut = hasPrevLuma64_ && (changedRatio >= kAutoSceneCutDiffRatio);
    hasPrevLuma64_ = true;
    if (autoSceneCut) {
        tracker_.reset();
        cachedOverlayMosaicCount_ = 0;
        motionSeenSinceLastDetect_ = false;
        staticStreak_ = 0;
    }

    const bool isStatic = (changedRatio < config_.minChangedRatio);
    bool forceSettleDetect = false;

    if (isStatic) {
        ++staticStreak_;
        if (motionSeenSinceLastDetect_ && staticStreak_ == kSettleStaticFrames) {
            // Fire exactly one post-motion settle evaluation so newly landed thumbnails
            // are detected & mosaicked, then immediately return to 0 NPU static gating.
            forceSettleDetect = true;
        } else {
            // Keep existing confirmed boxes visible on static frames (zero flicker, 0 NPU).
            timings.skippedByGate = true;
            timings.detectorRan = false;
            level0SkippedCount_.fetch_add(1, std::memory_order_relaxed);
            timings.totalMs = elapsedMs(tStart, t1);
            const std::size_t trackCount = tracker_.getActiveTracks(overlayTrackedBoxes_);
            return packTrackedBoxes(
                std::span<const TrackedBox>(overlayTrackedBoxes_.data(), trackCount),
                outPacked);
        }
    } else {
        staticStreak_ = 0;
    }

    const auto t2 = Clock::now();
    timings.preprocessMs = elapsedMs(t1, t2);

    if (!forceSettleDetect && !tracker_.shouldRunDetector()) {
        tracker_.predict(overlayOutBoxes_);
        const auto t3 = Clock::now();
        timings.inferenceMs = 0.0f;
        timings.trackerMs = elapsedMs(t2, t3);
        timings.postprocessMs = timings.trackerMs;
        timings.detectorRan = false;
        timings.totalMs = elapsedMs(tStart, t3);
        motionSeenSinceLastDetect_ = true;

        const std::size_t trackCount = tracker_.getActiveTracks(overlayTrackedBoxes_);
        return packTrackedBoxes(
            std::span<const TrackedBox>(overlayTrackedBoxes_.data(), trackCount),
            outPacked);
    }

    std::span<const float> inputSpan{};
    if (inference_.isLoaded()) {
        const uint32_t side = inference_.inputSize() > 0 ? inference_.inputSize()
                            : (config_.inputSize > 0 ? config_.inputSize : 320u);
        const std::size_t needed = static_cast<std::size_t>(side) * side * 3u;
        if (evalInputRgb_.size() >= needed) {
            resizeRgbaToRgb(
                rgba,
                width,
                height,
                strideBytes,
                side,
                inference_.inputLayout(),
                std::span<float>(evalInputRgb_.data(), needed));
            inputSpan = std::span<const float>(evalInputRgb_.data(), needed);
        }
    }

    const size_t rawCount = inference_.infer(inputSpan, rawCandidates_);
    const auto t3 = Clock::now();
    timings.inferenceMs = elapsedMs(t2, t3);

    size_t enabledCount = 0;
    for (size_t i = 0; i < rawCount; ++i) {
        const auto idx = static_cast<size_t>(rawCandidates_[i].classId);
        if (idx < config_.enabledClasses.size() && config_.enabledClasses[idx]) {
            filteredCandidates_[enabledCount++] = rawCandidates_[i];
        }
    }

    const float nmsScoreFloor = std::min(config_.scoreThreshold, config_.trackerLowScoreThreshold);
    const size_t maxNmsOut = std::min(evalOutBoxes_.size(), ByteTracker::kMaxDetections);
    const size_t nmsCount = nms_.apply(
        std::span<const BoundingBox>(filteredCandidates_.data(), enabledCount),
        nmsScoreFloor,
        config_.iouThreshold,
        std::span<BoundingBox>(evalOutBoxes_.data(), maxNmsOut));
    const auto tNms = Clock::now();

    tracker_.update(
        std::span<const BoundingBox>(evalOutBoxes_.data(), nmsCount),
        overlayOutBoxes_);
    const auto t4 = Clock::now();
    timings.trackerMs = elapsedMs(tNms, t4);
    timings.postprocessMs = elapsedMs(t3, t4);
    timings.detectorRan = true;
    timings.totalMs = elapsedMs(tStart, t4);

    motionSeenSinceLastDetect_ = false;
    if (forceSettleDetect) {
        settleDetectionsCount_.fetch_add(1, std::memory_order_relaxed);
    }

    const std::size_t trackCount = tracker_.getActiveTracks(overlayTrackedBoxes_);
    return packTrackedBoxes(
        std::span<const TrackedBox>(overlayTrackedBoxes_.data(), trackCount),
        outPacked);
}

std::size_t HisnEngine::computeBoxMosaicColors(std::span<const uint8_t> rgba,
                                               uint32_t width,
                                               uint32_t height,
                                               uint32_t strideBytes,
                                               const float* packedBoxes,
                                               std::size_t boxCount,
                                               std::span<int32_t> outArgb) noexcept {
    if (rgba.empty() || width == 0 || height == 0 || packedBoxes == nullptr || boxCount == 0 ||
        strideBytes < static_cast<uint64_t>(width) * 4u) {
        return 0;
    }

    const std::size_t minBytes =
        static_cast<std::size_t>(height - 1u) * strideBytes + static_cast<std::size_t>(width) * 4u;
    if (rgba.size() < minBytes) {
        return 0;
    }

    const std::size_t maxOutBoxes = outArgb.size() / kMosaicCells;
    const std::size_t count = std::min(boxCount, maxOutBoxes);
    if (count == 0) {
        return 0;
    }

    constexpr uint32_t kSubSamples = 3;
    constexpr uint32_t kTotalSamples = kSubSamples * kSubSamples;
    constexpr int32_t kFallbackArgb = static_cast<int32_t>(0xFF14181Eu);

    for (std::size_t b = 0; b < count; ++b) {
        const std::size_t pBase = b * kPackedOverlayBoxFloats;
        const float x1 = std::clamp(packedBoxes[pBase + 0], 0.0f, 1.0f);
        const float y1 = std::clamp(packedBoxes[pBase + 1], 0.0f, 1.0f);
        const float x2 = std::clamp(packedBoxes[pBase + 2], 0.0f, 1.0f);
        const float y2 = std::clamp(packedBoxes[pBase + 3], 0.0f, 1.0f);

        const std::size_t outBase = b * kMosaicCells;
        if (!(x2 > x1 && y2 > y1)) {
            for (std::size_t i = 0; i < kMosaicCells; ++i) {
                outArgb[outBase + i] = kFallbackArgb;
            }
            continue;
        }

        const float bw = x2 - x1;
        const float bh = y2 - y1;
        const float invGrid = 1.0f / static_cast<float>(kMosaicGrid);
        const float maxX = static_cast<float>(width - 1u);
        const float maxY = static_cast<float>(height - 1u);

        for (std::size_t gy = 0; gy < kMosaicGrid; ++gy) {
            const float cellY0 = y1 + static_cast<float>(gy) * bh * invGrid;
            const float cellH = bh * invGrid;
            for (std::size_t gx = 0; gx < kMosaicGrid; ++gx) {
                const float cellX0 = x1 + static_cast<float>(gx) * bw * invGrid;
                const float cellW = bw * invGrid;

                uint32_t sumR = 0;
                uint32_t sumG = 0;
                uint32_t sumB = 0;

                for (uint32_t sy = 0; sy < kSubSamples; ++sy) {
                    const float ny = cellY0 + (static_cast<float>(sy) + 0.5f) * (cellH / static_cast<float>(kSubSamples));
                    const uint32_t py = static_cast<uint32_t>(std::clamp(ny * static_cast<float>(height), 0.0f, maxY));
                    const uint8_t* row = rgba.data() + static_cast<std::size_t>(py) * strideBytes;

                    for (uint32_t sx = 0; sx < kSubSamples; ++sx) {
                        const float nx = cellX0 + (static_cast<float>(sx) + 0.5f) * (cellW / static_cast<float>(kSubSamples));
                        const uint32_t px = static_cast<uint32_t>(std::clamp(nx * static_cast<float>(width), 0.0f, maxX));
                        const uint8_t* p = row + static_cast<std::size_t>(px) * 4u;
                        sumR += p[0];
                        sumG += p[1];
                        sumB += p[2];
                    }
                }

                const uint32_t r = sumR / kTotalSamples;
                const uint32_t g = sumG / kTotalSamples;
                const uint32_t bl = sumB / kTotalSamples;
                outArgb[outBase + gy * kMosaicGrid + gx] =
                    static_cast<int32_t>(0xFF000000u | (r << 16u) | (g << 8u) | bl);
            }
        }
    }

    return count;
}

std::size_t HisnEngine::processOverlayRgbaBufferWithMosaic(std::span<const uint8_t> rgba,
                                                           uint32_t width,
                                                           uint32_t height,
                                                           uint32_t strideBytes,
                                                           bool readingMode,
                                                           bool forceSceneCut,
                                                           std::span<float> outPacked,
                                                           std::span<int32_t> outMosaicArgb,
                                                           FrameTimings& timings) noexcept {
    if (readingMode || config_.readingMode) {
        cachedOverlayMosaicCount_ = 0;
        return processOverlayRgbaBuffer(
            rgba, width, height, strideBytes, true, forceSceneCut, outPacked, timings);
    }

    const std::size_t count = processOverlayRgbaBuffer(
        rgba, width, height, strideBytes, false, forceSceneCut, outPacked, timings);

    if (count == 0) {
        if (!timings.skippedByGate) {
            cachedOverlayMosaicCount_ = 0;
        }
        return 0;
    }

    if (!outMosaicArgb.empty()) {
        if (timings.skippedByGate && count == cachedOverlayMosaicCount_) {
            const std::size_t copyCount = std::min(outMosaicArgb.size(), count * kMosaicCells);
            for (std::size_t i = 0; i < copyCount; ++i) {
                outMosaicArgb[i] = cachedOverlayMosaic_[i];
            }
        } else {
            const std::size_t mosaicked = computeBoxMosaicColors(
                rgba, width, height, strideBytes, outPacked.data(), count, outMosaicArgb);
            const std::size_t cacheCount = std::min(cachedOverlayMosaic_.size(), mosaicked * kMosaicCells);
            for (std::size_t i = 0; i < cacheCount; ++i) {
                cachedOverlayMosaic_[i] = outMosaicArgb[i];
            }
            cachedOverlayMosaicCount_ = mosaicked;
        }
    }
    return count;
}

void HisnEngine::resizeRgbaToRgb(std::span<const uint8_t> rgba,
                                 uint32_t width,
                                 uint32_t height,
                                 uint32_t strideBytes,
                                 uint32_t dstSide,
                                 TensorLayout layout,
                                 std::span<float> dstRgb) noexcept {
    if (width == 0 || height == 0 || dstSide == 0 ||
        strideBytes < static_cast<uint64_t>(width) * 4u) {
        return;
    }
    const std::size_t plane = static_cast<std::size_t>(dstSide) * dstSide;
    if (dstRgb.size() < plane * 3u) {
        return;
    }
    if (layout == TensorLayout::Nhwc) {
        for (uint32_t y = 0; y < dstSide; ++y) {
            const uint32_t sy = static_cast<uint32_t>(
                (static_cast<uint64_t>(y) * height) / dstSide);
            const uint8_t* row = rgba.data() + static_cast<std::size_t>(sy) * strideBytes;
            const std::size_t dstRow = static_cast<std::size_t>(y) * dstSide * 3u;
            for (uint32_t x = 0; x < dstSide; ++x) {
                const uint32_t sx = static_cast<uint32_t>(
                    (static_cast<uint64_t>(x) * width) / dstSide);
                const uint8_t* px = row + static_cast<std::size_t>(sx) * 4u;
                const std::size_t dstIdx = dstRow + static_cast<std::size_t>(x) * 3u;
                dstRgb[dstIdx + 0] = px[0] * (1.0f / 255.0f);
                dstRgb[dstIdx + 1] = px[1] * (1.0f / 255.0f);
                dstRgb[dstIdx + 2] = px[2] * (1.0f / 255.0f);
            }
        }
    } else {
        for (uint32_t y = 0; y < dstSide; ++y) {
            const uint32_t sy = static_cast<uint32_t>(
                (static_cast<uint64_t>(y) * height) / dstSide);
            const uint8_t* row = rgba.data() + static_cast<std::size_t>(sy) * strideBytes;
            const std::size_t dstRow = static_cast<std::size_t>(y) * dstSide;
            for (uint32_t x = 0; x < dstSide; ++x) {
                const uint32_t sx = static_cast<uint32_t>(
                    (static_cast<uint64_t>(x) * width) / dstSide);
                const uint8_t* px = row + static_cast<std::size_t>(sx) * 4u;
                const std::size_t dstIdx = dstRow + x;
                dstRgb[dstIdx] = px[0] * (1.0f / 255.0f);
                dstRgb[plane + dstIdx] = px[1] * (1.0f / 255.0f);
                dstRgb[2u * plane + dstIdx] = px[2] * (1.0f / 255.0f);
            }
        }
    }
}

ImageEvalResult HisnEngine::evaluateRgbaImage(std::span<const uint8_t> rgba,
                                              uint32_t width,
                                              uint32_t height,
                                              uint32_t strideBytes) noexcept {
    const auto tStart = Clock::now();
    ImageEvalResult result{};

    if (width == 0 || height == 0 || strideBytes < static_cast<uint64_t>(width) * 4u) {
        result.status = ImageEvalStatus::UnverifiedBlur;
        result.decisionMs = elapsedMs(tStart, Clock::now());
        lastDecisionMs_ = result.decisionMs;
        return result;
    }

    if (config_.readingMode) {
        result.status = ImageEvalStatus::ReadingModeBlur;
        result.decisionMs = elapsedMs(tStart, Clock::now());
        lastDecisionMs_ = result.decisionMs;
        return result;
    }

    const uint64_t hash = computeDHash64FromRgba(rgba, width, height, strideBytes);
    const ImageHashVerdict cached = hashCache_.lookup(hash);
    if (cached.hit) {
        result.status = cached.safe ? ImageEvalStatus::SafeCacheHit
                                    : ImageEvalStatus::UnsafeCacheHit;
        result.hammingDistance = cached.hammingDistance;
        result.decisionMs = elapsedMs(tStart, Clock::now());
        lastDecisionMs_ = result.decisionMs;
        return result;
    }

    if (!inference_.isLoaded()) {
        // Zero-Leak policy: without a loaded model, keep the image blurred.
        result.status = ImageEvalStatus::UnverifiedBlur;
        result.decisionMs = elapsedMs(tStart, Clock::now());
        lastDecisionMs_ = result.decisionMs;
        return result;
    }

    // Nearest-neighbor resize into pre-allocated normalized RGB buffer [0..1]
    // matching the loaded model's actual input size and layout (CHW or NHWC).
    const uint32_t side = inference_.inputSize() > 0 ? inference_.inputSize()
                        : (config_.inputSize > 0 ? config_.inputSize : 320u);
    const std::size_t plane = static_cast<std::size_t>(side) * side;
    resizeRgbaToRgb(rgba, width, height, strideBytes, side, inference_.inputLayout(), evalInputRgb_);

    const InferenceResult infRes = inference_.inferWithStatus(
        std::span<const float>(evalInputRgb_.data(), std::min(evalInputRgb_.size(), plane * 3u)),
        rawCandidates_);
    if (infRes.status != InferenceStatus::Ok) {
        // Fail-closed: never cache inference/quantization errors as SAFE.
        result.status = ImageEvalStatus::UnverifiedBlur;
        result.decisionMs = elapsedMs(tStart, Clock::now());
        lastDecisionMs_ = result.decisionMs;
        return result;
    }

    const std::size_t rawCount = infRes.count;

    std::size_t enabledCount = 0;
    for (std::size_t i = 0; i < rawCount; ++i) {
        const auto idx = static_cast<std::size_t>(rawCandidates_[i].classId);
        if (idx < config_.enabledClasses.size() && config_.enabledClasses[idx]) {
            filteredCandidates_[enabledCount++] = rawCandidates_[i];
        }
    }

    const std::size_t maxOut = std::min(evalOutBoxes_.size(), static_cast<std::size_t>(config_.maxBoxes));
    const std::size_t outCount = nms_.apply(
        std::span<const BoundingBox>(filteredCandidates_.data(), enabledCount),
        config_.scoreThreshold,
        config_.iouThreshold,
        std::span<BoundingBox>(evalOutBoxes_.data(), maxOut));

    const bool safe = (outCount == 0);
    hashCache_.insert(hash, safe);

    result.status = safe ? ImageEvalStatus::SafeMiss : ImageEvalStatus::UnsafeMiss;
    result.decisionMs = elapsedMs(tStart, Clock::now());
    lastDecisionMs_ = result.decisionMs;
    return result;
}

} // namespace hisn
