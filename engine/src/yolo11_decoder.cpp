#include "hisn/yolo11_decoder.hpp"

#include <algorithm>
#include <array>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define HISN_USE_NEON 1
#else
#define HISN_USE_NEON 0
#endif

namespace hisn {

namespace {

template <bool UseNeon>
std::size_t decodeYolo11Impl(std::span<const float> outputTensor,
                             const Yolo11Params& params,
                             std::span<BoundingBox> outCandidates) noexcept {
    if (outCandidates.empty() || params.numAnchors == 0 || params.numClasses == 0 ||
        params.numClasses >= 0xFFFFu || params.inputWidth == 0 || params.inputHeight == 0) {
        return 0;
    }

    const std::size_t numChannels = 4 + params.numClasses;
    const std::size_t expectedSize = numChannels * params.numAnchors;
    if (outputTensor.size() < expectedSize) {
        return 0;
    }

    const float* const base = outputTensor.data();
    const float invW = 1.0f / static_cast<float>(params.inputWidth);
    const float invH = 1.0f / static_cast<float>(params.inputHeight);
    const std::size_t anchors = params.numAnchors;
    const std::size_t classes = params.numClasses;
    const std::size_t maxOut = outCandidates.size();
    const float threshold = params.scoreThreshold;

    // Process anchors in small stack-allocated blocks to turn the [84, 8400]
    // channel-first layout into sequential L1-cache reads instead of 33 KB strided misses.
    constexpr std::size_t kBlock = 128;
    std::array<float, kBlock> bestScore{};
    std::array<uint16_t, kBlock> bestClass{};

    std::size_t written = 0;

    for (std::size_t a0 = 0; a0 < anchors && written < maxOut; a0 += kBlock) {
        const std::size_t count = std::min(kBlock, anchors - a0);

        bestScore.fill(threshold);
        bestClass.fill(0xFFFFu);

#if HISN_USE_NEON
        if constexpr (UseNeon) {
            const float32x4_t vThresh = vdupq_n_f32(threshold);
            for (std::size_t c = 0; c < classes; ++c) {
                const float* row = base + (4 + c) * anchors + a0;
                std::size_t k = 0;
                for (; k + 4 <= count; k += 4) {
                    const float32x4_t v = vld1q_f32(row + k);
                    if (vmaxvq_u32(vcgeq_f32(v, vThresh)) != 0u) {
                        const float s0 = vgetq_lane_f32(v, 0);
                        const float s1 = vgetq_lane_f32(v, 1);
                        const float s2 = vgetq_lane_f32(v, 2);
                        const float s3 = vgetq_lane_f32(v, 3);
                        if (s0 >= bestScore[k + 0]) { bestScore[k + 0] = s0; bestClass[k + 0] = static_cast<uint16_t>(c); }
                        if (s1 >= bestScore[k + 1]) { bestScore[k + 1] = s1; bestClass[k + 1] = static_cast<uint16_t>(c); }
                        if (s2 >= bestScore[k + 2]) { bestScore[k + 2] = s2; bestClass[k + 2] = static_cast<uint16_t>(c); }
                        if (s3 >= bestScore[k + 3]) { bestScore[k + 3] = s3; bestClass[k + 3] = static_cast<uint16_t>(c); }
                    }
                }
                for (; k < count; ++k) {
                    const float s = row[k];
                    if (s >= bestScore[k]) {
                        bestScore[k] = s;
                        bestClass[k] = static_cast<uint16_t>(c);
                    }
                }
            }
        } else {
            for (std::size_t c = 0; c < classes; ++c) {
                const float* row = base + (4 + c) * anchors + a0;
                for (std::size_t k = 0; k < count; ++k) {
                    const float s = row[k];
                    if (s >= bestScore[k]) {
                        bestScore[k] = s;
                        bestClass[k] = static_cast<uint16_t>(c);
                    }
                }
            }
        }
#else
        for (std::size_t c = 0; c < classes; ++c) {
            const float* row = base + (4 + c) * anchors + a0;
            for (std::size_t k = 0; k < count; ++k) {
                const float s = row[k];
                if (s >= bestScore[k]) {
                    bestScore[k] = s;
                    bestClass[k] = static_cast<uint16_t>(c);
                }
            }
        }
#endif

        const float* cxRow = base + 0 * anchors + a0;
        const float* cyRow = base + 1 * anchors + a0;
        const float* wRow  = base + 2 * anchors + a0;
        const float* hRow  = base + 3 * anchors + a0;

        for (std::size_t k = 0; k < count && written < maxOut; ++k) {
            if (bestClass[k] == 0xFFFFu) {
                continue;
            }
            const float cx = cxRow[k];
            const float cy = cyRow[k];
            const float w  = wRow[k];
            const float h  = hRow[k];

            const bool pixelCoords = (cx > 1.5f || cy > 1.5f || w > 1.5f || h > 1.5f);
            const float sx = pixelCoords ? invW : 1.0f;
            const float sy = pixelCoords ? invH : 1.0f;

            const float x1 = std::clamp((cx - 0.5f * w) * sx, 0.0f, 1.0f);
            const float y1 = std::clamp((cy - 0.5f * h) * sy, 0.0f, 1.0f);
            const float x2 = std::clamp((cx + 0.5f * w) * sx, 0.0f, 1.0f);
            const float y2 = std::clamp((cy + 0.5f * h) * sy, 0.0f, 1.0f);

            if (x2 <= x1 || y2 <= y1) {
                continue;
            }

            outCandidates[written++] = BoundingBox{
                .x1 = x1,
                .y1 = y1,
                .x2 = x2,
                .y2 = y2,
                .score = bestScore[k],
                .classId = static_cast<ClassId>(bestClass[k] % static_cast<std::size_t>(ClassId::Count))
            };
        }
    }

    return written;
}

} // namespace

std::size_t decodeYolo11Output(std::span<const float> outputTensor,
                               const Yolo11Params& params,
                               std::span<BoundingBox> outCandidates) noexcept {
    return decodeYolo11Impl<true>(outputTensor, params, outCandidates);
}

std::size_t decodeYolo11OutputScalar(std::span<const float> outputTensor,
                                     const Yolo11Params& params,
                                     std::span<BoundingBox> outCandidates) noexcept {
    return decodeYolo11Impl<false>(outputTensor, params, outCandidates);
}

} // namespace hisn
