#include "hisn/inference_engine.hpp"
#include "hisn/yolo11_decoder.hpp"

#include <array>
#include <cstring>
#include <limits>

#ifdef HISN_HAS_LITERT
#include "hisn/litert_c_api.h"
#include <cstdio>
#endif

namespace hisn {

namespace {

#ifdef HISN_HAS_LITERT
struct LiteRtState {
    LiteRtEnvironment env = nullptr;
    LiteRtModel model = nullptr;
    LiteRtCompiledModel compiledModel = nullptr;
    LiteRtTensorBuffer inputBuf = nullptr;
    LiteRtTensorBuffer outputBuf = nullptr;
    LiteRtRankedTensorType inputType{};
    LiteRtRankedTensorType outputType{};
    std::size_t inputBytes = 0;
    std::size_t outputBytes = 0;
    std::size_t numAnchors = 8400;
    std::size_t numClasses = 80;
    bool outputAnchorFirst = false;
};

std::size_t elementByteSize(int elemType) noexcept {
    if (elemType == HISN_LITERT_ELEM_FLOAT32) {
        return 4;
    }
    if (elemType == 2 || elemType == 3 || elemType == 4 || elemType == 9) {
        return 1; // int8 / uint8 / bool
    }
    return 4;
}

std::size_t tensorByteSize(const LiteRtRankedTensorType& t) noexcept {
    if (t.layout.rank == 0 || t.layout.rank > HISN_LITERT_MAX_RANK) {
        return 0;
    }
    std::size_t count = 1;
    const std::size_t maxSize = std::numeric_limits<std::size_t>::max();
    for (unsigned int i = 0; i < t.layout.rank; ++i) {
        const int32_t dim = t.layout.dimensions[i];
        if (dim <= 0) {
            return 0;
        }
        const auto udim = static_cast<std::size_t>(dim);
        if (count > maxSize / udim) {
            return 0; // overflow
        }
        count *= udim;
    }
    const std::size_t elemSize = elementByteSize(t.element_type);
    if (count > maxSize / elemSize) {
        return 0; // overflow
    }
    return count * elemSize;
}

void destroyLiteRt(void*& handle) noexcept {
    if (handle == nullptr) {
        return;
    }
    auto* state = static_cast<LiteRtState*>(handle);
    if (state->outputBuf != nullptr) {
        LiteRtDestroyTensorBuffer(state->outputBuf);
    }
    if (state->inputBuf != nullptr) {
        LiteRtDestroyTensorBuffer(state->inputBuf);
    }
    if (state->compiledModel != nullptr) {
        LiteRtDestroyCompiledModel(state->compiledModel);
    }
    if (state->model != nullptr) {
        LiteRtDestroyModel(state->model);
    }
    if (state->env != nullptr) {
        LiteRtDestroyEnvironment(state->env);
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
      inputLayout_(other.inputLayout_),
      loaded_(other.loaded_),
      nativeHandle_(other.nativeHandle_) {
    other.activeBackend_ = InferenceBackend::None;
    other.inputLayout_ = TensorLayout::Chw;
    other.loaded_ = false;
    other.nativeHandle_ = nullptr;
}

InferenceEngine& InferenceEngine::operator=(InferenceEngine&& other) noexcept {
    if (this != &other) {
        unload();
        activeBackend_ = other.activeBackend_;
        inputSize_ = other.inputSize_;
        inputLayout_ = other.inputLayout_;
        loaded_ = other.loaded_;
        nativeHandle_ = other.nativeHandle_;
        other.activeBackend_ = InferenceBackend::None;
        other.inputLayout_ = TensorLayout::Chw;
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
    (void)inputSize;
#ifdef HISN_HAS_LITERT
    // Built-in LiteRT 2.5.0 CompiledModel supports OpenCL GPU (via libLiteRtClGlAccelerator.so)
    // and XNNPACK/KleidiAI CPU. Vendor NPU plugins attach separately when present.
    int hwAccel = 0;
    if (backend == InferenceBackend::GpuDelegate) {
        hwAccel = HISN_LITERT_HW_GPU | HISN_LITERT_HW_CPU;
    } else if (backend == InferenceBackend::CpuXnnpack) {
        hwAccel = HISN_LITERT_HW_CPU;
    } else {
        return false;
    }

    auto* state = new LiteRtState();
    void* raw = state;

    if (LiteRtCreateEnvironment(0, nullptr, &state->env) != HISN_LITERT_STATUS_OK) {
        destroyLiteRt(raw);
        return false;
    }
    if (LiteRtCreateModelFromFile(state->env, modelPath.c_str(), &state->model) != HISN_LITERT_STATUS_OK) {
        destroyLiteRt(raw);
        return false;
    }

    LiteRtOptions opts = nullptr;
    if (LiteRtCreateOptions(&opts) != HISN_LITERT_STATUS_OK) {
        destroyLiteRt(raw);
        return false;
    }
    LiteRtSetOptionsHardwareAccelerators(opts, hwAccel);
    const LiteRtStatus cmSt = LiteRtCreateCompiledModel(state->env, state->model, opts, &state->compiledModel);
    LiteRtDestroyOptions(opts);
    if (cmSt != HISN_LITERT_STATUS_OK || state->compiledModel == nullptr) {
        destroyLiteRt(raw);
        return false;
    }

    LiteRtSignature sig = nullptr;
    LiteRtTensor inTensor = nullptr;
    LiteRtTensor outTensor = nullptr;
    if (LiteRtGetModelSignature(state->model, 0, &sig) != HISN_LITERT_STATUS_OK ||
        LiteRtGetSignatureInputTensorByIndex(sig, 0, &inTensor) != HISN_LITERT_STATUS_OK ||
        LiteRtGetSignatureOutputTensorByIndex(sig, 0, &outTensor) != HISN_LITERT_STATUS_OK ||
        LiteRtGetRankedTensorType(inTensor, &state->inputType) != HISN_LITERT_STATUS_OK ||
        LiteRtGetRankedTensorType(outTensor, &state->outputType) != HISN_LITERT_STATUS_OK) {
        destroyLiteRt(raw);
        return false;
    }

    state->inputBytes = tensorByteSize(state->inputType);
    state->outputBytes = tensorByteSize(state->outputType);
    if (state->inputBytes == 0 || state->outputBytes == 0) {
        destroyLiteRt(raw);
        return false;
    }

    if (state->inputType.layout.rank == 4) {
        const int32_t d1 = state->inputType.layout.dimensions[1];
        const int32_t d2 = state->inputType.layout.dimensions[2];
        const int32_t d3 = state->inputType.layout.dimensions[3];
        if (d1 == 3 && d2 > 0) {
            inputSize_ = static_cast<uint32_t>(d2);
            inputLayout_ = TensorLayout::Chw;
        } else if (d3 == 3 && d1 > 0) {
            inputSize_ = static_cast<uint32_t>(d1);
            inputLayout_ = TensorLayout::Nhwc;
        }
    }

    if (state->outputType.layout.rank == 3) {
        const int32_t d1 = state->outputType.layout.dimensions[1];
        const int32_t d2 = state->outputType.layout.dimensions[2];
        if (d1 > 4 && d2 > 0 && d1 <= d2) {
            // Channel-first [1, 4+C, A]
            state->outputAnchorFirst = false;
            state->numClasses = static_cast<std::size_t>(d1 - 4);
            state->numAnchors = static_cast<std::size_t>(d2);
        } else if (d2 > 4 && d1 > 0 && d2 < d1) {
            // Anchor-first [1, A, 4+C]
            state->outputAnchorFirst = true;
            state->numAnchors = static_cast<std::size_t>(d1);
            state->numClasses = static_cast<std::size_t>(d2 - 4);
        }
    }

    LiteRtTensorBufferRequirements inReq = nullptr;
    LiteRtTensorBufferRequirements outReq = nullptr;
    LiteRtGetCompiledModelInputBufferRequirements(state->compiledModel, 0, 0, &inReq);
    LiteRtGetCompiledModelOutputBufferRequirements(state->compiledModel, 0, 0, &outReq);

    LiteRtStatus inSt = (inReq != nullptr)
        ? LiteRtCreateManagedTensorBufferFromRequirements(state->env, &state->inputType, inReq, &state->inputBuf)
        : -1;
    if (inSt != HISN_LITERT_STATUS_OK) {
        inSt = LiteRtCreateManagedTensorBuffer(
            state->env, HISN_LITERT_TENSOR_BUF_HOST_MEMORY, &state->inputType, state->inputBytes, &state->inputBuf);
    }

    LiteRtStatus outSt = (outReq != nullptr)
        ? LiteRtCreateManagedTensorBufferFromRequirements(state->env, &state->outputType, outReq, &state->outputBuf)
        : -1;
    if (outSt != HISN_LITERT_STATUS_OK) {
        outSt = LiteRtCreateManagedTensorBuffer(
            state->env, HISN_LITERT_TENSOR_BUF_HOST_MEMORY, &state->outputType, state->outputBytes, &state->outputBuf);
    }

    if (inSt != HISN_LITERT_STATUS_OK || outSt != HISN_LITERT_STATUS_OK) {
        destroyLiteRt(raw);
        return false;
    }

    nativeHandle_ = state;
    return true;
#else
    (void)backend;
    (void)modelPath;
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

InferenceResult InferenceEngine::inferWithStatus(std::span<const float> inputRgb,
                                                  std::span<BoundingBox> outCandidates) noexcept {
    if (!loaded_) {
        return {0, InferenceStatus::NotLoaded};
    }
#ifdef HISN_HAS_LITERT
    auto* state = static_cast<LiteRtState*>(nativeHandle_);

    // Upload input only when caller provides a CPU float buffer.
    // Pass an empty span for the zero-copy GPU-resident buffer path.
    if (!inputRgb.empty()) {
        void* inPtr = nullptr;
        if (LiteRtLockTensorBuffer(state->inputBuf, &inPtr, HISN_LITERT_LOCK_WRITE) != HISN_LITERT_STATUS_OK ||
            inPtr == nullptr) {
            std::fprintf(stderr, "[Hisn] LiteRtLockTensorBuffer(WRITE) failed\n");
            return {0, InferenceStatus::Error};
        }
        if (state->inputType.element_type == HISN_LITERT_ELEM_FLOAT32) {
            const std::size_t copyBytes = std::min(state->inputBytes, inputRgb.size() * sizeof(float));
            std::memcpy(inPtr, inputRgb.data(), copyBytes);
        } else if (state->inputType.element_type == 9 /* INT8 */) {
            // Explicit INT8 [0..1] fallback (scale=1/255, zero_point=-128).
            constexpr int kDefaultZeroPoint = -128;
            const std::size_t count = std::min(state->inputBytes, inputRgb.size());
            auto* dst = static_cast<int8_t*>(inPtr);
            for (std::size_t i = 0; i < count; ++i) {
                const float clamped = inputRgb[i] < 0.0f ? 0.0f : (inputRgb[i] > 1.0f ? 1.0f : inputRgb[i]);
                const int q = static_cast<int>(clamped * 255.0f) + kDefaultZeroPoint;
                dst[i] = static_cast<int8_t>(q < -128 ? -128 : (q > 127 ? 127 : q));
            }
        } else if (state->inputType.element_type == 3 /* UINT8 */) {
            const std::size_t count = std::min(state->inputBytes, inputRgb.size());
            auto* dst = static_cast<uint8_t*>(inPtr);
            for (std::size_t i = 0; i < count; ++i) {
                const float clamped = inputRgb[i] < 0.0f ? 0.0f : (inputRgb[i] > 1.0f ? 1.0f : inputRgb[i]);
                dst[i] = static_cast<uint8_t>(clamped * 255.0f);
            }
        } else {
            std::fprintf(stderr, "[Hisn] Unsupported input tensor element_type=%d\n", state->inputType.element_type);
            LiteRtUnlockTensorBuffer(state->inputBuf);
            return {0, InferenceStatus::Error};
        }
        LiteRtUnlockTensorBuffer(state->inputBuf);
    }

    if (LiteRtRunCompiledModel(state->compiledModel, 0, 1, &state->inputBuf, 1, &state->outputBuf) !=
        HISN_LITERT_STATUS_OK) {
        return {0, InferenceStatus::Error};
    }

    if (state->outputType.element_type != HISN_LITERT_ELEM_FLOAT32) {
        std::fprintf(stderr, "[Hisn] Unsupported output tensor element_type=%d\n", state->outputType.element_type);
        return {0, InferenceStatus::UnsupportedOutput};
    }

    void* outPtr = nullptr;
    if (LiteRtLockTensorBuffer(state->outputBuf, &outPtr, HISN_LITERT_LOCK_READ) != HISN_LITERT_STATUS_OK ||
        outPtr == nullptr) {
        return {0, InferenceStatus::Error};
    }

    Yolo11Params params{};
    params.inputWidth = inputSize_;
    params.inputHeight = inputSize_;
    params.numClasses = state->numClasses;
    params.numAnchors = state->numAnchors;
    params.scoreThreshold = 0.25f;
    params.anchorFirst = state->outputAnchorFirst;

    const std::size_t floatCount = state->outputBytes / sizeof(float);
    const std::size_t decoded = decodeYolo11Output(
        std::span<const float>(static_cast<const float*>(outPtr), floatCount),
        params,
        outCandidates);

    LiteRtUnlockTensorBuffer(state->outputBuf);
    return {decoded, InferenceStatus::Ok};
#else
    (void)inputRgb;
    (void)outCandidates;
    return {0, InferenceStatus::Error};
#endif
}

size_t InferenceEngine::infer(std::span<const float> inputRgb,
                              std::span<BoundingBox> outCandidates) noexcept {
    const InferenceResult res = inferWithStatus(inputRgb, outCandidates);
    return res.status == InferenceStatus::Ok ? res.count : 0;
}

} // namespace hisn
