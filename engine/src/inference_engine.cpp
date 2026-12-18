#include "hisn/inference_engine.hpp"
#include "hisn/yolo11_decoder.hpp"

#include <array>
#include <cstring>

#ifdef HISN_HAS_LITERT
#include "hisn/litert_c_api.h"
#include <cstdio>
#endif

namespace hisn {

namespace {

#ifdef HISN_HAS_LITERT
struct LiteRtState {
    TfLiteModel* model = nullptr;
    TfLiteInterpreterOptions* options = nullptr;
    TfLiteInterpreter* interpreter = nullptr;
};

void destroyLiteRt(void*& handle) noexcept {
    if (handle == nullptr) {
        return;
    }
    auto* state = static_cast<LiteRtState*>(handle);
    if (state->interpreter != nullptr) {
        TfLiteInterpreterDelete(state->interpreter);
    }
    if (state->options != nullptr) {
        TfLiteInterpreterOptionsDelete(state->options);
    }
    if (state->model != nullptr) {
        TfLiteModelDelete(state->model);
    }
    delete state;
    handle = nullptr;
}
#endif

} // namespace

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
    auto* state = new LiteRtState();
    state->model = TfLiteModelCreateFromFile(modelPath.c_str());
    if (state->model == nullptr) {
        void* raw = state;
        destroyLiteRt(raw);
        return false;
    }

    state->options = TfLiteInterpreterOptionsCreate();
    TfLiteInterpreterOptionsSetNumThreads(state->options, 4);

    // Delegate binding: QNN/NeuroPilot/GPU attach via external delegate packages.
    // Built-in libLiteRt.so provides NNAPI and XNNPACK/KleidiAI CPU acceleration.
    if (backend == InferenceBackend::NpuQnn ||
        backend == InferenceBackend::NpuNeuroPilot ||
        backend == InferenceBackend::GpuDelegate) {
        void* raw = state;
        destroyLiteRt(raw);
        return false;
    }

    if (backend == InferenceBackend::NpuNnapi) {
        TfLiteInterpreterOptionsSetUseNNAPI(state->options, true);
    }

    state->interpreter = TfLiteInterpreterCreate(state->model, state->options);
    if (state->interpreter == nullptr ||
        TfLiteInterpreterAllocateTensors(state->interpreter) != kTfLiteOk) {
        void* raw = state;
        destroyLiteRt(raw);
        return false;
    }

    // Update effective input size from tensor shape if available ([1,3,H,W] or [1,H,W,3]).
    const TfLiteTensor* input = TfLiteInterpreterGetInputTensor(state->interpreter, 0);
    if (input != nullptr && TfLiteTensorNumDims(input) == 4) {
        const int32_t d1 = TfLiteTensorDim(input, 1);
        const int32_t d2 = TfLiteTensorDim(input, 2);
        const int32_t d3 = TfLiteTensorDim(input, 3);
        if (d1 == 3 && d2 > 0 && d3 > 0) {
            inputSize_ = static_cast<uint32_t>(d2);
        } else if (d3 == 3 && d1 > 0 && d2 > 0) {
            inputSize_ = static_cast<uint32_t>(d1);
        }
    }

    nativeHandle_ = state;
    return true;
#else
    return false;
#endif
}

void InferenceEngine::unload() noexcept {
#ifdef HISN_HAS_LITERT
    destroyLiteRt(nativeHandle_);
#endif
    loaded_ = false;
    activeBackend_ = InferenceBackend::None;
}

size_t InferenceEngine::infer(std::span<const float> inputRgb,
                              std::span<BoundingBox> outCandidates) noexcept {
    if (!loaded_) {
        return 0;
    }
#ifdef HISN_HAS_LITERT
    auto* state = static_cast<LiteRtState*>(nativeHandle_);
    TfLiteTensor* input = TfLiteInterpreterGetInputTensor(state->interpreter, 0);
    if (input == nullptr) {
        return 0;
    }
    const std::size_t expectedBytes = TfLiteTensorByteSize(input);
    const std::size_t providedBytes = inputRgb.size() * sizeof(float);
    if (providedBytes < expectedBytes) {
        return 0;
    }

    if (TfLiteTensorCopyFromBuffer(input, inputRgb.data(), expectedBytes) != kTfLiteOk) {
        return 0;
    }
    if (TfLiteInterpreterInvoke(state->interpreter) != kTfLiteOk) {
        return 0;
    }

    const TfLiteTensor* output = TfLiteInterpreterGetOutputTensor(state->interpreter, 0);
    if (output == nullptr || TfLiteTensorType(output) != kTfLiteFloat32) {
        return 0;
    }

    const std::size_t outCount = TfLiteTensorByteSize(output) / sizeof(float);
    const auto* outPtr = static_cast<const float*>(TfLiteTensorData(output));
    if (outPtr == nullptr) {
        return 0;
    }

    Yolo11Params params{};
    params.inputWidth = inputSize_;
    params.inputHeight = inputSize_;
    params.numClasses = 80;
    params.numAnchors = 8400;
    params.scoreThreshold = 0.25f;

    return decodeYolo11Output(std::span<const float>(outPtr, outCount), params, outCandidates);
#else
    (void)inputRgb;
    (void)outCandidates;
    return 0;
#endif
}

} // namespace hisn
