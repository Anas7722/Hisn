#pragma once

#include <cstddef>
#include <cstdint>
#include <span>
#include <vector>

namespace hisn {

struct ImageHashVerdict {
    bool hit = false;
    bool safe = false;
    uint8_t hammingDistance = 64;
};

struct CacheStats {
    uint64_t hits = 0;
    uint64_t misses = 0;
    std::size_t size = 0;
    std::size_t capacity = 0;
};

// Computes a 64-bit perceptual difference hash (dHash) from a 9x8 grayscale thumbnail.
// Returns 0 if input size < 72.
uint64_t computeDHash64(std::span<const uint8_t> luma9x8) noexcept;

// Computes a 64-bit dHash by nearest-neighbor sampling an arbitrary RGBA8 buffer into 9x8 luma.
// Returns 0 on invalid dimensions or undersized buffer.
uint64_t computeDHash64FromRgba(std::span<const uint8_t> rgba,
                                uint32_t width,
                                uint32_t height,
                                uint32_t strideBytes) noexcept;

// Bit count of differences between two 64-bit hashes.
uint8_t hammingDistance64(uint64_t a, uint64_t b) noexcept;

// Fixed-capacity, zero-allocation-after-init LRU cache for 64-bit image dHashes.
// Matches exact hashes or near-duplicates within `maxHammingDistance`.
class ImageHashCache {
public:
    explicit ImageHashCache(std::size_t capacity = 512, uint8_t maxHammingDistance = 4);

    ImageHashCache(const ImageHashCache&) = delete;
    ImageHashCache& operator=(const ImageHashCache&) = delete;

    // Looks up `hash` (exact or within Hamming threshold).
    // Promotes matching entry to MRU and updates hit/miss counters.
    ImageHashVerdict lookup(uint64_t hash) noexcept;

    // Inserts or updates `hash` with `safe` verdict and promotes to MRU.
    void insert(uint64_t hash, bool safe) noexcept;

    void clear() noexcept;
    void resetStats() noexcept;

    CacheStats stats() const noexcept;
    std::size_t capacity() const noexcept { return capacity_; }
    uint8_t maxHammingDistance() const noexcept { return maxHammingDistance_; }

private:
    struct Entry {
        uint64_t hash = 0;
        uint64_t lastUsedTick = 0;
        bool safe = false;
        bool valid = false;
    };

    std::size_t capacity_;
    uint8_t maxHammingDistance_;
    uint64_t tick_ = 0;
    uint64_t hits_ = 0;
    uint64_t misses_ = 0;
    std::size_t count_ = 0;
    std::vector<Entry> entries_;
};

} // namespace hisn
