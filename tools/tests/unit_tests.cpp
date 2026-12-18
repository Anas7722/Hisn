#include "hisn/engine.hpp"
#include "hisn/image_hash_cache.hpp"
#include "hisn/nms.hpp"
#include "hisn/yolo11_decoder.hpp"

#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

namespace {

int gFailures = 0;

void expect(bool cond, const char* name) {
    if (cond) {
        std::printf("  [PASS] %s\n", name);
    } else {
        std::printf("  [FAIL] %s\n", name);
        ++gFailures;
    }
}

void testNeonScalarEquivalence() {
    constexpr std::size_t kAnchors = 8400;
    constexpr std::size_t kClasses = 80;
    std::vector<float> tensor((4 + kClasses) * kAnchors, 0.0f);

    // Populate diverse anchors: block boundaries, tail lanes, pixel coords, normalized coords,
    // exact threshold boundary, and competing classes on the same anchor.
    auto setAnchor = [&](std::size_t a, float cx, float cy, float w, float h, std::size_t cls, float score) {
        tensor[0 * kAnchors + a] = cx;
        tensor[1 * kAnchors + a] = cy;
        tensor[2 * kAnchors + a] = w;
        tensor[3 * kAnchors + a] = h;
        tensor[(4 + cls) * kAnchors + a] = score;
    };

    setAnchor(0, 320.0f, 320.0f, 160.0f, 160.0f, 0, 0.90f);
    setAnchor(3, 0.50f, 0.50f, 0.25f, 0.25f, 5, 0.25f); // exact threshold boundary
    setAnchor(127, 100.0f, 200.0f, 80.0f, 100.0f, 12, 0.61f); // end of block 0
    setAnchor(128, 500.0f, 150.0f, 120.0f, 100.0f, 3, 0.77f); // start of block 1
    setAnchor(500, 320.0f, 320.0f, 200.0f, 200.0f, 2, 0.55f);
    tensor[(4 + 7) * kAnchors + 500] = 0.88f; // higher competing class wins
    setAnchor(8399, 600.0f, 600.0f, 80.0f, 80.0f, 79, 0.42f); // final anchor
    // Below threshold must be ignored:
    setAnchor(999, 300.0f, 300.0f, 100.0f, 100.0f, 1, 0.249f);

    hisn::Yolo11Params params{};
    params.scoreThreshold = 0.25f;

    std::array<hisn::BoundingBox, 64> neonOut{};
    std::array<hisn::BoundingBox, 64> scalarOut{};

    const std::size_t nNeon = hisn::decodeYolo11Output(tensor, params, neonOut);
    const std::size_t nScalar = hisn::decodeYolo11OutputScalar(tensor, params, scalarOut);

    bool eq = (nNeon == nScalar && nNeon == 6);
    for (std::size_t i = 0; eq && i < nNeon; ++i) {
        eq = (std::fabs(neonOut[i].x1 - scalarOut[i].x1) < 1e-6f &&
              std::fabs(neonOut[i].y1 - scalarOut[i].y1) < 1e-6f &&
              std::fabs(neonOut[i].x2 - scalarOut[i].x2) < 1e-6f &&
              std::fabs(neonOut[i].y2 - scalarOut[i].y2) < 1e-6f &&
              std::fabs(neonOut[i].score - scalarOut[i].score) < 1e-6f &&
              neonOut[i].classId == scalarOut[i].classId);
    }
    expect(eq, "YOLO11n NEON vs Scalar exact equivalence (6 anchors, boundaries & ties)");

    // Guards
    hisn::Yolo11Params badClasses{};
    badClasses.numClasses = 0xFFFFu;
    expect(hisn::decodeYolo11Output(tensor, badClasses, neonOut) == 0,
           "YOLO11n rejects numClasses >= 0xFFFFu");
    expect(hisn::decodeYolo11Output(std::span<const float>{tensor.data(), 100}, params, neonOut) == 0,
           "YOLO11n rejects undersized output buffer");
}

void testNmsBehavior() {
    hisn::NonMaxSuppression nms(64);
    std::array<hisn::BoundingBox, 4> candidates{{
        {0.10f, 0.10f, 0.50f, 0.50f, 0.90f, hisn::ClassId::ExposedArea},
        {0.11f, 0.11f, 0.51f, 0.51f, 0.80f, hisn::ClassId::ExposedArea}, // overlaps same class -> suppressed
        {0.10f, 0.10f, 0.50f, 0.50f, 0.70f, hisn::ClassId::FemaleFace},  // different class -> kept
        {0.60f, 0.60f, 0.90f, 0.90f, 0.20f, hisn::ClassId::Nsfw},        // below threshold -> dropped
    }};
    std::array<hisn::BoundingBox, 8> out{};
    const std::size_t kept = nms.apply(candidates, 0.45f, 0.50f, out);
    expect(kept == 2 &&
               out[0].classId == hisn::ClassId::ExposedArea &&
               out[0].score == 0.90f &&
               out[1].classId == hisn::ClassId::FemaleFace,
           "NMS suppresses overlapping same-class, keeps distinct class, drops low score");

    std::array<hisn::BoundingBox, 1> capOne{};
    expect(nms.apply(candidates, 0.45f, 0.50f, capOne) == 1,
           "NMS respects output buffer capacity cap");
}

void testLevel0Gate() {
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    hisn::HisnEngine engine(cfg);

    std::vector<uint8_t> frameA(64 * 64, 100);
    std::vector<uint8_t> frameSmallDelta(64 * 64, 105); // delta=5 <= 10 -> skipped
    std::vector<uint8_t> frameBigDelta(64 * 64, 200);   // delta=100 > 10 -> processed
    std::array<hisn::BoundingBox, 16> out{};
    hisn::FrameTimings t{};

    engine.processFrame(frameA, {}, out, t);
    expect(!t.skippedByGate, "Level 0 processes initial frame");

    engine.processFrame(frameA, {}, out, t);
    expect(t.skippedByGate, "Level 0 skips identical static frame");

    engine.processFrame(frameSmallDelta, {}, out, t);
    expect(t.skippedByGate, "Level 0 skips sub-threshold delta frame");

    engine.processFrame(frameBigDelta, {}, out, t);
    expect(!t.skippedByGate, "Level 0 passes frame exceeding diff threshold");

    cfg.readingMode = true;
    engine.setConfig(cfg);
    engine.processFrame(frameA, {}, out, t);
    expect(t.skippedByGate, "Level 0 skips frame unconditionally in reading mode");
}

void testImageHashCache() {
    std::array<uint8_t, 9 * 8> flat{};
    flat.fill(128);
    expect(hisn::computeDHash64(flat) == 0ULL, "dHash of constant image is 0");

    std::array<uint8_t, 9 * 8> undersized{};
    expect(hisn::computeDHash64(std::span<const uint8_t>{undersized.data(), 10}) == 0ULL,
           "dHash rejects undersized luma buffer");

    std::array<uint8_t, 9 * 8> decreasing{};
    for (std::size_t y = 0; y < 8; ++y) {
        for (std::size_t x = 0; x < 9; ++x) {
            decreasing[y * 9 + x] = static_cast<uint8_t>(255 - x * 20);
        }
    }
    const uint64_t decHash = hisn::computeDHash64(decreasing);
    expect(decHash == ~uint64_t{0}, "dHash of strictly decreasing rows sets all 64 bits");

    // RGBA sampling check (18x16 solid decreasing horizontal gradient).
    constexpr uint32_t kW = 18;
    constexpr uint32_t kH = 16;
    std::vector<uint8_t> rgba(kW * kH * 4, 255);
    for (uint32_t y = 0; y < kH; ++y) {
        for (uint32_t x = 0; x < kW; ++x) {
            const uint8_t v = static_cast<uint8_t>(255 - x * 10);
            const std::size_t idx = (y * kW + x) * 4;
            rgba[idx + 0] = v;
            rgba[idx + 1] = v;
            rgba[idx + 2] = v;
            rgba[idx + 3] = 255;
        }
    }
    expect(hisn::computeDHash64FromRgba(rgba, kW, kH, kW * 4) == decHash,
           "dHash from RGBA matches 9x8 decreasing luma hash");
    expect(hisn::computeDHash64FromRgba(rgba, kW, kH, 4) == 0ULL,
           "dHash from RGBA rejects invalid stride");

    expect(hisn::hammingDistance64(0b1010ULL, 0b0110ULL) == 2,
           "hammingDistance64 counts differing bits accurately");

    // Cache behavior: exact hit, near-duplicate hit, miss beyond threshold, LRU eviction.
    hisn::ImageHashCache cache(/*capacity=*/2, /*maxHammingDistance=*/4);
    const uint64_t h1 = 0x1111'1111'1111'1111ULL;
    const uint64_t h2 = 0xAAAA'AAAA'AAAA'AAAAULL;
    const uint64_t h3 = 0xFFFF'0000'FFFF'0000ULL;

    expect(!cache.lookup(h1).hit, "Cache initially misses");
    cache.insert(h1, true);
    const auto exactHit = cache.lookup(h1);
    expect(exactHit.hit && exactHit.safe && exactHit.hammingDistance == 0,
           "Cache returns exact hit verdict");

    const uint64_t h1Near = h1 ^ 0b111ULL; // Hamming distance 3 <= 4
    const auto nearHit = cache.lookup(h1Near);
    expect(nearHit.hit && nearHit.safe && nearHit.hammingDistance == 3,
           "Cache returns near-duplicate hit within Hamming threshold");

    const uint64_t h1Far = h1 ^ 0b111111ULL; // Hamming distance 6 > 4
    expect(!cache.lookup(h1Far).hit,
           "Cache misses hash beyond Hamming threshold");

    // Insert h2 (cache: [h1, h2]), touch h1 so h2 becomes LRU, insert h3 -> evicts h2.
    cache.insert(h2, false);
    expect(cache.lookup(h1).hit, "Touch h1 to promote to MRU");
    cache.insert(h3, false);
    expect(cache.lookup(h1).hit, "h1 stays after eviction of LRU entry");
    expect(!cache.lookup(h2).hit, "h2 (LRU) evicted when inserting h3");
    const auto h3Hit = cache.lookup(h3);
    expect(h3Hit.hit && !h3Hit.safe, "h3 present with unsafe verdict");

    const auto stats = cache.stats();
    expect(stats.size == 2 && stats.capacity == 2 && stats.hits == 5 && stats.misses == 3,
           "Cache stats track hits, misses, size, and capacity");

    cache.clear();
    const auto cleared = cache.stats();
    expect(cleared.size == 0 && cleared.hits == 0 && cleared.misses == 0,
           "Cache clear resets entries and counters");
}

void testEvaluateRgbaImage() {
    hisn::EngineConfig cfg{};
    cfg.inputSize = 320;
    hisn::HisnEngine engine(cfg);

    std::vector<uint8_t> rgba(18 * 16 * 4, 128);
    const auto noModel = engine.evaluateRgbaImage(rgba, 18, 16, 18 * 4);
    expect(noModel.status == hisn::ImageEvalStatus::UnverifiedBlur,
           "evaluateRgbaImage keeps image blurred when model is not loaded (Zero-Leak)");

    // Seed cache to verify fast cache-hit path on scroll back.
    const uint64_t hash = hisn::computeDHash64FromRgba(rgba, 18, 16, 18 * 4);
    engine.hashCache().insert(hash, true);
    const auto hitSafe = engine.evaluateRgbaImage(rgba, 18, 16, 18 * 4);
    expect(hitSafe.status == hisn::ImageEvalStatus::SafeCacheHit && hitSafe.hammingDistance == 0,
           "evaluateRgbaImage returns SafeCacheHit on cached safe hash");

    cfg.readingMode = true;
    engine.setConfig(cfg);
    const auto reading = engine.evaluateRgbaImage(rgba, 18, 16, 18 * 4);
    expect(reading.status == hisn::ImageEvalStatus::ReadingModeBlur,
           "evaluateRgbaImage returns ReadingModeBlur when reading mode is enabled");

    const auto bad = engine.evaluateRgbaImage(rgba, 0, 16, 0);
    expect(bad.status == hisn::ImageEvalStatus::UnverifiedBlur,
           "evaluateRgbaImage rejects zero dimensions");
}

} // namespace

int main() {
    std::printf("Hisn Unit Tests\n");
    testNeonScalarEquivalence();
    testNmsBehavior();
    testLevel0Gate();
    testImageHashCache();
    testEvaluateRgbaImage();
    std::printf("Result: %s (%d failure(s))\n", gFailures == 0 ? "PASS" : "FAIL", gFailures);
    return gFailures == 0 ? 0 : 1;
}
