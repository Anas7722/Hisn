# Changelog

All notable changes to **Hisn (حصن)** during the rebuild are documented in this file.

## [Unreleased] — Phase 1 (Rebuild): Speed Core

Tracking Issue: #37

### Added
- **PR #38:** Foundational reference documentation (`README.md`, `AGENTS.md`, `PRD.md`, `ARCHITECTURE.md`, `ROADMAP.md`, `PARITY.md`, `docs/adr/0001`–`0005`), `.gitignore`, `CHANGELOG.md`, and GitHub Actions CI.
- **PR #39:** Vulkan GLSL 450 compute shaders (`level0_diff_preprocess.comp`, `dual_kawase_down.comp`, `dual_kawase_up.comp`), compiled to optimized SPIR-V via NDK r27 `glslc`.
- **PR #40:** Zero-allocation C++20 engine core (`types.hpp`, `nms`, `inference_engine` fallback chain interface, `vulkan_pipeline` RAII wrapper, `engine`, `CMakeLists.txt`) and `tools/bench/bench_main.cpp` functional benchmark.
  - Verified CI (`hisn_bench`, 50 iterations): `Level 0 static skip: PASS`, `Level 0 change pass: PASS`, `NMS kept boxes: 48` (from 1024 overlapping candidates).
  - CPU micro-timing (host CI, NOT real-device `< 12ms` NPU latency): Level 0 diff `0.0028 ms` (Ubuntu), `0.0056 ms` (Windows).
- **PR 4 (`feat/phase1-android-jni-compose` / #41):** Android Gradle scaffold, thin `JNI` bridge (`hisn_jni.cpp` → `libhisn_engine.so`), and minimal `Kotlin + Jetpack Compose` diagnostic UI (`HisnNative.kt`, `MainActivity.kt`) with zero `Bitmap`/`Canvas` in the hot path.
- Scoped CI matrix to Android-focused build & verification (`ubuntu-latest` + Android NDK r27 `arm64-v8a`).
- **PR (`feat/phase1-yolo11n-litert-decoder` / #42):** Added zero-allocation YOLO11n `[1, 84, 8400]` decoder (`yolo11_decoder.hpp/.cpp`) matching `Arm/yolo11n-int8-litert-vivo-x300` (`[1, 3, 640, 640]` BCHW input), wired `LiteRT` C API (`TfLiteModel` / `TfLiteInterpreter`) under `#ifdef HISN_HAS_LITERT`, added `tools/bench/fetch_yolo11n_model.ps1` (downloads `.tflite` + SHA256 verification without committing weights to git), and added decoder unit test in `hisn_bench`.
  - Arm's published reference benchmark (`vivo-x300`, CPU `XNNPACK + KleidiAI`, 4 threads, `640×640`): `p50 = 22.297 ms`, `p90 = 27.886 ms`, `peak_memory = 64.88 MB`. (Confirms `< 12ms` target requires NPU/GPU or smaller input resolution.)
- **PR (`feat/phase1-vulkan-dispatch` / #43):** Completed RAII Vulkan compute descriptor set layouts, pipeline layouts, compute pipelines, pre-allocated command buffer & fence, push constants, and `dispatchLevel0()` / `dispatchKawasePass()` in `VulkanPipeline`.
- **PR (`feat/phase1-litert-real-benchmark`):** Added minimal ABI-matched `litert_c_api.h` for `com.google.ai.edge.litert:litert:2.5.0` (`libLiteRt.so`), enabled `NNAPI` & `XNNPACK` loading/invocation + tensor shape probing, and upgraded `hisn_bench` with real `min/p50/p90/avg/max` latency measurement.

### Measured On-Device Benchmark (Samsung Galaxy S24 Ultra — `SM-S928U1` / `SM8650` / Android 16 API 36)
Model: `Arm/yolo11n-int8-litert-vivo-x300` (`yolo11n_android_litert_optimized.tflite`, `640×640`, 50 runs, 10 warmup, `libLiteRt.so` 2.5.0):
- `Vulkan ready` : `yes`
- `Level 0 diff (64×64, CPU)` : `0.0018 ms` (target `< 0.5ms`) ✅
- `NMS (1024 boxes, CPU)` : `0.0454 ms` (target `< 1.0ms`) ✅
- `YOLO11n decode [1,84,8400]` : `0.94–1.01 ms`
- `CPU (XNNPACK, 4 threads)` : `p50 = 79.659 ms`, `p90 = 80.696 ms`, `avg = 78.975 ms` (`12.66 FPS`), load `126.92 ms`
- `NPU (NNAPI / AICore)` : `p50 = 80.843 ms`, `p90 = 88.069 ms`, `avg = 84.633 ms` (`11.82 FPS`), load `493.48 ms`
- **Status vs `< 12ms` target:** NOT YET MET on `640×640` with built-in `XNNPACK`/`NNAPI`. Next bottleneck to unlock `< 12ms`: bind **LiteRT GPU Delegate (`litert-gpu`)** or **Qualcomm QNN Delegate** (Hexagon NPU) and test `320×320` / `416×416` input resolution.

### Pending (Not Yet Verified — Requires Approval)
- Binding `litert-gpu` (OpenCL/Vulkan) or Qualcomm `QNN` Delegate to reach `< 12ms` on Snapdragon 8 Gen 3.
- Full Gradle APK build (requires CMake 3.22.1 installed in Android SDK and `JAVA_HOME` pointing to JDK 17/21 locally).
