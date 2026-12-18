#include "hisn/engine.hpp"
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

} // namespace

int main() {
    std::printf("Hisn Unit Tests\n");
    testNeonScalarEquivalence();
    testNmsBehavior();
    testLevel0Gate();
    std::printf("Result: %s (%d failure(s))\n", gFailures == 0 ? "PASS" : "FAIL", gFailures);
    return gFailures == 0 ? 0 : 1;
}
