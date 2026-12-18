#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <chrono>
#include <limits>
#include <vector>

extern "C" {

typedef struct LiteRtEnvironmentT* LiteRtEnvironment;
typedef struct LiteRtModelT* LiteRtModel;
typedef struct LiteRtOptionsT* LiteRtOptions;
typedef struct LiteRtCompiledModelT* LiteRtCompiledModel;
typedef struct LiteRtTensorBufferT* LiteRtTensorBuffer;
typedef struct LiteRtTensorBufferRequirementsT* LiteRtTensorBufferRequirements;
typedef struct LiteRtSignatureT* LiteRtSignature;
typedef struct LiteRtEnvOption LiteRtEnvOption;

typedef int LiteRtStatus;
typedef int LiteRtHwAcceleratorSet;
typedef size_t LiteRtParamIndex;

constexpr LiteRtStatus kLiteRtStatusOk = 0;
constexpr int kLiteRtHwAcceleratorCpu = 1 << 0;
constexpr int kLiteRtHwAcceleratorGpu = 1 << 1;
constexpr int kLiteRtElementTypeFloat32 = 1;
constexpr int kLiteRtTensorBufferLockModeWrite = 1;

#define LITERT_TENSOR_MAX_RANK 8

typedef struct {
    unsigned int rank : 7;
    unsigned int has_strides : 1;
    int32_t dimensions[LITERT_TENSOR_MAX_RANK];
    uint32_t strides[LITERT_TENSOR_MAX_RANK];
} LiteRtLayout;

typedef struct {
    int element_type;
    LiteRtLayout layout;
} LiteRtRankedTensorType;

LiteRtStatus LiteRtCreateEnvironment(int num_options, const LiteRtEnvOption* options, LiteRtEnvironment* environment);
void LiteRtDestroyEnvironment(LiteRtEnvironment environment);

LiteRtStatus LiteRtCreateModelFromFile(LiteRtEnvironment environment, const char* filename, LiteRtModel* model);
void LiteRtDestroyModel(LiteRtModel model);

LiteRtStatus LiteRtCreateOptions(LiteRtOptions* options);
void LiteRtDestroyOptions(LiteRtOptions options);
LiteRtStatus LiteRtSetOptionsHardwareAccelerators(LiteRtOptions options, LiteRtHwAcceleratorSet hardware_accelerators);

typedef struct LiteRtTensorT* LiteRtTensor;

constexpr int kLiteRtTensorBufferTypeHostMemory = 1;

LiteRtStatus LiteRtGetModelSignature(LiteRtModel model, LiteRtParamIndex signature_index, LiteRtSignature* signature);
LiteRtStatus LiteRtGetNumSignatureOutputs(LiteRtSignature signature, LiteRtParamIndex* num_outputs);
LiteRtStatus LiteRtGetSignatureInputTensorByIndex(LiteRtSignature signature, LiteRtParamIndex input_idx, LiteRtTensor* tensor);
LiteRtStatus LiteRtGetSignatureOutputTensorByIndex(LiteRtSignature signature, LiteRtParamIndex output_idx, LiteRtTensor* tensor);
LiteRtStatus LiteRtGetRankedTensorType(LiteRtTensor tensor, LiteRtRankedTensorType* ranked_tensor_type);
LiteRtStatus LiteRtCreateManagedTensorBuffer(LiteRtEnvironment env, int buffer_type, const LiteRtRankedTensorType* tensor_type, size_t buffer_size, LiteRtTensorBuffer* buffer);

LiteRtStatus LiteRtCreateCompiledModel(LiteRtEnvironment environment, LiteRtModel model, LiteRtOptions compilation_options, LiteRtCompiledModel* compiled_model);
void LiteRtDestroyCompiledModel(LiteRtCompiledModel compiled_model);

LiteRtStatus LiteRtGetCompiledModelInputBufferRequirements(LiteRtCompiledModel compiled_model, LiteRtParamIndex signature_index, LiteRtParamIndex input_index, LiteRtTensorBufferRequirements* buffer_requirements);
LiteRtStatus LiteRtGetCompiledModelOutputBufferRequirements(LiteRtCompiledModel compiled_model, LiteRtParamIndex signature_index, LiteRtParamIndex output_index, LiteRtTensorBufferRequirements* buffer_requirements);

LiteRtStatus LiteRtCreateManagedTensorBufferFromRequirements(LiteRtEnvironment env, const LiteRtRankedTensorType* tensor_type, LiteRtTensorBufferRequirements requirements, LiteRtTensorBuffer* buffer);
void LiteRtDestroyTensorBuffer(LiteRtTensorBuffer buffer);

LiteRtStatus LiteRtLockTensorBuffer(LiteRtTensorBuffer tensor_buffer, void** host_mem_addr, int lock_mode);
LiteRtStatus LiteRtUnlockTensorBuffer(LiteRtTensorBuffer tensor_buffer);

LiteRtStatus LiteRtRunCompiledModel(LiteRtCompiledModel compiled_model, LiteRtParamIndex signature_index, size_t num_input_buffers, LiteRtTensorBuffer* input_buffers, size_t num_output_buffers, LiteRtTensorBuffer* output_buffers);
LiteRtStatus LiteRtGetCompiledModelLastInferenceDuration(LiteRtCompiledModel compiled_model, uint64_t* duration_us);

const char* LiteRtGetStatusString(LiteRtStatus status);

} // extern "C"

static float percentile(std::vector<float>& sorted, float p) {
    if (sorted.empty()) return 0.0f;
    const size_t idx = std::min(sorted.size() - 1, static_cast<size_t>(std::floor(p * static_cast<float>(sorted.size() - 1))));
    return sorted[idx];
}

static bool runBench(const char* label, int accel, const char* modelPath, int runs, int warmup) {
    std::printf("\n=== LiteRT 2.5.0 CompiledModel: %s ===\n", label);

    LiteRtEnvironment env = nullptr;
    LiteRtStatus st = LiteRtCreateEnvironment(0, nullptr, &env);
    if (st != kLiteRtStatusOk) {
        std::printf("  LiteRtCreateEnvironment failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        return false;
    }

    const auto tLoad0 = std::chrono::steady_clock::now();
    LiteRtModel model = nullptr;
    st = LiteRtCreateModelFromFile(env, modelPath, &model);
    if (st != kLiteRtStatusOk) {
        std::printf("  LiteRtCreateModelFromFile failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        LiteRtDestroyEnvironment(env);
        return false;
    }

    LiteRtOptions opts = nullptr;
    LiteRtCreateOptions(&opts);
    LiteRtSetOptionsHardwareAccelerators(opts, accel);

    LiteRtCompiledModel cm = nullptr;
    st = LiteRtCreateCompiledModel(env, model, opts, &cm);
    LiteRtDestroyOptions(opts);
    const auto tLoad1 = std::chrono::steady_clock::now();
    const float loadMs = std::chrono::duration<float, std::milli>(tLoad1 - tLoad0).count();

    if (st != kLiteRtStatusOk || cm == nullptr) {
        std::printf("  LiteRtCreateCompiledModel failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }
    std::printf("  Compile/load time : %.2f ms\n", loadMs);

    LiteRtTensorBufferRequirements inReq = nullptr;
    LiteRtTensorBufferRequirements outReq = nullptr;
    st = LiteRtGetCompiledModelInputBufferRequirements(cm, 0, 0, &inReq);
    if (st != kLiteRtStatusOk) {
        std::printf("  GetInputBufferRequirements failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }
    st = LiteRtGetCompiledModelOutputBufferRequirements(cm, 0, 0, &outReq);
    if (st != kLiteRtStatusOk) {
        std::printf("  GetOutputBufferRequirements failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }

    LiteRtSignature sig = nullptr;
    LiteRtTensor inTensor = nullptr;
    LiteRtRankedTensorType inType{};
    LiteRtParamIndex numOutputs = 0;
    if (LiteRtGetModelSignature(model, 0, &sig) != kLiteRtStatusOk || sig == nullptr ||
        LiteRtGetNumSignatureOutputs(sig, &numOutputs) != kLiteRtStatusOk || numOutputs == 0 ||
        LiteRtGetSignatureInputTensorByIndex(sig, 0, &inTensor) != kLiteRtStatusOk || inTensor == nullptr ||
        LiteRtGetRankedTensorType(inTensor, &inType) != kLiteRtStatusOk) {
        std::printf("  Failed to query model signature / input tensor type.\n");
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }

    auto printType = [](const char* name, const LiteRtRankedTensorType& t) {
        std::printf("  %s: elem=%d rank=%u [", name, t.element_type, t.layout.rank);
        for (unsigned int i = 0; i < t.layout.rank && i < LITERT_TENSOR_MAX_RANK; ++i) {
            std::printf("%s%d", i ? "," : "", t.layout.dimensions[i]);
        }
        std::printf("]\n");
    };
    printType("Input ", inType);

    auto elemBytes = [](int elem) -> size_t {
        if (elem == 1) return 4; // float32
        if (elem == 2 || elem == 3 || elem == 4 || elem == 9) return 1; // int8/uint8/bool
        return 4;
    };
    auto tensorBytes = [&](const LiteRtRankedTensorType& t) -> size_t {
        if (t.layout.rank == 0 || t.layout.rank > LITERT_TENSOR_MAX_RANK) return 0;
        size_t n = 1;
        const size_t maxSz = std::numeric_limits<size_t>::max();
        for (unsigned int i = 0; i < t.layout.rank; ++i) {
            const int32_t d = t.layout.dimensions[i];
            if (d <= 0) return 0;
            const auto ud = static_cast<size_t>(d);
            if (n > maxSz / ud) return 0;
            n *= ud;
        }
        const size_t eb = elemBytes(t.element_type);
        if (n > maxSz / eb) return 0;
        return n * eb;
    };

    const size_t inBytes = tensorBytes(inType);
    if (inBytes == 0) {
        std::printf("  Invalid or overflowing input tensor size.\n");
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }

    LiteRtTensorBuffer inBuf = nullptr;
    st = LiteRtCreateManagedTensorBufferFromRequirements(env, &inType, inReq, &inBuf);
    if (st != kLiteRtStatusOk) {
        st = LiteRtCreateManagedTensorBuffer(env, kLiteRtTensorBufferTypeHostMemory, &inType, inBytes, &inBuf);
    }
    if (st != kLiteRtStatusOk) {
        std::printf("  Create input TensorBuffer failed: %d (%s)\n", st, LiteRtGetStatusString(st));
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }

    std::vector<LiteRtTensorBuffer> outBufs(numOutputs, nullptr);
    for (LiteRtParamIndex oi = 0; oi < numOutputs; ++oi) {
        LiteRtTensor outTensor = nullptr;
        LiteRtRankedTensorType outType{};
        if (LiteRtGetSignatureOutputTensorByIndex(sig, oi, &outTensor) != kLiteRtStatusOk ||
            outTensor == nullptr ||
            LiteRtGetRankedTensorType(outTensor, &outType) != kLiteRtStatusOk) {
            std::printf("  Failed to query output tensor %zu type.\n", oi);
            for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
            LiteRtDestroyTensorBuffer(inBuf);
            LiteRtDestroyCompiledModel(cm);
            LiteRtDestroyModel(model);
            LiteRtDestroyEnvironment(env);
            return false;
        }
        printType("Output", outType);
        const size_t outBytes = tensorBytes(outType);
        if (outBytes == 0) {
            std::printf("  Invalid or overflowing output tensor %zu size.\n", oi);
            for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
            LiteRtDestroyTensorBuffer(inBuf);
            LiteRtDestroyCompiledModel(cm);
            LiteRtDestroyModel(model);
            LiteRtDestroyEnvironment(env);
            return false;
        }

        LiteRtTensorBufferRequirements req = nullptr;
        LiteRtGetCompiledModelOutputBufferRequirements(cm, 0, oi, &req);
        st = (req != nullptr)
            ? LiteRtCreateManagedTensorBufferFromRequirements(env, &outType, req, &outBufs[oi])
            : -1;
        if (st != kLiteRtStatusOk) {
            st = LiteRtCreateManagedTensorBuffer(env, kLiteRtTensorBufferTypeHostMemory, &outType, outBytes, &outBufs[oi]);
        }
        if (st != kLiteRtStatusOk) {
            std::printf("  Create output TensorBuffer %zu failed: %d (%s)\n", oi, st, LiteRtGetStatusString(st));
            for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
            LiteRtDestroyTensorBuffer(inBuf);
            LiteRtDestroyCompiledModel(cm);
            LiteRtDestroyModel(model);
            LiteRtDestroyEnvironment(env);
            return false;
        }
    }

    void* inPtr = nullptr;
    if (LiteRtLockTensorBuffer(inBuf, &inPtr, kLiteRtTensorBufferLockModeWrite) != kLiteRtStatusOk || inPtr == nullptr) {
        std::printf("  Failed to lock input TensorBuffer for initialization.\n");
        for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
        LiteRtDestroyTensorBuffer(inBuf);
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }
    if (inType.element_type == kLiteRtElementTypeFloat32) {
        auto* f = static_cast<float*>(inPtr);
        const size_t n = inBytes / sizeof(float);
        for (size_t i = 0; i < n; ++i) f[i] = 0.5f;
    } else {
        std::memset(inPtr, 0, inBytes);
    }
    if (LiteRtUnlockTensorBuffer(inBuf) != kLiteRtStatusOk) {
        std::printf("  Failed to unlock input TensorBuffer.\n");
        for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
        LiteRtDestroyTensorBuffer(inBuf);
        LiteRtDestroyCompiledModel(cm);
        LiteRtDestroyModel(model);
        LiteRtDestroyEnvironment(env);
        return false;
    }

    for (int i = 0; i < warmup; ++i) {
        st = LiteRtRunCompiledModel(cm, 0, 1, &inBuf, outBufs.size(), outBufs.data());
        if (st != kLiteRtStatusOk) {
            std::printf("  Warmup run %d failed: %d (%s)\n", i, st, LiteRtGetStatusString(st));
            break;
        }
    }

    if (st == kLiteRtStatusOk) {
        std::vector<float> samples;
        samples.reserve(static_cast<size_t>(runs));
        for (int i = 0; i < runs; ++i) {
            const auto t0 = std::chrono::steady_clock::now();
            st = LiteRtRunCompiledModel(cm, 0, 1, &inBuf, outBufs.size(), outBufs.data());
            const auto t1 = std::chrono::steady_clock::now();
            if (st != kLiteRtStatusOk) {
                std::printf("  Run %d failed: %d (%s)\n", i, st, LiteRtGetStatusString(st));
                break;
            }
            samples.push_back(std::chrono::duration<float, std::milli>(t1 - t0).count());
        }

        if (!samples.empty()) {
            std::sort(samples.begin(), samples.end());
            float sum = 0.0f;
            for (float v : samples) sum += v;
            const float avg = sum / static_cast<float>(samples.size());
            std::printf("  Runs              : %zu (warmup=%d, pure model invocation only)\n", samples.size(), warmup);
            std::printf("  Note              : excludes preprocess, output CPU readback, and blur\n");
            std::printf("  Inference min     : %.3f ms\n", samples.front());
            std::printf("  Inference p50     : %.3f ms\n", percentile(samples, 0.50f));
            std::printf("  Inference p90     : %.3f ms\n", percentile(samples, 0.90f));
            std::printf("  Inference avg     : %.3f ms (%.2f FPS)\n", avg, avg > 0.0f ? 1000.0f / avg : 0.0f);
            std::printf("  Inference max     : %.3f ms\n", samples.back());
        }
    }

    for (auto* b : outBufs) if (b) LiteRtDestroyTensorBuffer(b);
    LiteRtDestroyTensorBuffer(inBuf);
    LiteRtDestroyCompiledModel(cm);
    LiteRtDestroyModel(model);
    LiteRtDestroyEnvironment(env);
    return st == kLiteRtStatusOk;
}

int main(int argc, char** argv) {
    const char* modelPath = (argc > 1) ? argv[1] : "/data/local/tmp/hisn/yolo11n_android_litert_optimized.tflite";
    const int runs = (argc > 2) ? std::max(1, std::atoi(argv[2])) : 50;
    const int warmup = 10;

    runBench("GPU (OpenCL / Adreno 750) + CPU fallback", kLiteRtHwAcceleratorGpu | kLiteRtHwAcceleratorCpu, modelPath, runs, warmup);
    runBench("CPU (XNNPACK / KleidiAI)", kLiteRtHwAcceleratorCpu, modelPath, runs, warmup);
    return 0;
}
