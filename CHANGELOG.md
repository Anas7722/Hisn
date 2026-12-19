# Changelog

All notable changes to **Hisn (حصن)** during the rebuild are documented in this file.

## [Unreleased] — Phase 3 (Rebuild): System-Wide Overlay & Offline ML Pipeline

Tracking Issue: #67

### Added
- **PR #68 (`feat/phase3-offline-ml-pipeline`):** Offline ML pipeline scaffold under `ml/` (Knowledge Distillation loss math, INT8 QAT config, Hard Negative Mining manifest + FPR calculator, model comparison CLI for `YOLOv11n` / `MobileNetV4-SSD` / `RT-DETR` nano). `15/15` Python `unittest` tests pass (local, Python 3.10.7).
- **PR #69 (`feat/phase3-bytetrack-kalman-tracker`):** Zero-allocation C++20 `ByteTracker` (constant-velocity Kalman, two-stage IoU association, `kMaxTracks = 64`, detector cadence `detectInterval = 6`, scene-cut `reset()`) wired into `HisnEngine`. `hisn_unit_tests: PASS (0 failures)` on Samsung Galaxy S24 Ultra (`R5CX10ZGK1F`), NDK r27 build with 0 warnings.
- **PR #70 (`feat/phase3-jni-overlay-frame-pipeline`):** Zero-copy `AHardwareBuffer` JNI frame pipeline (`processOverlayHardwareBuffer`), reading-mode / static-frame skip with 0 detector runs, packed 7-float final boxes (no raw tensors, no per-frame `NewFloatArray`). `hisn_unit_tests: PASS (0 failures)` on S24 Ultra.
- **PR #71 (`feat/phase3-mediaprojection-overlay-service`):** `MediaProjection` ForegroundService, `ImageReader` with `USAGE_GPU_SAMPLED_IMAGE`, fixed 16-View overlay pool (`RenderEffect` blur on API 31+), and Arabic RTL **الوضع الشامل** tab with live counters. CI `:app:assembleDebug` succeeded; S24 Ultra cold launch `769 ms`, `0` crashes/errors in `logcat` (UI launch and tab navigation only).

### Still Open / Honest Follow-ups (not measured or not done yet)
- A live interactive `MediaProjection` capture session (needs system consent dialog + overlay permission) and end-to-end 60fps overlay latency are **not measured yet**.
- Vulkan Compute `Level 0` GPU binding for GPU-only `USAGE_GPU_SAMPLED_IMAGE` buffers is **not implemented yet**; only a CPU-readable `64x64` fallback exists when `CPU_READ_*` usage is declared.
- True backdrop `Dual Kawase` blur is **not implemented yet**: `RenderEffect.createBlurEffect` on a solid-color `View` blurs the view itself, not the screen behind it.
- Review follow-ups on PR #71/#70: `stopSelf()` before `startForeground()` on invalid start intent; small `packedBoxes.copyOf(...)` allocation per frame when `boxCount > 0`; minor RTL bidi ordering in `OverlayScreen.kt`; `hisn_jni.cpp` lock flag should match declared `CPU_READ_*` usage.
- Full Teacher->Student Knowledge Distillation and INT8 QAT training on real datasets has **not been run**; `ml/` is a tested scaffold only. No FPR or accuracy numbers exist yet.
## [Unreleased] — Phase 2 (Rebuild): Zero-Leak Embedded Browser

Tracking Issue: #59

### Added
- **PR #60 (`docs/phase2-adr0006-browser-engine`):** Added [ADR-0006](./docs/adr/0006-embedded-browser-engine-webview-vs-geckoview.md) choosing **Android `WebView` + `shouldInterceptRequest` + `Blur-by-default` + native `AImageDecoder` in `C++20`** over `GeckoView`, and updated `docs/adr/README.md`.
- **PR #61 (`feat/phase2-cpp-phash-lru-cache`):** Implemented fixed-capacity, zero-allocation `ImageHashCache` (`64-bit dHash` + `Hamming distance <= 4` + LRU eviction + hit/miss counters) in `engine/include/hisn/image_hash_cache.hpp` and `engine/src/image_hash_cache.cpp`, wired into `HisnEngine` and CI.
  - Verified on **Samsung Galaxy S24 Ultra (`SM-S928U1` / `arm64-v8a`)**: `26/26 PASS` (exact hits, near-duplicate Hamming hits, miss beyond threshold, LRU eviction, clear).
- **PR #62 (`feat/phase2-jni-image-gate-and-settings`):** Added `HisnEngine::evaluateRgbaImage(...)`, dynamic `AImageDecoder` loader via `dlopen("libjnigraphics.so")` / `dlsym` inside `hisn_jni.cpp` (zero Kotlin `Bitmap`/`Canvas`, preserves `minSdk = 29`), and thin JNI methods (`evaluateImageBytes`, `updateSettings`, `cacheHits`, `cacheMisses`, `cacheSize`, `clearCache`, `lastDecisionMs`).
  - Verified on **Samsung Galaxy S24 Ultra (`arm64-v8a`)**: `30/30 PASS`.
- **PR #63 (`feat/phase2-browser-zero-leak-and-settings-ui`):** Added:
  - `HisnSettings.kt` (`SharedPreferences` persistence for 6 classes, blur radius `8–48 px`, score threshold `0.20–0.85`, reading mode, excluded domains).
  - `BrowserShieldPolicy.kt` (domain exclusion, image detection, `Blur-by-default` CSS/JS shield & DOM observer).
  - `HisnLocalTestPage.kt` (offline self-test page using pure-byte PNG encoding — zero `Bitmap`/`Canvas`).
  - `HisnBrowserScreen.kt` (Android `WebView` with `shouldInterceptRequest`, `HisnShieldBridge`, URL bar, live diagnostics strip).
  - `SettingsScreen.kt` + 3-tab Arabic RTL `MainActivity.kt` (**المتصفح** | **الإعدادات** | **التشخيص**) with `systemBarsPadding()`.
  - Fixed ANR caught on real device by making stats getters lock-free (`@Volatile`) and running `evaluateImageBytes()` asynchronously on the single dedicated `bgExecutor` that owns the `LiteRT OpenCL` context.

### Measured On-Device Verification (Samsung Galaxy S24 Ultra — `SM-S928U1` / Android 16 API 36)
- Pre-init (no model loaded): all 4 test PNGs kept blurred (`Blur-by-default`), `Cache Hits: 0`, `Cache Misses: 4`, `0 / 512` cached.
- After `GPU (OpenCL / Vulkan)` init (`205.3 ms`): pass 1 unblurred safe images (`آمن: 4 | مطموس: 0`), `كاش: 2/6`.
- After Reload (`تحديث`): **`كاش: 6/6` (`+4` Cache Hits, `+0` Cache Misses — 100% reload hit rate)**, `2 / 512` cached (near-duplicate Hamming clustering merged smooth gradients), `آخر زمن قرار: 0.00 ms` (sub-0.005 ms rounded), zero ANR/crashes.

### Still Open (Not Yet Verified)
- Real multi-site daily browsing & `<video>` / `DRM` / `WebGL` edge-case testing.
- Cold-miss browser decision latency `< 10ms` (blocked on replacing prototype `640×640` YOLO11n with a trained `320×320` multi-task model in Phase 3).
- Phase 1 full GPU-resident `AHardwareBuffer → Vulkan → LiteRT → Dual Kawase Blur` frame timing `< 12 ms`.

---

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

- **PR (`feat/phase1-litert-gpu-opencl-bench`):** Added `tools/bench/litert_gpu_bench.cpp` using the modern **LiteRT 2.5.0 `CompiledModel` C API** with `libLiteRtClGlAccelerator.so` (`com.google.ai.edge.litert:litert-gpu:2.5.0` OpenCL accelerator).

### Measured On-Device Benchmark (Samsung Galaxy S24 Ultra — `SM-S928U1` / `SM8650` / Android 16 API 36)
Model: `Arm/yolo11n-int8-litert-vivo-x300` (`yolo11n_android_litert_optimized.tflite`, real tensor types: input `INT8 [1,3,640,640]`, output `FP32 [1,84,8400]`, 50 runs, 10 warmup, `LiteRT 2.5.0`):
- **`GPU (OpenCL / Adreno 750)` (`LITERT_CL`, `408/408` nodes delegated — 100%):**
  - `min = 9.966 ms` | **`p50 = 10.604 ms`** | **`p90 = 11.874 ms`** | **`avg = 10.813 ms` (`92.48 FPS`)** | `max = 12.500 ms` | compile `1624.00 ms` ✅
- `CPU (XNNPACK / KleidiAI, CompiledModel)` (`406/408` nodes delegated):
  - `min = 52.286 ms` | `p50 = 53.040 ms` | `p90 = 53.283 ms` | `avg = 53.039 ms` (`18.85 FPS`) | compile `11.83 ms`
- `Legacy TfLiteInterpreter CPU (XNNPACK, 4 threads)` : `p50 = 79.659 ms` | `avg = 78.975 ms` (`12.66 FPS`)
- `Legacy TfLiteInterpreter NPU (NNAPI / AICore)` : `p50 = 80.843 ms` | `avg = 84.633 ms` (`11.82 FPS`)
- Stage micro-timings (S24 Ultra CPU):
  - `Vulkan ready` : `yes`
  - `Level 0 diff (64×64)` : **`0.0018 ms`** (target `< 0.5ms`) ✅
  - `NMS (1024 boxes)` : **`0.0454 ms`** (target `< 1.0ms`) ✅
  - `YOLO11n decode [1,84,8400]` : **`0.94 – 1.01 ms`**
- **Status vs `< 12ms` end-to-end target (corrected per code review):** Pure GPU inference achieves `p50 = 10.604 ms`, while the combined estimate (`~11.6 ms`) is NOT yet an end-to-end measurement. During the 10-minute soak test (with synchronous CPU `LockTensorBuffer(READ)` + scalar decode), measured loop latency was `p50 = 24.799 ms`, `p90 = 38.898 ms`, and `preprocessMs` / `blurMs` in `engine.cpp` remain `0.0f` placeholders.

### Phase 1 — 10-Minute Soak Test (Samsung Galaxy S24 Ultra — `SM-S928U1` / Adreno 750 GPU / Android 16 API 36)
- Duration: **`600 s`** continuous `GPU (OpenCL)` inference + `YOLO11n [1,84,8400]` decode + `NMS` (`21,944` frames, zero crashes)
- `VmRSS` memory: start `131,644 KB` → `t=360s..540s: 51,640 KB` → end `51,676 KB` (flat, zero leak)
- Battery temperature (while USB-charging): `33.7 °C` → `38.7 °C` (`+5.0 °C`, no thermal shutdown)
- Measured loop latency: `p50 = 24.799 ms`, `p90 = 38.898 ms`

### Post-Review Fixes (PRs #47–#50)
- **PR #47:** Added `bindLevel0Descriptors()` / `bindKawaseDescriptors()` calling `vkUpdateDescriptorSets`, guarded dispatches against unbound descriptor sets, and zeroed `DiffStats` via `vkCmdFillBuffer` + barrier before each Level 0 dispatch.
- **PR #48:** Validated `rank <= HISN_LITERT_MAX_RANK`, checked `size_t` overflow and non-positive dimensions in `tensorByteSize()`, returned `0` immediately on `LiteRtLockTensorBuffer(WRITE)` failure, and clamped input before INT8 fallback conversion.
- **PR #49:** Deterministically initialized non-FP32 (INT8/UINT8) input buffers in `litert_gpu_bench.cpp`, failed with non-zero exit on missing `SHA256SUMS` entry in `fetch_yolo11n_model.ps1`, and added `-Revision` pinning.
- **PR #50:** Synchronized `HisnNative.handle` lifecycle via `synchronized(lock)` and added `-DHISN_HAS_LITERT=1` + `litert_gpu_bench.cpp` compile checks to Android CI.

- **PR (`feat/gradle-litert-apk-ci`):** Enabled `HISN_WITH_LITERT=ON` inside the Android Gradle APK build (`app/build.gradle.kts`, `engine/CMakeLists.txt`), extracted `libLiteRt.so` + `libLiteRtClGlAccelerator.so` (LiteRT `2.5.0`) cleanly without Kotlin wrapper conflict, bumped AGP to `8.6.0`, updated `MainActivity.kt` to load `yolo11n_android_litert_optimized.tflite` from `getExternalFilesDir(null)` and measure init time, and added `:app:assembleDebug` to Android CI.
  - Verified APK build (`app-debug.apk`): **`34,008,671` bytes (`32.4 MB`)** with `libhisn_engine.so` (`64,640 B`), `libLiteRt.so` (`6,181,944 B`), `libLiteRtClGlAccelerator.so` (`4,218,336 B`), `libc++_shared.so` (`1,292,896 B`).
  - Verified live launch & re-init on **Samsung Galaxy S24 Ultra (`SM-S928U1` / Android 16 API 36)**: `GPU (OpenCL / Vulkan)`, `Vulkan جاهز: نعم`, `النموذج محمّل: نعم`, 1st init **`229.9 ms`**, 2nd re-init **`237.3 ms`**, memory before model `PSS 116,109 KB / RSS 225,124 KB` → after model `PSS 185,818 KB / RSS 303,988 KB`.

- **PR (`perf/phase1-neon-decode-breakdown`):** Rewrote `decodeYolo11Output()` as a cache-blocked (`kBlock=128`) **ARM NEON** kernel (with clean portable scalar fallback), turning `[84, 8400]` 33 KB strided cache misses into sequential L1-cache streaming + 4-wide SIMD.
  - Measured on **Samsung Galaxy S24 Ultra (`SM-S928U1`)**:
    - `YOLO11n decode [1,84,8400]`: **`1.4360 ms` → `0.3084 ms` (`4.65×` faster!)**
    - Full `InferenceEngine` loop (`640×640`, GPU OpenCL + `LockTensorBuffer(READ)` + decode): **`p50 = 30.506 ms` (`32.70 FPS`) → `p50 = 21.491 ms` (`46.18 FPS`)** (`min = 16.790 ms`).
    - Remaining bottleneck isolated: `~10.5 ms` is synchronous OpenCL→CPU readback of the `2.82 MB` `[1, 84, 8400]` output buffer (vs. `10.604 ms` pure GPU compute). Moving to `320×320` or GPU thresholding will close the remaining gap under `< 12 ms`.

- **PR (`perf/phase1-320x320-benchmark`):** Updated `litert_gpu_bench.cpp` to dynamically allocate all signature output buffers (`LiteRtGetNumSignatureOutputs`), enabling multi-output `320×320 INT8` model benchmarking.
  - Measured **`EfficientDet-Lite0` (`320×320 INT8`, Google official model)** on **Samsung Galaxy S24 Ultra (`SM-S928U1` / Android 16 API 36)** (`50` runs, `10` warmup):
    - **`GPU (OpenCL / Adreno 750)` (`266/266` nodes — 100%):** `min = 5.632 ms` | **`p50 = 6.580 ms`** | **`p90 = 7.352 ms`** | **`avg = 6.605 ms` (`151.40 FPS`)** | **`max = 8.123 ms`** | compile `1113.66 ms`
    - `CPU (XNNPACK / KleidiAI)` (`253/266` nodes): `min = 13.827 ms` | `p50 = 14.018 ms` | `p90 = 14.160 ms` | `avg = 14.021 ms` (`71.32 FPS`) | compile `14.29 ms`
  - *(Note: `EfficientDet-Lite0` is used as a real `320×320 INT8` latency benchmark because `Arm/yolo11n-int8-litert-vivo-x300` is `640×640` and `ultralytics` export stalled on Windows.)*

### Still Open (Not Yet Verified)
- End-to-end GPU-resident `AHardwareBuffer → Vulkan → LiteRT → Dual Kawase Blur` frame timing `< 12 ms` (measured, not estimated).
- Note: Commit `ea5351d` (`chore: clear repository to rebuild from scratch`) was pushed directly to `main` prior to PRs #38–#51.
