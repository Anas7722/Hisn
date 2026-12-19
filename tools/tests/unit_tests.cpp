#include "hisn/engine.hpp"
#include "hisn/image_hash_cache.hpp"
#include "hisn/nms.hpp"
#include "hisn/tracker.hpp"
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
    constexpr std::size_t kClasses = 6; // Hisn 6-class taxonomy (direct 1:1 mapping)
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
    setAnchor(127, 100.0f, 200.0f, 80.0f, 100.0f, 4, 0.61f); // end of block 0
    setAnchor(128, 500.0f, 150.0f, 120.0f, 100.0f, 3, 0.77f); // start of block 1
    setAnchor(500, 320.0f, 320.0f, 200.0f, 200.0f, 2, 0.55f);
    tensor[(4 + 1) * kAnchors + 500] = 0.88f; // higher competing class wins
    setAnchor(8399, 600.0f, 600.0f, 80.0f, 80.0f, 5, 0.42f); // final anchor
    // Below threshold must be ignored:
    setAnchor(999, 300.0f, 300.0f, 100.0f, 100.0f, 1, 0.249f);

    hisn::Yolo11Params params{};
    params.numClasses = kClasses;
    params.numAnchors = kAnchors;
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

void testByteTrackerConstantVelocity() {
    hisn::TrackerConfig cfg{};
    cfg.detectInterval = 6;
    cfg.highScoreThreshold = 0.45f;
    cfg.lowScoreThreshold = 0.20f;
    cfg.matchIouThreshold = 0.20f;
    cfg.confirmHits = 1;
    cfg.maxMissed = 6;
    cfg.dt = 1.0f;
    hisn::ByteTracker tracker(cfg);

    std::array<hisn::BoundingBox, 8> out{};
    std::array<hisn::TrackedBox, 8> tracks{};

    // Move a 0.20 x 0.20 box rightward by +0.04 per frame across detector updates.
    for (int f = 0; f < 5; ++f) {
        const float x1 = 0.10f + 0.04f * static_cast<float>(f);
        const hisn::BoundingBox det{x1, 0.30f, x1 + 0.20f, 0.50f, 0.90f, hisn::ClassId::ExposedArea};
        const std::size_t n = tracker.update(std::span<const hisn::BoundingBox>{&det, 1}, out);
        expect(n == 1, f == 0 ? "ByteTracker spawns confirmed track on initial hit" : "ByteTracker keeps track on update");
    }

    const std::size_t tcBefore = tracker.getActiveTracks(tracks);
    const uint32_t initialId = tracks[0].trackId;
    const float prevCenterX = 0.5f * (out[0].x1 + out[0].x2);
    const uint64_t detRunsBefore = tracker.stats().detectorRuns;

    // Predict 2 intermediate frames with zero detector calls.
    const std::size_t p1 = tracker.predict(out);
    const float cx1 = 0.5f * (out[0].x1 + out[0].x2);
    const std::size_t p2 = tracker.predict(out);
    const float cx2 = 0.5f * (out[0].x1 + out[0].x2);

    const std::size_t tcAfter = tracker.getActiveTracks(tracks);
    expect(tcBefore == 1 && tcAfter == 1 && p1 == 1 && p2 == 1 && tracks[0].trackId == initialId,
           "ByteTracker predict preserves single track and stable trackId");
    expect(cx1 > prevCenterX && cx2 > cx1 && std::fabs((cx2 - cx1) - (cx1 - prevCenterX)) < 1e-4f,
           "ByteTracker Kalman constant-velocity predict advances center monotonically");
    expect(tracker.stats().detectorRuns == detRunsBefore && tracker.stats().trackedFrames == 2,
           "ByteTracker predict does not increment detectorRuns and increments trackedFrames");
}

void testByteTrackerTwoStageAssociation() {
    hisn::TrackerConfig cfg{};
    cfg.highScoreThreshold = 0.50f;
    cfg.lowScoreThreshold = 0.20f;
    cfg.matchIouThreshold = 0.30f;
    cfg.confirmHits = 1;
    cfg.maxMissed = 3;
    cfg.scoreSmoothingAlpha = 0.50f;
    hisn::ByteTracker tracker(cfg);

    std::array<hisn::BoundingBox, 8> out{};
    std::array<hisn::TrackedBox, 8> tracks{};

    // Stage 1: high-score detection creates track.
    const hisn::BoundingBox highDet{0.20f, 0.20f, 0.50f, 0.50f, 0.90f, hisn::ClassId::FemaleFace};
    tracker.update(std::span<const hisn::BoundingBox>{&highDet, 1}, out);
    tracker.getActiveTracks(tracks);
    const uint32_t id = tracks[0].trackId;

    // Stage 2: low-score detection overlaps track -> must recover and preserve trackId & classId.
    const hisn::BoundingBox lowDet{0.21f, 0.21f, 0.51f, 0.51f, 0.28f, hisn::ClassId::FemaleFace};
    const std::size_t nRec = tracker.update(std::span<const hisn::BoundingBox>{&lowDet, 1}, out);
    tracker.getActiveTracks(tracks);
    expect(nRec == 1 && tracks[0].trackId == id && tracks[0].missed == 0 &&
               tracks[0].box.classId == hisn::ClassId::FemaleFace,
           "ByteTracker stage 2 recovers track via low-score detection with stable trackId");
    expect(tracks[0].box.score < 0.90f && tracks[0].box.score > 0.28f,
           "ByteTracker smooths confidence with EMA");

    // Unmatched low-score detection alone must NOT spawn a new track.
    const hisn::BoundingBox farLowDet{0.70f, 0.70f, 0.90f, 0.90f, 0.25f, hisn::ClassId::ExposedArea};
    tracker.update(std::span<const hisn::BoundingBox>{&farLowDet, 1}, out);
    expect(tracker.activeTrackCount() == 1,
           "ByteTracker ignores unmatched low-score detection (no spurious new track)");
}

void testByteTrackerOcclusionAndReset() {
    hisn::TrackerConfig cfg{};
    cfg.highScoreThreshold = 0.50f;
    cfg.lowScoreThreshold = 0.20f;
    cfg.matchIouThreshold = 0.30f;
    cfg.confirmHits = 1;
    cfg.maxMissed = 2;
    hisn::ByteTracker tracker(cfg);

    std::array<hisn::BoundingBox, 8> out{};
    const hisn::BoundingBox det{0.30f, 0.30f, 0.60f, 0.60f, 0.85f, hisn::ClassId::Nsfw};
    tracker.update(std::span<const hisn::BoundingBox>{&det, 1}, out);
    expect(tracker.activeTrackCount() == 1, "Occlusion test starts with 1 active track");

    // Misses 1 and 2 keep the track alive (within maxMissed = 2).
    const std::size_t m1 = tracker.update({}, out);
    const std::size_t m2 = tracker.update({}, out);
    expect(m1 == 1 && m2 == 1 && tracker.activeTrackCount() == 1,
           "ByteTracker tolerates transient occlusion up to maxMissed");

    // Miss 3 exceeds maxMissed -> track expires.
    const std::size_t m3 = tracker.update({}, out);
    expect(m3 == 0 && tracker.activeTrackCount() == 0,
           "ByteTracker expires track after maxMissed consecutive misses");

    // Spawn again, then verify scene-cut reset() clears immediately.
    tracker.update(std::span<const hisn::BoundingBox>{&det, 1}, out);
    expect(tracker.activeTrackCount() == 1, "Track re-created before scene-cut reset");
    tracker.reset();
    expect(tracker.activeTrackCount() == 0 && tracker.shouldRunDetector(),
           "ByteTracker reset() clears all tracks immediately and triggers detector on next frame");
}

void testEngineCadenceAndLevel0Gate() {
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    cfg.detectInterval = 6;
    hisn::HisnEngine engine(cfg);

    std::vector<uint8_t> frameA(64 * 64, 50);
    std::vector<uint8_t> frameB(64 * 64, 200);
    std::array<hisn::BoundingBox, 16> out{};
    hisn::FrameTimings t{};

    // Feed 12 alternating dynamic frames: expect detector on frames 0 and 6 (2 runs), 10 predicted frames.
    for (int f = 0; f < 12; ++f) {
        const auto& luma = (f % 2 == 0) ? frameA : frameB;
        engine.processFrame(luma, {}, out, t);
        expect(!t.skippedByGate, f == 0 ? "Cadence frame 0 passes Level 0" : "Cadence dynamic frame passes Level 0");
    }
    expect(engine.detectorRuns() == 2 && engine.trackedFrames() == 10,
           "HisnEngine runs detector every 6 frames (2 detectorRuns, 10 trackedFrames over 12 frames)");

    // Static frames must return 0 additional detector runs.
    engine.tracker().resetStats();
    engine.processFrame(frameB, {}, out, t); // identical to frame 11
    engine.processFrame(frameB, {}, out, t);
    expect(t.skippedByGate && engine.detectorRuns() == 0 && engine.trackedFrames() == 0,
           "Level 0 static screen produces 0 detector runs and 0 tracked frames");

    // Reading mode must also return 0 detector runs.
    cfg.readingMode = true;
    engine.setConfig(cfg);
    engine.processFrame(frameA, {}, out, t);
    expect(t.skippedByGate && engine.detectorRuns() == 0,
           "Level 0 reading mode produces 0 detector runs");
}

void testOverlayFramePipelineAndPacking() {
    // 1. Packed 7-float serialization, skipping unconfirmed tracks, and capacity truncation.
    std::array<hisn::TrackedBox, 3> tracks{{
        {7u, {0.10f, 0.20f, 0.30f, 0.40f, 0.85f, hisn::ClassId::ExposedArea}, 3, 2, 0, true},
        {8u, {0.50f, 0.50f, 0.70f, 0.70f, 0.60f, hisn::ClassId::FemaleFace}, 1, 1, 0, false}, // unconfirmed -> skipped
        {9u, {0.20f, 0.10f, 0.40f, 0.30f, 0.92f, hisn::ClassId::Nsfw}, 5, 4, 0, true},
    }};
    std::array<float, 2 * hisn::HisnEngine::kPackedOverlayBoxFloats> fullPacked{};
    const std::size_t nFull = hisn::HisnEngine::packTrackedBoxes(tracks, fullPacked);
    expect(nFull == 2, "packTrackedBoxes skips unconfirmed tracks and writes 2 confirmed boxes");
    expect(std::fabs(fullPacked[0] - 0.10f) < 1e-6f &&
               std::fabs(fullPacked[1] - 0.20f) < 1e-6f &&
               std::fabs(fullPacked[2] - 0.30f) < 1e-6f &&
               std::fabs(fullPacked[3] - 0.40f) < 1e-6f &&
               std::fabs(fullPacked[4] - 0.85f) < 1e-6f &&
               std::fabs(fullPacked[5] - static_cast<float>(hisn::ClassId::ExposedArea)) < 1e-6f &&
               std::fabs(fullPacked[6] - 7.0f) < 1e-6f,
           "packTrackedBoxes serializes first box as [x1,y1,x2,y2,score,classId,trackId]");
    expect(std::fabs(fullPacked[13] - 9.0f) < 1e-6f,
           "packTrackedBoxes serializes second confirmed trackId accurately");

    // Truncation when outPacked holds only 1 box (7 floats).
    std::array<float, hisn::HisnEngine::kPackedOverlayBoxFloats> capOne{};
    expect(hisn::HisnEngine::packTrackedBoxes(tracks, capOne) == 1 &&
               std::fabs(capOne[6] - 7.0f) < 1e-6f,
           "packTrackedBoxes truncates safely when output buffer capacity is exceeded");

    // Undersized buffer (< 7 floats) writes 0 boxes.
    std::array<float, 6> tooSmall{};
    expect(hisn::HisnEngine::packTrackedBoxes(tracks, tooSmall) == 0,
           "packTrackedBoxes returns 0 when output buffer cannot fit 7 floats");

    // 2. processOverlayFrame: readingMode skip, static skip, and forceSceneCut reset.
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    hisn::HisnEngine engine(cfg);

    std::vector<uint8_t> frameA(64 * 64, 40);
    std::array<float, 8 * hisn::HisnEngine::kPackedOverlayBoxFloats> packed{};
    hisn::FrameTimings t{};

    const std::size_t readCount = engine.processOverlayFrame(frameA, {}, /*readingMode=*/true, /*forceSceneCut=*/false, packed, t);
    expect(readCount == 0 && t.skippedByGate && !t.detectorRan && engine.detectorRuns() == 0 && engine.level0Skipped() == 1,
           "processOverlayFrame reading mode skips with 0 detector runs and increments level0Skipped");

    // Dynamic initial frame passes Level 0, next identical static frame skips.
    engine.processOverlayFrame(frameA, {}, false, false, packed, t);
    expect(!t.skippedByGate, "processOverlayFrame passes initial non-reading-mode frame");
    const std::size_t staticCount = engine.processOverlayFrame(frameA, {}, false, false, packed, t);
    expect(staticCount == 0 && t.skippedByGate && engine.level0Skipped() == 2,
           "processOverlayFrame skips static frame and increments level0Skipped");

    // Seed a track and confirm forceSceneCut clears it immediately.
    const hisn::BoundingBox det{0.25f, 0.25f, 0.55f, 0.55f, 0.90f, hisn::ClassId::ExposedArea};
    std::array<hisn::BoundingBox, 4> tmpOut{};
    engine.tracker().update(std::span<const hisn::BoundingBox>{&det, 1}, tmpOut);
    expect(engine.activeTracks() == 1, "Overlay scene-cut test starts with 1 active track");
    engine.processOverlayFrame(frameA, {}, /*readingMode=*/true, /*forceSceneCut=*/true, packed, t);
    expect(engine.activeTracks() == 0,
           "processOverlayFrame forceSceneCut clears all active tracks immediately");
}

void testPreprocessLayoutsClassMapAndFailClosed() {
    // 1. NHWC vs CHW preprocessing layout correctness on a 2x2 RGBA image.
    const std::array<uint8_t, 2 * 2 * 4> rgba{{
        255,   0,   0, 255,   0, 255,   0, 255,
          0,   0, 255, 255, 128,  64,  32, 255
    }};
    std::array<float, 2 * 2 * 3> chw{};
    std::array<float, 2 * 2 * 3> nhwc{};
    hisn::HisnEngine::resizeRgbaToRgb(rgba, 2, 2, 2 * 4, 2, hisn::TensorLayout::Chw, chw);
    hisn::HisnEngine::resizeRgbaToRgb(rgba, 2, 2, 2 * 4, 2, hisn::TensorLayout::Nhwc, nhwc);

    // CHW: [R0,R1,R2,R3, G0,G1,G2,G3, B0,B1,B2,B3]
    expect(std::fabs(chw[0] - 1.0f) < 1e-5f &&
               std::fabs(chw[4 + 1] - 1.0f) < 1e-5f &&
               std::fabs(chw[8 + 2] - 1.0f) < 1e-5f,
           "resizeRgbaToRgb writes planar CHW layout correctly");
    // NHWC: [R0,G0,B0, R1,G1,B1, R2,G2,B2, R3,G3,B3]
    expect(std::fabs(nhwc[0] - 1.0f) < 1e-5f &&
               std::fabs(nhwc[3 + 1] - 1.0f) < 1e-5f &&
               std::fabs(nhwc[6 + 2] - 1.0f) < 1e-5f,
           "resizeRgbaToRgb writes interleaved NHWC layout correctly");

    // 2. COCO-80 mapping: person (0) detected; bicycle (1) and train (6) ignored (no modulo-6!).
    hisn::ClassId mapped{};
    expect(hisn::mapRawClassToHisn(0, 80, mapped) && mapped == hisn::ClassId::FemaleFace,
           "COCO-80 maps class 0 (person) to blur trigger");
    expect(!hisn::mapRawClassToHisn(1, 80, mapped) &&
               !hisn::mapRawClassToHisn(6, 80, mapped) &&
               !hisn::mapRawClassToHisn(79, 80, mapped),
           "COCO-80 ignores non-human classes (bicycle=1, train=6, toothbrush=79)");

    // 3. 6-class direct 1:1 mapping.
    bool directOk = true;
    for (std::size_t c = 0; c < 6; ++c) {
        directOk = directOk && hisn::mapRawClassToHisn(c, 6, mapped) &&
                   static_cast<std::size_t>(mapped) == c;
    }
    expect(directOk && !hisn::mapRawClassToHisn(6, 6, mapped),
           "6-class taxonomy maps 1:1 directly and rejects out-of-range class");

    // 4. Anchor-first [1, A, 4+C] YOLO11 decoder filters COCO non-human classes.
    constexpr std::size_t kAnchors = 4;
    constexpr std::size_t kClasses = 80;
    constexpr std::size_t kCh = 4 + kClasses;
    std::vector<float> anchorFirst(kAnchors * kCh, 0.0f);
    // Anchor 0: person (class 0)
    anchorFirst[0 * kCh + 0] = 0.5f;
    anchorFirst[0 * kCh + 1] = 0.5f;
    anchorFirst[0 * kCh + 2] = 0.4f;
    anchorFirst[0 * kCh + 3] = 0.4f;
    anchorFirst[0 * kCh + 4 + 0] = 0.85f;
    // Anchor 1: train (class 6) -> must be ignored!
    anchorFirst[1 * kCh + 0] = 0.5f;
    anchorFirst[1 * kCh + 1] = 0.5f;
    anchorFirst[1 * kCh + 2] = 0.4f;
    anchorFirst[1 * kCh + 3] = 0.4f;
    anchorFirst[1 * kCh + 4 + 6] = 0.95f;

    hisn::Yolo11Params afParams{};
    afParams.numClasses = kClasses;
    afParams.numAnchors = kAnchors;
    afParams.scoreThreshold = 0.25f;
    afParams.anchorFirst = true;
    std::array<hisn::BoundingBox, 8> afOut{};
    const std::size_t afCount = hisn::decodeYolo11Output(anchorFirst, afParams, afOut);
    expect(afCount == 1 && afOut[0].score > 0.8f,
           "Anchor-first COCO-80 decoder emits only person and drops train (class 6)");

    // 5. HaramBlur 5-class NSFW delta rule: [Drawing, Hentai, Neutral, Porn, Sexy]
    const std::array<float, 5> neutralProbs{0.05f, 0.01f, 0.90f, 0.02f, 0.02f};
    const std::array<float, 5> drawingProbs{0.85f, 0.05f, 0.08f, 0.01f, 0.01f};
    const std::array<float, 5> pornProbs{0.01f, 0.02f, 0.05f, 0.88f, 0.04f};
    const std::array<float, 5> sexyProbs{0.02f, 0.01f, 0.30f, 0.02f, 0.65f};
    const std::array<float, 5> hentaiProbs{0.10f, 0.82f, 0.05f, 0.02f, 0.01f};
    const std::array<float, 3> malformedProbs{0.1f, 0.2f, 0.7f};
    expect(!hisn::evaluateNsfw5ClassProbs(neutralProbs, 0.5f, false) &&
               !hisn::evaluateNsfw5ClassProbs(drawingProbs, 0.5f, false),
           "HaramBlur 5-class rule passes Neutral and Drawing");
    expect(hisn::evaluateNsfw5ClassProbs(pornProbs, 0.5f, false) &&
               hisn::evaluateNsfw5ClassProbs(sexyProbs, 0.5f, false) &&
               hisn::evaluateNsfw5ClassProbs(hentaiProbs, 0.5f, false),
           "HaramBlur 5-class rule blurs Porn, Sexy, and Hentai");
    expect(hisn::evaluateNsfw5ClassProbs(malformedProbs, 0.5f, false),
           "HaramBlur 5-class rule fails closed on malformed vector");

    // 6. Fail-closed cache check: unready/errored inference never poisons hashCache_ as safe.
    hisn::HisnEngine engine{};
    const auto eval = engine.evaluateRgbaImage(rgba, 2, 2, 2 * 4);
    expect(eval.status == hisn::ImageEvalStatus::UnverifiedBlur && engine.hashCache().stats().size == 0,
           "evaluateRgbaImage fails closed without poisoning hashCache_ as safe");
}

void testProcessOverlayRgbaBuffer() {
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    cfg.detectInterval = 6;
    hisn::HisnEngine engine(cfg);

    constexpr uint32_t kW = 64;
    constexpr uint32_t kH = 64;
    constexpr uint32_t kStride = kW * 4;
    std::vector<uint8_t> rgbaDark(kH * kStride, 40);
    // Change ~20% of pixels (> minChangedRatio 0.05, < auto scene-cut 0.35) to simulate scroll/motion.
    std::vector<uint8_t> rgbaMotion = rgbaDark;
    for (uint32_t y = 0; y < 13; ++y) {
        for (uint32_t x = 0; x < kW; ++x) {
            const std::size_t idx = y * kStride + x * 4;
            rgbaMotion[idx + 0] = 210;
            rgbaMotion[idx + 1] = 210;
            rgbaMotion[idx + 2] = 210;
        }
    }
    std::array<float, 8 * hisn::HisnEngine::kPackedOverlayBoxFloats> packed{};
    hisn::FrameTimings t{};

    // Reading mode -> 0 detector runs, increments level0Skipped.
    const std::size_t nRead = engine.processOverlayRgbaBuffer(
        rgbaDark, kW, kH, kStride, /*readingMode=*/true, /*forceSceneCut=*/false, packed, t);
    expect(nRead == 0 && t.skippedByGate && !t.detectorRan &&
               engine.detectorRuns() == 0 && engine.level0Skipped() == 1,
           "processOverlayRgbaBuffer skips unconditionally in reading mode (0 detector runs)");

    // Invalid stride guard -> never crashes, returns 0.
    const std::size_t nBad = engine.processOverlayRgbaBuffer(
        rgbaDark, kW, kH, /*strideBytes=*/4, false, false, packed, t);
    expect(nBad == 0 && t.skippedByGate,
           "processOverlayRgbaBuffer rejects invalid rowStride safely");

    // First dynamic frame passes Level 0, second identical frame is skipped by Level 0.
    engine.processOverlayRgbaBuffer(rgbaDark, kW, kH, kStride, false, false, packed, t);
    expect(!t.skippedByGate && engine.detectorRuns() == 1,
           "processOverlayRgbaBuffer runs detector cadence on initial dynamic frame");
    engine.processOverlayRgbaBuffer(rgbaDark, kW, kH, kStride, false, false, packed, t);
    expect(t.skippedByGate && engine.detectorRuns() == 1 && engine.level0Skipped() == 2,
           "processOverlayRgbaBuffer skips identical static RGBA frame via Level 0");

    // Dynamic motion frame (~20% diff) passes Level 0 on intermediate cadence frame (trackedFrames == 1).
    engine.processOverlayRgbaBuffer(rgbaMotion, kW, kH, kStride, false, false, packed, t);
    expect(!t.skippedByGate && !t.detectorRan && engine.trackedFrames() == 1,
           "processOverlayRgbaBuffer predicts intermediate dynamic frame with zero detector call");

    // Scene cut clears tracks and resets cadence so next frame runs detector immediately.
    const hisn::BoundingBox det{0.20f, 0.20f, 0.60f, 0.60f, 0.90f, hisn::ClassId::FemaleFace};
    std::array<hisn::BoundingBox, 4> tmpOut{};
    engine.tracker().update(std::span<const hisn::BoundingBox>{&det, 1}, tmpOut);
    expect(engine.activeTracks() == 1,
           "ByteTracker confirms high-score detection immediately on frame 1 (POSITIVE_THRESHOLD=1)");
    engine.processOverlayRgbaBuffer(rgbaDark, kW, kH, kStride, /*readingMode=*/true, /*forceSceneCut=*/true, packed, t);
    expect(engine.activeTracks() == 0 && engine.tracker().shouldRunDetector(),
           "processOverlayRgbaBuffer forceSceneCut resets active tracks and cadence");
}

void testComputeBoxMosaicColors() {
    // 16x16 RGBA image with 4 solid quadrants:
    // Top-left: Red (255,0,0), Top-right: Green (0,255,0)
    // Bottom-left: Blue (0,0,255), Bottom-right: White (255,255,255)
    constexpr uint32_t kW = 16;
    constexpr uint32_t kH = 16;
    constexpr uint32_t kStride = kW * 4;
    std::vector<uint8_t> rgba(kH * kStride, 255);
    for (uint32_t y = 0; y < kH; ++y) {
        for (uint32_t x = 0; x < kW; ++x) {
            const std::size_t idx = y * kStride + x * 4;
            if (y < 8 && x < 8) {
                rgba[idx + 0] = 255; rgba[idx + 1] = 0;   rgba[idx + 2] = 0;   rgba[idx + 3] = 255;
            } else if (y < 8 && x >= 8) {
                rgba[idx + 0] = 0;   rgba[idx + 1] = 255; rgba[idx + 2] = 0;   rgba[idx + 3] = 255;
            } else if (y >= 8 && x < 8) {
                rgba[idx + 0] = 0;   rgba[idx + 1] = 0;   rgba[idx + 2] = 255; rgba[idx + 3] = 255;
            } else {
                rgba[idx + 0] = 255; rgba[idx + 1] = 255; rgba[idx + 2] = 255; rgba[idx + 3] = 255;
            }
        }
    }

    const std::array<float, hisn::HisnEngine::kPackedOverlayBoxFloats> fullBox{
        0.0f, 0.0f, 1.0f, 1.0f, 0.90f, 0.0f, 1.0f
    };
    std::array<int32_t, hisn::HisnEngine::kMosaicCells> mosaic{};
    const std::size_t written = hisn::HisnEngine::computeBoxMosaicColors(
        rgba, kW, kH, kStride, fullBox.data(), 1, mosaic);
    expect(written == 1, "computeBoxMosaicColors writes 1 box (64 cells)");
    expect(mosaic[0 * 8 + 0] == static_cast<int32_t>(0xFFFF0000u) &&
               mosaic[0 * 8 + 7] == static_cast<int32_t>(0xFF00FF00u) &&
               mosaic[7 * 8 + 0] == static_cast<int32_t>(0xFF0000FFu) &&
               mosaic[7 * 8 + 7] == static_cast<int32_t>(0xFFFFFFFFu),
           "computeBoxMosaicColors produces exact 0xFFRRGGBB colors for all 4 quadrants");

    // Empty / invalid box fills fallback color safely without crashing.
    const std::array<float, hisn::HisnEngine::kPackedOverlayBoxFloats> emptyBox{
        0.5f, 0.5f, 0.5f, 0.5f, 0.90f, 0.0f, 2.0f
    };
    expect(hisn::HisnEngine::computeBoxMosaicColors(rgba, kW, kH, kStride, emptyBox.data(), 1, mosaic) == 1 &&
               mosaic[0] == static_cast<int32_t>(0xFF14181Eu),
           "computeBoxMosaicColors writes fallback ARGB for degenerate box");

    // Undersized output buffer returns 0 safely.
    std::array<int32_t, 63> tooSmall{};
    expect(hisn::HisnEngine::computeBoxMosaicColors(rgba, kW, kH, kStride, fullBox.data(), 1, tooSmall) == 0,
           "computeBoxMosaicColors returns 0 when output buffer cannot hold 64 cells");
}

void testOverlaySettleKeyframe() {
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    cfg.detectInterval = 6;
    hisn::HisnEngine engine(cfg);

    constexpr uint32_t kW = 64;
    constexpr uint32_t kH = 64;
    constexpr uint32_t kStride = kW * 4;
    std::vector<uint8_t> frameA(kH * kStride, 40);
    // Change ~20% of pixels (> minChangedRatio 0.05, < auto scene-cut 0.35) to simulate scroll/motion.
    std::vector<uint8_t> frameB = frameA;
    for (uint32_t y = 0; y < 13; ++y) {
        for (uint32_t x = 0; x < kW; ++x) {
            const std::size_t idx = y * kStride + x * 4;
            frameB[idx + 0] = 210;
            frameB[idx + 1] = 210;
            frameB[idx + 2] = 210;
        }
    }
    std::array<float, 8 * hisn::HisnEngine::kPackedOverlayBoxFloats> packed{};
    hisn::FrameTimings t{};

    // Frame 0: dynamic -> detector runs (detectorRuns=1, motionSeenSinceLastDetect_=false).
    engine.processOverlayRgbaBuffer(frameA, kW, kH, kStride, false, false, packed, t);
    // Frame 1: dynamic on non-detector cadence -> arms motionSeenSinceLastDetect_.
    engine.processOverlayRgbaBuffer(frameB, kW, kH, kStride, false, false, packed, t);
    expect(engine.detectorRuns() == 1 && !t.detectorRan && engine.settleDetections() == 0,
           "Settle test arms after motion on non-detector cadence frame");

    // Static frames 1 and 2 must still be skipped by Level 0.
    engine.processOverlayRgbaBuffer(frameB, kW, kH, kStride, false, false, packed, t);
    engine.processOverlayRgbaBuffer(frameB, kW, kH, kStride, false, false, packed, t);
    expect(t.skippedByGate && engine.detectorRuns() == 1 && engine.settleDetections() == 0,
           "Settle does not fire before kSettleStaticFrames static frames");

    // Static frame 3 (== kSettleStaticFrames) fires EXACTLY ONE settle detector evaluation.
    engine.processOverlayRgbaBuffer(frameB, kW, kH, kStride, false, false, packed, t);
    expect(!t.skippedByGate && t.detectorRan && engine.detectorRuns() == 2 && engine.settleDetections() == 1,
           "Settle fires exactly one forced detection after kSettleStaticFrames static frames");

    // Next 10 static frames must all skip with 0 additional detector runs.
    for (int i = 0; i < 10; ++i) {
        engine.processOverlayRgbaBuffer(frameB, kW, kH, kStride, false, false, packed, t);
        expect(t.skippedByGate && !t.detectorRan, "Post-settle static frame skipped by Level 0");
    }
    expect(engine.detectorRuns() == 2 && engine.settleDetections() == 1,
           "Post-settle static screen stays at 0 additional detector runs");

    // Reading mode must suppress settle completely.
    engine.processOverlayRgbaBuffer(frameA, kW, kH, kStride, false, false, packed, t); // dynamic motion
    engine.processOverlayRgbaBuffer(frameA, kW, kH, kStride, /*readingMode=*/true, false, packed, t);
    for (int i = 0; i < 4; ++i) {
        engine.processOverlayRgbaBuffer(frameA, kW, kH, kStride, /*readingMode=*/true, false, packed, t);
    }
    expect(engine.settleDetections() == 1,
           "Reading mode suppresses settle keyframe completely");
}

void testStaticPersistenceAutoSceneCutAndDegeneratePacking() {
    // 1. Degenerate box is skipped in packTrackedBoxes so mosaic indices stay 1:1 aligned.
    std::array<hisn::TrackedBox, 2> mixedTracks{{
        {1u, {0.71f, 0.04f, 0.95f, 0.04f, 0.80f, hisn::ClassId::FemaleFace}, 2, 1, 0, true}, // degenerate (y1==y2)
        {2u, {0.10f, 0.20f, 0.40f, 0.60f, 0.90f, hisn::ClassId::FemaleFace}, 3, 2, 0, true}, // valid
    }};
    std::array<float, 2 * hisn::HisnEngine::kPackedOverlayBoxFloats> packedMixed{};
    const std::size_t nPacked = hisn::HisnEngine::packTrackedBoxes(mixedTracks, packedMixed);
    expect(nPacked == 1 && std::fabs(packedMixed[6] - 2.0f) < 1e-6f,
           "packTrackedBoxes skips degenerate boxes (y1 == y2) to keep mosaic indices aligned");

    // 2. Static Level 0 skip preserves confirmed boxes AND cached mosaic ARGB with 0 detector runs.
    hisn::EngineConfig cfg{};
    cfg.diffThreshold = 10;
    cfg.minChangedRatio = 0.05f;
    cfg.detectInterval = 6;
    hisn::HisnEngine engine(cfg);

    constexpr uint32_t kW = 16;
    constexpr uint32_t kH = 16;
    constexpr uint32_t kStride = kW * 4;
    std::vector<uint8_t> redFrame(kH * kStride, 255);
    for (std::size_t i = 0; i < redFrame.size(); i += 4) {
        redFrame[i + 0] = 255; redFrame[i + 1] = 0; redFrame[i + 2] = 0; redFrame[i + 3] = 255;
    }
    std::vector<uint8_t> blueFrame(kH * kStride, 255);
    for (std::size_t i = 0; i < blueFrame.size(); i += 4) {
        blueFrame[i + 0] = 0; blueFrame[i + 1] = 0; blueFrame[i + 2] = 255; blueFrame[i + 3] = 255;
    }

    std::array<float, 4 * hisn::HisnEngine::kPackedOverlayBoxFloats> packed{};
    std::array<int32_t, 4 * hisn::HisnEngine::kMosaicCells> mosaic{};
    hisn::FrameTimings t{};

    // Frame 0: establish scene luma and seed a confirmed track.
    engine.processOverlayRgbaBufferWithMosaic(redFrame, kW, kH, kStride, false, false, packed, mosaic, t);
    const hisn::BoundingBox det{0.10f, 0.10f, 0.90f, 0.90f, 0.90f, hisn::ClassId::FemaleFace};
    std::array<hisn::BoundingBox, 4> tmpOut{};
    engine.tracker().update(std::span<const hisn::BoundingBox>{&det, 1}, tmpOut);
    const uint64_t detRunsBefore = engine.detectorRuns();

    // Frame 1 (static red): skipped by Level 0 (0 extra detector runs), keeps box & caches red mosaic.
    // Force a non-static check first to populate cache? Wait: frame 1 is static skip, so it computes once
    // because cachedOverlayMosaicCount_ == 0 != count (1).
    const std::size_t n1 = engine.processOverlayRgbaBufferWithMosaic(
        redFrame, kW, kH, kStride, false, false, packed, mosaic, t);
    expect(t.skippedByGate && n1 == 1 && engine.detectorRuns() == detRunsBefore &&
               mosaic[0] == static_cast<int32_t>(0xFFFF0000u),
           "Static Level 0 skip preserves confirmed box and live red mosaic with 0 extra detector runs");

    // Frame 2 (static red again): reuses cached red mosaic directly without wiping or detecting.
    mosaic.fill(0);
    const std::size_t n2 = engine.processOverlayRgbaBufferWithMosaic(
        redFrame, kW, kH, kStride, false, false, packed, mosaic, t);
    expect(t.skippedByGate && n2 == 1 && engine.detectorRuns() == detRunsBefore &&
               mosaic[0] == static_cast<int32_t>(0xFFFF0000u),
           "Repeated static Level 0 skip reuses cached ARGB mosaic without blank flicker");

    // 3. Large frame diff (>= kAutoSceneCutDiffRatio = 0.35) triggers auto scene-cut reset.
    const std::size_t nCut = engine.processOverlayRgbaBufferWithMosaic(
        blueFrame, kW, kH, kStride, false, false, packed, mosaic, t);
    expect(nCut == 0 && engine.activeTracks() == 0 && t.detectorRan,
           "Auto scene-cut on large frame diff (>=0.35) clears stale tracks immediately");
}

} // namespace

int main() {
    std::printf("Hisn Unit Tests\n");
    testNeonScalarEquivalence();
    testNmsBehavior();
    testLevel0Gate();
    testImageHashCache();
    testEvaluateRgbaImage();
    testByteTrackerConstantVelocity();
    testByteTrackerTwoStageAssociation();
    testByteTrackerOcclusionAndReset();
    testEngineCadenceAndLevel0Gate();
    testOverlayFramePipelineAndPacking();
    testPreprocessLayoutsClassMapAndFailClosed();
    testProcessOverlayRgbaBuffer();
    testComputeBoxMosaicColors();
    testOverlaySettleKeyframe();
    testStaticPersistenceAutoSceneCutAndDegeneratePacking();
    std::printf("Result: %s (%d failure(s))\n", gFailures == 0 ? "PASS" : "FAIL", gFailures);
    return gFailures == 0 ? 0 : 1;
}
