#pragma once

#include "hisn/types.hpp"

#include <cstdint>
#include <span>
#include <string>

namespace hisn {

enum class TensorLayout : uint8_t {
    Chw = 0,  // [1, 3, H, W]
    Nhwc = 1  // [1, H, W, 3]
};

enum class InferenceStatus : uint8_t {
    Ok = 0,
    Error = 1,
    NotLoaded = 2,
    UnsupportedOutput = 3
};

struct InferenceResult {
    std::size_t count = 0;
    InferenceStatus status = InferenceStatus::NotLoaded;
};

struct FallbackPolicy {
    bool allowNpuQnn = true;
    bool allowNpuNeuroPilot = true;
    bool allowNpuNnapi = true;
    bool allowGpuDelegate = true;
    bool allowCpuXnnpack = true;
};

// LiteRT-backed hybrid inference engine implementing:
// NPU (QNN / NeuroPilot / NNAPI) -> GPU (OpenCL/Vulkan) -> CPU (XNNPACK/NEON).
class InferenceEngine {
public:
    InferenceEngine();
    ~InferenceEngine();

    InferenceEngine(const InferenceEngine&) = delete;
    InferenceEngine& operator=(const InferenceEngine&) = delete;
    InferenceEngine(InferenceEngine&&) noexcept;
    InferenceEngine& operator=(InferenceEngine&&) noexcept;

    // Loads an INT8 model from disk and picks the fastest available backend.
    bool loadModel(const std::string& modelPath,
                   uint32_t inputSize,
                   const FallbackPolicy& policy = {});

    void unload() noexcept;

    // Executes inference on an RGB float32 [0..1] buffer matching `inputLayout()`.
    // Returns explicit status so callers never treat inference/quantization errors as "safe".
    InferenceResult inferWithStatus(std::span<const float> inputRgb,
                                    std::span<BoundingBox> outCandidates) noexcept;

    // Convenience wrapper preserving the existing API.
    size_t infer(std::span<const float> inputRgb,
                 std::span<BoundingBox> outCandidates) noexcept;

    InferenceBackend activeBackend() const noexcept { return activeBackend_; }
    bool isLoaded() const noexcept { return loaded_; }
    uint32_t inputSize() const noexcept { return inputSize_; }
    TensorLayout inputLayout() const noexcept { return inputLayout_; }
    bool isChw() const noexcept { return inputLayout_ == TensorLayout::Chw; }
    static bool hasLiteRtRuntime() noexcept;

private:
    bool tryBackend(InferenceBackend backend, const std::string& modelPath, uint32_t inputSize);

    InferenceBackend activeBackend_ = InferenceBackend::None;
    uint32_t inputSize_ = 320;
    TensorLayout inputLayout_ = TensorLayout::Chw;
    bool loaded_ = false;
    void* nativeHandle_ = nullptr; // opaque LiteRT interpreter handle
};

} // namespace hisn
