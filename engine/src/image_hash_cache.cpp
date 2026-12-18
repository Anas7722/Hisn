#include "hisn/image_hash_cache.hpp"

#include <bit>
#include <limits>

namespace hisn {

namespace {

constexpr uint32_t kDHashWidth = 9;
constexpr uint32_t kDHashHeight = 8;
constexpr std::size_t kDHashLumaSize = kDHashWidth * kDHashHeight;

} // namespace

uint64_t computeDHash64(std::span<const uint8_t> luma9x8) noexcept {
    if (luma9x8.size() < kDHashLumaSize) {
        return 0;
    }

    uint64_t hash = 0;
    uint32_t bitIndex = 0;
    for (uint32_t y = 0; y < kDHashHeight; ++y) {
        const std::size_t row = static_cast<std::size_t>(y) * kDHashWidth;
        for (uint32_t x = 0; x < kDHashWidth - 1; ++x) {
            if (luma9x8[row + x] > luma9x8[row + x + 1]) {
                hash |= (uint64_t{1} << bitIndex);
            }
            ++bitIndex;
        }
    }
    return hash;
}

uint64_t computeDHash64FromRgba(std::span<const uint8_t> rgba,
                                uint32_t width,
                                uint32_t height,
                                uint32_t strideBytes) noexcept {
    if (width == 0 || height == 0) {
        return 0;
    }
    const uint64_t minStride = static_cast<uint64_t>(width) * 4u;
    if (strideBytes < minStride) {
        return 0;
    }
    const uint64_t requiredBytes =
        static_cast<uint64_t>(height - 1u) * strideBytes + minStride;
    if (requiredBytes > rgba.size()) {
        return 0;
    }

    uint8_t luma[kDHashLumaSize]{};
    for (uint32_t y = 0; y < kDHashHeight; ++y) {
        const uint32_t sy = static_cast<uint32_t>(
            (static_cast<uint64_t>(y) * height) / kDHashHeight);
        const uint8_t* row = rgba.data() + static_cast<std::size_t>(sy) * strideBytes;
        for (uint32_t x = 0; x < kDHashWidth; ++x) {
            const uint32_t sx = static_cast<uint32_t>(
                (static_cast<uint64_t>(x) * width) / kDHashWidth);
            const uint8_t* px = row + static_cast<std::size_t>(sx) * 4u;
            // BT.601 integer approximation: (77*R + 150*G + 29*B) >> 8
            const uint32_t yVal =
                (77u * px[0] + 150u * px[1] + 29u * px[2]) >> 8;
            luma[y * kDHashWidth + x] = static_cast<uint8_t>(yVal);
        }
    }
    return computeDHash64(luma);
}

uint8_t hammingDistance64(uint64_t a, uint64_t b) noexcept {
    return static_cast<uint8_t>(std::popcount(a ^ b));
}

ImageHashCache::ImageHashCache(std::size_t capacity, uint8_t maxHammingDistance)
    : capacity_(capacity),
      maxHammingDistance_(maxHammingDistance),
      entries_(capacity) {}

ImageHashVerdict ImageHashCache::lookup(uint64_t hash) noexcept {
    if (capacity_ == 0) {
        ++misses_;
        return {};
    }

    std::size_t bestIdx = capacity_;
    uint8_t bestDist = 65;

    for (std::size_t i = 0; i < capacity_; ++i) {
        if (!entries_[i].valid) {
            continue;
        }
        const uint8_t dist = hammingDistance64(entries_[i].hash, hash);
        if (dist == 0) {
            entries_[i].lastUsedTick = ++tick_;
            ++hits_;
            return ImageHashVerdict{true, entries_[i].safe, 0};
        }
        if (dist <= maxHammingDistance_ && dist < bestDist) {
            bestDist = dist;
            bestIdx = i;
        }
    }

    if (bestIdx < capacity_) {
        entries_[bestIdx].lastUsedTick = ++tick_;
        ++hits_;
        return ImageHashVerdict{true, entries_[bestIdx].safe, bestDist};
    }

    ++misses_;
    return {};
}

void ImageHashCache::insert(uint64_t hash, bool safe) noexcept {
    if (capacity_ == 0) {
        return;
    }

    std::size_t targetIdx = capacity_;
    uint64_t oldestTick = std::numeric_limits<uint64_t>::max();
    std::size_t oldestIdx = 0;

    for (std::size_t i = 0; i < capacity_; ++i) {
        if (entries_[i].valid && entries_[i].hash == hash) {
            entries_[i].safe = safe;
            entries_[i].lastUsedTick = ++tick_;
            return;
        }
        if (!entries_[i].valid && targetIdx == capacity_) {
            targetIdx = i;
        }
        if (entries_[i].valid && entries_[i].lastUsedTick < oldestTick) {
            oldestTick = entries_[i].lastUsedTick;
            oldestIdx = i;
        }
    }

    if (targetIdx == capacity_) {
        targetIdx = oldestIdx;
    } else {
        ++count_;
    }

    entries_[targetIdx] = Entry{
        .hash = hash,
        .lastUsedTick = ++tick_,
        .safe = safe,
        .valid = true,
    };
}

void ImageHashCache::clear() noexcept {
    for (auto& e : entries_) {
        e = {};
    }
    tick_ = 0;
    count_ = 0;
    hits_ = 0;
    misses_ = 0;
}

void ImageHashCache::resetStats() noexcept {
    hits_ = 0;
    misses_ = 0;
}

CacheStats ImageHashCache::stats() const noexcept {
    return CacheStats{
        .hits = hits_,
        .misses = misses_,
        .size = count_,
        .capacity = capacity_,
    };
}

} // namespace hisn
