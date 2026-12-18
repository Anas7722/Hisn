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
- **PR (`feat/phase1-vulkan-dispatch`):** Completed RAII Vulkan compute descriptor set layouts, pipeline layouts, compute pipelines, pre-allocated command buffer & fence, push constants, and `dispatchLevel0()` / `dispatchKawasePass()` in `VulkanPipeline`.

### Pending (Not Yet Verified — Requires Approval / Device)
- Real Android device `< 12ms` end-to-end latency benchmark (no physical device connected).
- Linking real `LiteRT` runtime (`HISN_HAS_LITERT`) and `INT8` `.tflite` model weights (e.g., `YOLOv11n`).
- Full Vulkan compute descriptor set & command buffer dispatch + Dual Kawase Blur surface overlay rendering.
- Full Gradle APK build (requires CMake 3.22.1 installed in Android SDK and `JAVA_HOME` pointing to JDK 17/21 locally).
