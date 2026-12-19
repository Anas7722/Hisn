#pragma once

#include "hisn/types.hpp"

#include <cstddef>
#include <cstdint>
#include <span>

namespace hisn {

// Tensor contract for Arm/yolo11n-int8-litert-vivo-x300:
//   Input : [1, 3, 640, 640] (BCHW, RGB, float32 in [0, 1])
//   Output: [1, 84, 8400] (4 xywh center + 80 COCO class scores, no objectness)
struct Yolo11Params {
    uint32_t inputWidth = 640;
    uint32_t inputHeight = 640;
    std::size_t numClasses = 80;
    std::size_t numAnchors = 8400;
    float scoreThreshold = 0.25f;
    bool anchorFirst = false; // false: [1, 4+C, A], true: [1, A, 4+C]
};

// Maps a raw model class index into Hisn's ClassId taxonomy without modulo folding.
// - numClasses == 6: direct 1:1 mapping into ClassId [0..5].
// - numClasses == 80 (COCO-80): class 0 ("person") triggers blur; non-human classes ignored.
// Returns false when the raw class should be ignored.
bool mapRawClassToHisn(std::size_t rawClass, std::size_t numClasses, ClassId& outClass) noexcept;

// HaramBlur 5-class NSFW classifier delta rule:
// probs order: [Drawing, Hentai, Neutral, Porn, Sexy].
// Returns true (blur) when highest NSFW delta > highest SFW delta, or if probs is malformed.
bool evaluateNsfw5ClassProbs(std::span<const float> probs,
                             float strictness = 0.5f,
                             bool isVideo = false) noexcept;

// Decodes YOLO11 output ([4 + numClasses, numAnchors] or [numAnchors, 4 + numClasses])
// into normalized [0, 1] xyxy BoundingBox candidates without any heap allocation.
std::size_t decodeYolo11Output(std::span<const float> outputTensor,
                               const Yolo11Params& params,
                               std::span<BoundingBox> outCandidates) noexcept;

// Portable scalar reference decoder (for NEON vs Scalar equivalence testing).
std::size_t decodeYolo11OutputScalar(std::span<const float> outputTensor,
                                     const Yolo11Params& params,
                                     std::span<BoundingBox> outCandidates) noexcept;

} // namespace hisn
