#include "hisn/yolo11_decoder.hpp"

#include <algorithm>

namespace hisn {

std::size_t decodeYolo11Output(std::span<const float> outputTensor,
                               const Yolo11Params& params,
                               std::span<BoundingBox> outCandidates) noexcept {
    if (outCandidates.empty() || params.numAnchors == 0 || params.numClasses == 0 ||
        params.inputWidth == 0 || params.inputHeight == 0) {
        return 0;
    }

    const std::size_t numChannels = 4 + params.numClasses;
    const std::size_t expectedSize = numChannels * params.numAnchors;
    if (outputTensor.size() < expectedSize) {
        return 0;
    }

    const float invW = 1.0f / static_cast<float>(params.inputWidth);
    const float invH = 1.0f / static_cast<float>(params.inputHeight);
    const std::size_t anchors = params.numAnchors;
    const std::size_t maxOut = outCandidates.size();

    std::size_t written = 0;

    for (std::size_t a = 0; a < anchors && written < maxOut; ++a) {
        // Channel-first layout: channel c at offset c * numAnchors + a.
        float bestScore = params.scoreThreshold;
        std::size_t bestClass = 0;
        bool found = false;

        for (std::size_t c = 0; c < params.numClasses; ++c) {
            const float score = outputTensor[(4 + c) * anchors + a];
            if (score >= bestScore) {
                bestScore = score;
                bestClass = c;
                found = true;
            }
        }

        if (!found) {
            continue;
        }

        const float cx = outputTensor[0 * anchors + a];
        const float cy = outputTensor[1 * anchors + a];
        const float w  = outputTensor[2 * anchors + a];
        const float h  = outputTensor[3 * anchors + a];

        // Some exports emit pixel coords [0..640], others normalized [0..1].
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
            .score = bestScore,
            // Benchmarking model uses COCO classes; map modulo ClassId::Count until
            // Hisn's custom multi-task model replaces the Phase 1 benchmark model.
            .classId = static_cast<ClassId>(bestClass % static_cast<std::size_t>(ClassId::Count))
        };
    }

    return written;
}

} // namespace hisn
