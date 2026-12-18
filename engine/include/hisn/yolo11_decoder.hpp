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
};

// Decodes channel-first YOLO11 output [4 + numClasses, numAnchors] into normalized
// [0, 1] xyxy BoundingBox candidates without any heap allocation.
std::size_t decodeYolo11Output(std::span<const float> outputTensor,
                               const Yolo11Params& params,
                               std::span<BoundingBox> outCandidates) noexcept;

// Portable scalar reference decoder (for NEON vs Scalar equivalence testing).
std::size_t decodeYolo11OutputScalar(std::span<const float> outputTensor,
                                     const Yolo11Params& params,
                                     std::span<BoundingBox> outCandidates) noexcept;

} // namespace hisn
