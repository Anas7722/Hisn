#include "hisn/engine.hpp"
#include "hisn/nms.hpp"
#include "hisn/yolo11_decoder.hpp"

#include <algorithm>
#include <array>
#include <cassert>
#include <chrono>
#include <cmath>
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

    // Verify YOLO11n [1, 84, 8400] decoder (Arm/yolo11n-int8-litert-vivo-x300 contract)
    constexpr std::size_t kAnchors = 8400;
    constexpr std::size_t kClasses = 80;
    std::vector<float> fakeYolo((4 + kClasses) * kAnchors, 0.0f);
    // Anchor 10: pixel coords centered at (320, 320), size (160, 160) -> [240..400]/640 = [0.375, 0.625]
    fakeYolo[0 * kAnchors + 10] = 320.0f;
    fakeYolo[1 * kAnchors + 10] = 320.0f;
    fakeYolo[2 * kAnchors + 10] = 160.0f;
    fakeYolo[3 * kAnchors + 10] = 160.0f;
    fakeYolo[(4 + 0) * kAnchors + 10] = 0.91f;

    hisn::Yolo11Params yoloParams{};
    std::array<hisn::BoundingBox, 16> decoded{};
    const auto tDec0 = std::chrono::steady_clock::now();
    std::size_t decCount = 0;
    for (int i = 0; i < iterations; ++i) {
        decCount = hisn::decodeYolo11Output(fakeYolo, yoloParams, decoded);
    }
    const auto tDec1 = std::chrono::steady_clock::now();
    const float avgDecMs =
        std::chrono::duration<float, std::milli>(tDec1 - tDec0).count() / static_cast<float>(iterations);

    const bool yoloOk = (decCount == 1 &&
                         std::fabs(decoded[0].x1 - 0.375f) < 1e-4f &&
                         std::fabs(decoded[0].x2 - 0.625f) < 1e-4f &&
                         std::fabs(decoded[0].score - 0.91f) < 1e-4f);
    std::printf("  YOLO11n [1,84,8400]  : %s (decoded=%zu, x1=%.3f, x2=%.3f)\n",
                yoloOk ? "PASS" : "FAIL", decCount,
                decCount > 0 ? decoded[0].x1 : 0.0f,
                decCount > 0 ? decoded[0].x2 : 0.0f);

    std::printf("\nCPU micro-timings (avg over %d iterations; NOT a real-device <12ms NPU benchmark):\n", iterations);
    std::printf("  Level 0 diff (CPU)   : %.4f ms\n", sumDiffMs / static_cast<float>(iterations));
    std::printf("  YOLO11n decode (CPU) : %.4f ms\n", avgDecMs);
    std::printf("  NMS (1024 boxes)     : %.4f ms\n", avgNmsMs);

    return (staticSkipped && changedPassed && kept > 0 && yoloOk) ? 0 : 1;
}
