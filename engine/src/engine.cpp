#include "hisn/engine.hpp"

#include <chrono>

namespace hisn {

namespace {

using Clock = std::chrono::steady_clock;

float elapsedMs(Clock::time_point start, Clock::time_point end) noexcept {
    return std::chrono::duration<float, std::milli>(end - start).count();
}

} // namespace

HisnEngine::HisnEngine(EngineConfig config)
    : config_(config),
      nms_(4096) {
    rawCandidates_.resize(4096);
    filteredCandidates_.resize(4096);
}

HisnEngine::~HisnEngine() {
    shutdown();
}

bool HisnEngine::initialize(const std::string& modelPath, const FallbackPolicy& policy) {
    // Initialize Vulkan compute pipeline first; if unavailable, host/CPU diff still works.
    vulkan_.initialize(config_.inputSize);

    if (!modelPath.empty()) {
        return inference_.loadModel(modelPath, config_.inputSize, policy);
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
        timings.totalMs = elapsedMs(tStart, t1);
        return 0;
    }

    // Preprocess timing placeholder when GPU buffer path runs on device.
    const auto t2 = Clock::now();
    timings.preprocessMs = elapsedMs(t1, t2);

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

    const size_t outCount = nms_.apply(
        std::span<const BoundingBox>(filteredCandidates_.data(), enabledCount),
        config_.scoreThreshold,
        config_.iouThreshold,
        outBoxes);
    const auto t4 = Clock::now();
    timings.postprocessMs = elapsedMs(t3, t4);

    // Dual Kawase Blur dispatch timing executes on the Vulkan overlay surface on device.
    timings.blurMs = 0.0f;
    timings.totalMs = elapsedMs(tStart, t4);
    return outCount;
}

} // namespace hisn
