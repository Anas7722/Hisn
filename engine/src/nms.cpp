#include "hisn/nms.hpp"

#include <algorithm>

namespace hisn {

NonMaxSuppression::NonMaxSuppression(size_t maxCandidates) {
    indices_.reserve(maxCandidates);
    suppressed_.reserve(maxCandidates);
}

float NonMaxSuppression::computeIoU(const BoundingBox& a, const BoundingBox& b) noexcept {
    const float xx1 = std::max(a.x1, b.x1);
    const float yy1 = std::max(a.y1, b.y1);
    const float xx2 = std::min(a.x2, b.x2);
    const float yy2 = std::min(a.y2, b.y2);

    const float w = std::max(0.0f, xx2 - xx1);
    const float h = std::max(0.0f, yy2 - yy1);
    const float inter = w * h;
    if (inter <= 0.0f) {
        return 0.0f;
    }

    const float areaA = std::max(0.0f, a.x2 - a.x1) * std::max(0.0f, a.y2 - a.y1);
    const float areaB = std::max(0.0f, b.x2 - b.x1) * std::max(0.0f, b.y2 - b.y1);
    const float denom = areaA + areaB - inter;
    return denom > 0.0f ? (inter / denom) : 0.0f;
}

size_t NonMaxSuppression::apply(std::span<const BoundingBox> candidates,
                                float scoreThreshold,
                                float iouThreshold,
                                std::span<BoundingBox> outBoxes) noexcept {
    if (candidates.empty() || outBoxes.empty()) {
        return 0;
    }

    const size_t cap = std::min(candidates.size(), indices_.capacity());
    indices_.resize(0);

    for (size_t i = 0; i < cap; ++i) {
        if (candidates[i].score >= scoreThreshold) {
            indices_.push_back(static_cast<uint32_t>(i));
        }
    }

    std::sort(indices_.begin(), indices_.end(), [&](uint32_t a, uint32_t b) noexcept {
        return candidates[a].score > candidates[b].score;
    });

    suppressed_.assign(indices_.size(), 0);
    size_t outCount = 0;

    for (size_t i = 0; i < indices_.size() && outCount < outBoxes.size(); ++i) {
        if (suppressed_[i] != 0) {
            continue;
        }
        const BoundingBox& best = candidates[indices_[i]];
        outBoxes[outCount++] = best;

        for (size_t j = i + 1; j < indices_.size(); ++j) {
            if (suppressed_[j] != 0) {
                continue;
            }
            const BoundingBox& other = candidates[indices_[j]];
            if (best.classId == other.classId && computeIoU(best, other) > iouThreshold) {
                suppressed_[j] = 1;
            }
        }
    }

    return outCount;
}

} // namespace hisn
