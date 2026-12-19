#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

namespace hisn {

enum class ClassId : uint8_t {
    FemaleFace = 0,
    MaleFace = 1,
    HairHead = 2,
    ExposedArea = 3,
    Nsfw = 4,
    InappropriateArt = 5,
    Count = 6
};

enum class InferenceBackend : uint8_t {
    None = 0,
    NpuQnn = 1,
    NpuNeuroPilot = 2,
    NpuNnapi = 3,
    GpuDelegate = 4,
    CpuXnnpack = 5
};

inline const char* toString(InferenceBackend backend) noexcept {
    switch (backend) {
        case InferenceBackend::NpuQnn:        return "NPU (Qualcomm QNN)";
        case InferenceBackend::NpuNeuroPilot: return "NPU (MediaTek NeuroPilot)";
        case InferenceBackend::NpuNnapi:      return "NPU (NNAPI / AICore)";
        case InferenceBackend::GpuDelegate:   return "GPU (OpenCL / Vulkan)";
        case InferenceBackend::CpuXnnpack:    return "CPU (XNNPACK / NEON)";
        default:                              return "None (Unloaded)";
    }
}

struct BoundingBox {
    float x1 = 0.0f; // normalized [0, 1]
    float y1 = 0.0f;
    float x2 = 0.0f;
    float y2 = 0.0f;
    float score = 0.0f;
    ClassId classId = ClassId::ExposedArea;
};

struct FrameTimings {
    float level0DiffMs = 0.0f;
    float preprocessMs = 0.0f;
    float inferenceMs = 0.0f;
    float postprocessMs = 0.0f;
    float trackerMs = 0.0f;
    float blurMs = 0.0f;
    float totalMs = 0.0f;
    bool skippedByGate = false;
    bool detectorRan = false;
};

enum class ImageEvalStatus : int32_t {
    SafeMiss = 0,
    SafeCacheHit = 1,
    UnsafeMiss = 2,
    UnsafeCacheHit = 3,
    UnverifiedBlur = 4,
    ReadingModeBlur = 5,
};

struct ImageEvalResult {
    ImageEvalStatus status = ImageEvalStatus::UnverifiedBlur;
    float decisionMs = 0.0f;
    uint8_t hammingDistance = 64;
};

struct EngineConfig {
    uint32_t inputSize = 320;      // 320 or 416
    uint32_t diffThreshold = 12;   // [0..255] per-pixel luma delta
    float minChangedRatio = 0.01f; // skip inference if < 1% changed
    float scoreThreshold = 0.45f;
    float iouThreshold = 0.50f;
    uint32_t maxBoxes = 64;
    uint32_t detectInterval = 6;            // run detector every N frames (5-8 per ADR-0004)
    float trackerLowScoreThreshold = 0.20f; // ByteTrack stage 2 recovery threshold
    float trackerMatchIouThreshold = 0.30f; // ByteTrack minimum IoU for matching
    uint32_t trackerMaxMissed = 12;         // frames before expiring unmatched tracks
    bool readingMode = false;
    std::array<bool, static_cast<std::size_t>(ClassId::Count)> enabledClasses{
        true, true, true, true, true, true
    };
};

} // namespace hisn
