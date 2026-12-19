#pragma once

#include "hisn/types.hpp"

#include <cstdint>
#include <span>
#include <string>

namespace hisn {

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

    // Executes inference on a tightly packed NHWC RGB buffer [0..1] or INT8 quantized buffer.
    // Writes raw candidate boxes into `outCandidates` without allocating memory.
    size_t infer(std::span<const float> inputRgb,
                 std::span<BoundingBox> outCandidates) noexcept;

    InferenceBackend activeBackend() const noexcept { return activeBackend_; }
    bool isLoaded() const noexcept { return loaded_; }
    uint32_t inputSize() const noexcept { return inputSize_; }
    static bool hasLiteRtRuntime() noexcept;

private:
    bool tryBackend(InferenceBackend backend, const std::string& modelPath, uint32_t inputSize);

    InferenceBackend activeBackend_ = InferenceBackend::None;
    uint32_t inputSize_ = 320;
    bool loaded_ = false;
    void* nativeHandle_ = nullptr; // opaque LiteRT interpreter handle
};

} // namespace hisn
