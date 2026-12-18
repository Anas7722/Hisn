#pragma once

#include "hisn/types.hpp"

#include <cstddef>
#include <span>
#include <vector>

namespace hisn {

// Pre-allocated, zero-allocation-per-frame Non-Maximum Suppression.
class NonMaxSuppression {
public:
    explicit NonMaxSuppression(size_t maxCandidates = 4096);

    // Filters raw candidates into `outBoxes` (up to `maxOut`) without allocating memory.
    // Returns number of boxes written to `outBoxes`.
    size_t apply(std::span<const BoundingBox> candidates,
                 float scoreThreshold,
                 float iouThreshold,
                 std::span<BoundingBox> outBoxes) noexcept;

private:
    static float computeIoU(const BoundingBox& a, const BoundingBox& b) noexcept;

    std::vector<uint32_t> indices_;
    std::vector<uint8_t> suppressed_;
};

} // namespace hisn
