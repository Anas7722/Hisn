#include "hisn/engine.hpp"
#include "hisn/nms.hpp"

#include <algorithm>
#include <array>
#include <cassert>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>

int main(int argc, char** argv) {
    const int iterations = (argc > 1) ? std::max(1, std::atoi(argv[1])) : 100;

    hisn::EngineConfig config{};
    config.inputSize = 320;
    hisn::HisnEngine engine(config);

    const bool modelLoaded = engine.initialize("");
    std::printf("Hisn Phase 1 Benchmark\n");
    std::printf("  Active backend : %s\n", hisn::toString(engine.activeBackend()));
    std::printf("  LiteRT runtime : %s\n", hisn::InferenceEngine::hasLiteRtRuntime() ? "linked" : "not linked yet");
    std::printf("  Model loaded   : %s\n", modelLoaded ? "yes" : "no (stub - waiting for INT8 .tflite)");
    std::printf("  Vulkan ready   : %s\n", engine.isVulkanReady() ? "yes" : "no");

    std::vector<uint8_t> staticFrame(64 * 64, 128);
    std::vector<uint8_t> changedFrame(64 * 64, 220);
    std::vector<float> dummyRgb(config.inputSize * config.inputSize * 3, 0.5f);
    std::array<hisn::BoundingBox, 64> outBoxes{};
    hisn::FrameTimings timings{};

    // Prime first frame
    engine.processFrame(staticFrame, dummyRgb, outBoxes, timings);

    // Static frame must be skipped by Level 0 gate
    engine.processFrame(staticFrame, dummyRgb, outBoxes, timings);
    const bool staticSkipped = timings.skippedByGate;

    // Changed frame must pass Level 0 gate
    engine.processFrame(changedFrame, dummyRgb, outBoxes, timings);
    const bool changedPassed = !timings.skippedByGate;

    float sumDiffMs = 0.0f;
    for (int i = 0; i < iterations; ++i) {
        const auto& frame = (i % 2 == 0) ? staticFrame : changedFrame;
        engine.processFrame(frame, dummyRgb, outBoxes, timings);
        sumDiffMs += timings.level0DiffMs;
    }

    // Benchmark NMS with overlapping candidates
    std::vector<hisn::BoundingBox> candidates(1024);
    for (size_t i = 0; i < candidates.size(); ++i) {
        const float offset = static_cast<float>(i % 16) * 0.05f;
        candidates[i] = {
            .x1 = offset,
            .y1 = offset,
            .x2 = offset + 0.15f,
            .y2 = offset + 0.15f,
            .score = 0.50f + 0.45f * static_cast<float>(i) / static_cast<float>(candidates.size()),
            .classId = static_cast<hisn::ClassId>(i % 6)
        };
    }

    hisn::NonMaxSuppression nms(4096);
    const auto t0 = std::chrono::steady_clock::now();
    size_t kept = 0;
    for (int i = 0; i < iterations; ++i) {
        kept = nms.apply(candidates, 0.45f, 0.50f, outBoxes);
    }
    const auto t1 = std::chrono::steady_clock::now();
    const float avgNmsMs =
        std::chrono::duration<float, std::milli>(t1 - t0).count() / static_cast<float>(iterations);

    std::printf("\nFunctional checks:\n");
    std::printf("  Level 0 static skip  : %s\n", staticSkipped ? "PASS" : "FAIL");
    std::printf("  Level 0 change pass  : %s\n", changedPassed ? "PASS" : "FAIL");
    std::printf("  NMS kept boxes       : %zu\n", kept);

    std::printf("\nCPU micro-timings (avg over %d iterations; NOT a real-device <12ms NPU benchmark):\n", iterations);
    std::printf("  Level 0 diff (CPU)   : %.4f ms\n", sumDiffMs / static_cast<float>(iterations));
    std::printf("  NMS (1024 boxes)     : %.4f ms\n", avgNmsMs);

    return (staticSkipped && changedPassed && kept > 0) ? 0 : 1;
}
