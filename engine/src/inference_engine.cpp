#include "hisn/inference_engine.hpp"

#include <array>

#ifdef HISN_HAS_LITERT
#include "tensorflow/lite/c/c_api.h"
#endif

namespace hisn {

InferenceEngine::InferenceEngine() = default;

InferenceEngine::~InferenceEngine() {
    unload();
}

InferenceEngine::InferenceEngine(InferenceEngine&& other) noexcept
    : activeBackend_(other.activeBackend_),
      inputSize_(other.inputSize_),
      loaded_(other.loaded_),
      nativeHandle_(other.nativeHandle_) {
    other.activeBackend_ = InferenceBackend::None;
    other.loaded_ = false;
    other.nativeHandle_ = nullptr;
}

InferenceEngine& InferenceEngine::operator=(InferenceEngine&& other) noexcept {
    if (this != &other) {
        unload();
        activeBackend_ = other.activeBackend_;
        inputSize_ = other.inputSize_;
        loaded_ = other.loaded_;
        nativeHandle_ = other.nativeHandle_;
        other.activeBackend_ = InferenceBackend::None;
        other.loaded_ = false;
        other.nativeHandle_ = nullptr;
    }
    return *this;
}

bool InferenceEngine::hasLiteRtRuntime() noexcept {
#ifdef HISN_HAS_LITERT
    return true;
#else
    return false;
#endif
}

bool InferenceEngine::loadModel(const std::string& modelPath,
                                uint32_t inputSize,
                                const FallbackPolicy& policy) {
    unload();
    inputSize_ = inputSize;

    const std::array<std::pair<InferenceBackend, bool>, 5> chain{{
        {InferenceBackend::NpuQnn,        policy.allowNpuQnn},
        {InferenceBackend::NpuNeuroPilot, policy.allowNpuNeuroPilot},
        {InferenceBackend::NpuNnapi,      policy.allowNpuNnapi},
        {InferenceBackend::GpuDelegate,   policy.allowGpuDelegate},
        {InferenceBackend::CpuXnnpack,    policy.allowCpuXnnpack},
    }};

    for (const auto& [backend, enabled] : chain) {
        if (!enabled) {
            continue;
        }
        if (tryBackend(backend, modelPath, inputSize)) {
            activeBackend_ = backend;
            loaded_ = true;
            return true;
        }
    }

    return false;
}

bool InferenceEngine::tryBackend(InferenceBackend backend,
                                 const std::string& modelPath,
                                 uint32_t inputSize) {
    (void)backend;
    (void)modelPath;
    (void)inputSize;
#ifdef HISN_HAS_LITERT
    // LiteRT C API model loading and delegate binding attach here when
    // libtensorflowlite_c.so and QNN/GPU/XNNPACK delegates are linked.
    return false;
#else
    return false;
#endif
}

void InferenceEngine::unload() noexcept {
#ifdef HISN_HAS_LITERT
    if (nativeHandle_ != nullptr) {
        TfLiteInterpreterDelete(static_cast<TfLiteInterpreter*>(nativeHandle_));
        nativeHandle_ = nullptr;
    }
#endif
    loaded_ = false;
    activeBackend_ = InferenceBackend::None;
}

size_t InferenceEngine::infer(std::span<const float> inputRgb,
                              std::span<BoundingBox> outCandidates) noexcept {
    (void)inputRgb;
    (void)outCandidates;
    if (!loaded_) {
        return 0;
    }
#ifdef HISN_HAS_LITERT
    // Zero-allocation tensor copy/bind + invoke + decode into outCandidates.
    return 0;
#else
    return 0;
#endif
}

} // namespace hisn
