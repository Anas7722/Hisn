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
#include <cstring>
#include <string>
#include <vector>

namespace {

float percentile(std::vector<float>& sorted, float p) {
    if (sorted.empty()) return 0.0f;
    const std::size_t idx = std::min(
        sorted.size() - 1,
        static_cast<std::size_t>(std::floor(p * static_cast<float>(sorted.size() - 1))));
    return sorted[idx];
}

long readVmRssKb() {
    FILE* f = std::fopen("/proc/self/status", "r");
    if (!f) return -1;
    char line[256];
    long rss = -1;
    while (std::fgets(line, sizeof(line), f)) {
        if (std::strncmp(line, "VmRSS:", 6) == 0) {
            std::sscanf(line + 6, "%ld", &rss);
            break;
        }
    }
    std::fclose(f);
    return rss;
}

} // namespace

int main(int argc, char** argv) {
    // Usage:
    //   hisn_bench [iterations]
    //   hisn_bench [iterations] [modelPath] [auto|gpu|cpu] [soakSeconds]
    const int iterations = (argc > 1) ? std::max(1, std::atoi(argv[1])) : 100;
    const std::string modelPath = (argc > 2) ? argv[2] : "";
    const std::string forcedBackend = (argc > 3) ? argv[3] : "auto";
    const int soakSeconds = (argc > 4) ? std::max(0, std::atoi(argv[4])) : 0;

    hisn::EngineConfig config{};
    config.inputSize = modelPath.empty() ? 320u : 640u;
    hisn::HisnEngine engine(config);

    hisn::FallbackPolicy policy{};
    if (forcedBackend == "cpu") {
        policy.allowNpuQnn = false;
        policy.allowNpuNeuroPilot = false;
        policy.allowNpuNnapi = false;
        policy.allowGpuDelegate = false;
        policy.allowCpuXnnpack = true;
    } else if (forcedBackend == "gpu") {
        policy.allowNpuQnn = false;
        policy.allowNpuNeuroPilot = false;
        policy.allowNpuNnapi = false;
        policy.allowGpuDelegate = true;
        policy.allowCpuXnnpack = false;
    }

    const auto tLoad0 = std::chrono::steady_clock::now();
    const bool modelLoaded = engine.initialize(modelPath, policy);
    const auto tLoad1 = std::chrono::steady_clock::now();
    const float loadMs = std::chrono::duration<float, std::milli>(tLoad1 - tLoad0).count();

    std::printf("Hisn Phase 1 Benchmark\n");
    std::printf("  Active backend : %s\n", hisn::toString(engine.activeBackend()));
    std::printf("  LiteRT runtime : %s\n", hisn::InferenceEngine::hasLiteRtRuntime() ? "linked" : "not linked yet");
    std::printf("  Model loaded   : %s", modelLoaded ? "yes" : "no");
    if (modelLoaded) {
        std::printf(" (load=%.2f ms, path=%s)\n", loadMs, modelPath.c_str());
    } else if (!modelPath.empty()) {
        std::printf(" (failed to load %s)\n", modelPath.c_str());
    } else {
        std::printf(" (stub - waiting for INT8 .tflite)\n");
    }
    std::printf("  Vulkan ready   : %s\n", engine.isVulkanReady() ? "yes" : "no");

    std::vector<uint8_t> staticFrame(64 * 64, 128);
    std::vector<uint8_t> changedFrame(64 * 64, 220);
    std::vector<float> dummyRgb(static_cast<std::size_t>(config.inputSize) * config.inputSize * 3, 0.5f);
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

    // If a real model is loaded, run real warmup + latency measurement!
    if (modelLoaded) {
        // Upload input once before GPU-resident loop (mirrors zero-copy Vulkan -> LiteRT path).
        engine.processFrame(changedFrame, dummyRgb, outBoxes, timings);
        const std::span<const float> zeroCopyInput{};

        constexpr int kWarmup = 10;
        for (int i = 0; i < kWarmup; ++i) {
            const auto& frame = (i % 2 == 0) ? staticFrame : changedFrame;
            engine.processFrame(frame, zeroCopyInput, outBoxes, timings);
        }

        std::vector<float> inferMsSamples;
        std::vector<float> totalMsSamples;
        inferMsSamples.reserve(static_cast<std::size_t>(iterations));
        totalMsSamples.reserve(static_cast<std::size_t>(iterations));

        for (int i = 0; i < iterations; ++i) {
            // Alternate frames so Level 0 gate never skips the measured inference runs.
            const auto& frame = (i % 2 == 0) ? staticFrame : changedFrame;
            engine.processFrame(frame, zeroCopyInput, outBoxes, timings);
            inferMsSamples.push_back(timings.inferenceMs);
            totalMsSamples.push_back(timings.totalMs);
        }

        std::sort(inferMsSamples.begin(), inferMsSamples.end());
        std::sort(totalMsSamples.begin(), totalMsSamples.end());

        float sumInfer = 0.0f;
        for (float v : inferMsSamples) sumInfer += v;
        const float avgInfer = sumInfer / static_cast<float>(inferMsSamples.size());
        const float p50Infer = percentile(inferMsSamples, 0.50f);
        const float p90Infer = percentile(inferMsSamples, 0.90f);
        const float fps = avgInfer > 0.0f ? (1000.0f / avgInfer) : 0.0f;

        std::printf("\nReal LiteRT model benchmark (%d runs, %d warmup, %ux%u):\n",
                    iterations, kWarmup, config.inputSize, config.inputSize);
        std::printf("  Inference min  : %.3f ms\n", inferMsSamples.front());
        std::printf("  Inference p50  : %.3f ms\n", p50Infer);
        std::printf("  Inference p90  : %.3f ms\n", p90Infer);
        std::printf("  Inference avg  : %.3f ms (%.2f FPS)\n", avgInfer, fps);
        std::printf("  Inference max  : %.3f ms\n", inferMsSamples.back());
        std::printf("  Total p50      : %.3f ms (target < 12.000 ms)\n", percentile(totalMsSamples, 0.50f));
    }

    if (modelLoaded && soakSeconds > 0) {
        std::printf("\nSoak test (%d seconds continuous %s inference + decode + NMS):\n",
                    soakSeconds, hisn::toString(engine.activeBackend()));
        const long rssStartKb = readVmRssKb();
        const auto tSoakStart = std::chrono::steady_clock::now();
        auto tLastReport = tSoakStart;
        std::size_t frameCount = 0;
        std::vector<float> soakTotals;
        soakTotals.reserve(60000);

        while (true) {
            const auto& frame = (frameCount % 2 == 0) ? staticFrame : changedFrame;
            engine.processFrame(frame, std::span<const float>{}, outBoxes, timings);
            soakTotals.push_back(timings.totalMs);
            ++frameCount;

            const auto now = std::chrono::steady_clock::now();
            const double elapsedSec = std::chrono::duration<double>(now - tSoakStart).count();
            if (std::chrono::duration<double>(now - tLastReport).count() >= 60.0 ||
                elapsedSec >= static_cast<double>(soakSeconds)) {
                const long rssNowKb = readVmRssKb();
                std::printf("  [t=%.0fs] frames=%zu VmRSS=%ld KB (delta=%+ld KB) lastTotal=%.3f ms\n",
                            elapsedSec, frameCount, rssNowKb,
                            (rssNowKb >= 0 && rssStartKb >= 0) ? (rssNowKb - rssStartKb) : 0,
                            timings.totalMs);
                std::fflush(stdout);
                tLastReport = now;
            }
            if (elapsedSec >= static_cast<double>(soakSeconds)) {
                break;
            }
        }

        const long rssEndKb = readVmRssKb();
        std::sort(soakTotals.begin(), soakTotals.end());
        std::printf("  Soak summary: frames=%zu, p50=%.3f ms, p90=%.3f ms, RSS start=%ld KB, end=%ld KB, drift=%+ld KB\n",
                    frameCount,
                    percentile(soakTotals, 0.50f),
                    percentile(soakTotals, 0.90f),
                    rssStartKb,
                    rssEndKb,
                    (rssEndKb >= 0 && rssStartKb >= 0) ? (rssEndKb - rssStartKb) : 0);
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
    hisn::Yolo11Params badParams{};
    badParams.numClasses = 0xFFFFu;
    const bool yoloGuardOk = (hisn::decodeYolo11Output(fakeYolo, badParams, decoded) == 0);
    std::printf("  YOLO11n [1,84,8400]  : %s (decoded=%zu, x1=%.3f, x2=%.3f, guard=%s)\n",
                (yoloOk && yoloGuardOk) ? "PASS" : "FAIL", decCount,
                decCount > 0 ? decoded[0].x1 : 0.0f,
                decCount > 0 ? decoded[0].x2 : 0.0f,
                yoloGuardOk ? "PASS" : "FAIL");

    std::printf("\nCPU micro-timings (avg over %d iterations; NOT a real-device <12ms NPU benchmark):\n", iterations);
    std::printf("  Level 0 diff (CPU)   : %.4f ms\n", sumDiffMs / static_cast<float>(iterations));
    std::printf("  YOLO11n decode (CPU) : %.4f ms\n", avgDecMs);
    std::printf("  NMS (1024 boxes)     : %.4f ms\n", avgNmsMs);

    return (staticSkipped && changedPassed && kept > 0 && yoloOk && yoloGuardOk) ? 0 : 1;
}
