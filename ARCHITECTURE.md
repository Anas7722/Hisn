# وثيقة البنية المعمارية (ARCHITECTURE.md)

## 1. نظرة عامة على النظام

يعتمد **حصن (Hisn)** على نواة معالجة موحدة مكتوبة بلغة `C++20` (عبر `Android NDK`) تغذي مسارين للعمل داخل تطبيق أندرويد واحد، مع فصل صارم بين **المسار الساخن** (`C++20 / Vulkan / NPU`) و**طبقة الواجهة والإعدادات** (`Kotlin + Jetpack Compose`).

```mermaid
flowchart TB
    UI["الواجهة والإعدادات (Kotlin + Jetpack Compose)"]
    JNI["طبقة JNI الرقيقة"]
    ENGINE["نواة المعالجة (C++20 / NDK)"]

    subgraph MODES["مسارات التشغيل"]
        BROWSER["الوضع الفائق: المتصفح المدمج (Zero-Leak / Blur-by-default)"]
        OVERLAY["الوضع الشامل: MediaProjection + Overlay (Zero-Copy)"]
    end

    subgraph PIPELINE["خط الأنابيب السريع"]
        CAP["الالتقاط (AHardwareBuffer / USAGE_GPU_SAMPLED_IMAGE)"]
        L0["البوابة السريعة Level 0 (64x64 Frame Diff < 0.5ms)"]
        PREP["التحضير المسبق Vulkan Compute (320x320/416x416 < 0.5ms)"]
        INF["الاستدلال الهجين (LiteRT: NPU -> GPU -> CPU)"]
        POST["المعالجة البعدية والتتبع C++ (NMS + ByteTrack + pHash Cache < 1ms)"]
        BLUR["الطمس العتادي (Dual Kawase Blur: Vulkan / AGSL < 0.5ms)"]
    end

    UI <--> JNI
    JNI <--> ENGINE
    BROWSER --> ENGINE
    OVERLAY --> CAP
    CAP --> L0
    L0 -->|"فرق دال / غير ثابت"| PREP
    L0 -->|"شاشة ثابتة / وضع قراءة"| STOP["توقف فوري (0 NPU)"]
    PREP --> INF
    INF --> POST
    POST --> BLUR
```

## 2. المكونات الرئيسية

### أ. النواة الأساسية (`engine/` — C++20 / Android NDK)
مسؤولة عن كامل المسار الساخن بدون أي اعتماد على جامع القمامة (GC):
- **مدير الإطارات (`FrameCapture`):** يستقبل `AHardwareBuffer` مباشرة من `ImageReader` أو من معترض المتصفح.
- **بوابة الحركة (`Level0Gate`):** مُظلّل `Vulkan Compute` يولّد نسخة مصغّرة `64×64` ويحسب فرق الإطار (`Frame Diff`) مقارنةً بالإطار السابق. عند ثبات الشاشة أو تفعيل وضع القراءة تتوقف المرحلة التالية فوراً.
- **التحضير المسبق (`VulkanPreprocessor`):** نفس الـ Compute Shader يحوّل الألوان (`YUV`/`RGBA`)، ويعيد التحجيم إلى `320×320` أو `416×416`، ويطبّق التطبيع (`Normalization`) مباشرةً داخل ذاكرة مشتركة يقرأها محرك الاستدلال.
- **محرك الاستدلال الهجين (`InferenceEngine`):** مبني على `LiteRT` (أو بديل مقارن عبر ADR) مع تسلسل تلقائي للعتاد:
  1. `NPU` (الأولوية الأولى): `Qualcomm QNN Delegate` / `MediaTek NeuroPilot` / `Android NNAPI` أو `AICore`.
  2. `GPU Delegate` (البديل القوي): `OpenCL` / `Vulkan` لأجهزة `Exynos` و `Pixel` والمتوسطة.
  3. `XNNPACK` على `CPU` (الخيار الأخير): بتعليمات `NEON` المتجهية للأجهزة القديمة جداً.
- **المعالجة البعدية (`PostProcessor`):** تنفيذ `NMS` (Non-Maximum Suppression) في `C++` مباشرة دون تمرير المصفوفات الخام إلى `Kotlin`.
- **التتبع والكاش (`Tracker` & `ImageHashCache`):**
  - في الفيديو: تشغيل الكاشف كل `5–8` إطارات فقط، وتحريك مربعات الطمس في الإطارات البينية عبر `ByteTrack` / `Kalman Filter` بسرعة `60fps` وبأقل من `0.5ms`.
  - في الصور الثابتة: تخزين بصمة كل صورة مقصوصة (`dHash` / `pHash`) داخل `LRU Cache` لتخطي إعادة فحصها عند التمرير صعوداً وهبوطاً.
- **مُصيّر الطمس (`BlurRenderer`):** يستقبل إحداثيات المربعات فقط (بضعة أرقام) ويطبّق `Dual Kawase Blur` على `SurfaceView` مدعومة بـ `Vulkan` (أو `AGSL` / `RenderEffect` في Android 13+) دون أي `View Re-layout`.

### ب. المتصفح المدمج — الوضع الفائق (`browser/`)
- مبني على `GeckoView` أو `Chromium/WebView` مخصص (يُحسم الاختيار النهائي في ADR مخصص قبل التنفيذ).
- يعترض موارد الصور وإطارات الفيديو قبل عرضها للمستخدم.
- يطبّق سياسة `Blur-by-default`: لا تظهر أي صورة للعين قبل صدور قرار «آمن» من النواة خلال `5–10ms`.
- يتشارك مع النواة في `dHash/pHash LRU Cache` لتقليل التكرار أثناء التصفح.

### ج. طبقة الواجهة والإعدادات (`app/` — Kotlin + Jetpack Compose)
- واجهة خفيفة لإدارة القواعد، الفئات المفعّلة، شدة الطمس، قائمة الاستثناءات، وتبديل وضع القراءة.
- إدارة دورة حياة أذونات `MediaProjection` و `Overlay` وخدمة Foreground Service.
- استدعاء `JNI` رقيق لإرسال الإعدادات واستلام إحصاءات الأداء (زمن الإطار، المسار النشط `NPU`/`GPU`/`CPU`) عند تفعيل وضع التشخيص.

### د. أدوات القياس وسطر الأوامر (`tools/bench/` — CLI / Benchmarks)
- أداة اختبار مستقلة (بـ `C++` أو سكربتات تشغيل على الجهاز عبر `adb`) لقياس زمن كل مرحلة من خط الأنابيب على حدة:
  - `Level 0 Frame Diff`
  - `Vulkan Preprocess`
  - `LiteRT Inference (NPU / GPU / CPU)`
  - `NMS + ByteTrack`
  - `Dual Kawase Blur`
- تتيح مقارنة النماذج والعتاد موضوعياً قبل دمج التعديلات في التطبيق.

### هـ. خط تدريب النموذج خارج الجهاز (`ml/` — Offline Training Pipeline)
- معمارية موحدة واحدة (`One-Stage Multi-Task`): مرشّحات البداية `YOLOv11n` أو `MobileNetV4-SSD` أو `RT-DETR` مصغّر.
- المخرجات في تمريرة واحدة: وجه أنثوي، وجه ذكري، شعر/رأس، مناطق مكشوفة، محتوى إباحي/`NSFW`، رسوم/مانغا غير لائقة.
- تقنيات رفع الذكاء مع صغر الحجم:
  - **تقطير المعرفة (`Knowledge Distillation`):** نموذج معلم ضخم (Teacher Model) على خوادم التدريب ينقل احتمالاته ومعرفته لنموذج الطالب الصغير (Student Model).
  - **التدريب الواعي بالتكميم (`QAT — INT8`):** إدماج التكميم أثناء التدريب للحفاظ على الدقة مع مضاعفة السرعة `3–4×` وتقليل استهلاك البطارية.
  - **التنقيب عن الأخطاء الصعبة (`Hard Negative Mining`):** إدراج أمثلة تربك الفلاتر التقليدية (تماثيل، لوحات، أطفال، ملابس واسعة، صور علمية، نصوص بألوان قريبة من لون البشرة).

## 3. المكدس التقني المقترح

| الطبقة | التقنية / الأداة الأنسب | السبب |
|---|---|---|
| الواجهة والإعدادات | `Kotlin` + `Jetpack Compose` | سريعة وخفيفة للتحكم بالقواعد والاستثناءات |
| نواة المعالجة | `C++20` عبر `Android NDK` / `JNI` | إلغاء تأخير JVM وتجنب Garbage Collection |
| المتصفح المدمج | `GeckoView` أو `Chromium/WebView` مخصص | يتيح وضع `Blur-by-default` ومنع تسرب الإطار الأول |
| التحضير والطمس | `Vulkan Compute` + `Dual Kawase Shader` (أو `AGSL`) | معالجة صفرية النسخ بدون إشغال CPU |
| الذكاء الاصطناعي | `LiteRT` + `QNN Delegate` / `GPU Delegate` | استغلال أقصى لقدرات `NPU` في `Snapdragon` وغيرها |
| التتبع والكاش | `Kalman Filter` / `ByteTrack` + `pHash LRU Cache` | نعومة `60fps` في الفيديو ومنع إعادة فحص الصور |

## 4. ميزانية الزمن لكل إطار (الهدف: `< 12ms`)

| المرحلة | الطبقة | الهدف الزمني |
|---|---|---|
| الالتقاط صفري النسخ | `VirtualDisplay` → `ImageReader (AHardwareBuffer)` | صفري النسخ |
| البوابة السريعة (Level 0) | `Vulkan Compute` (`64×64 Frame Diff`) | `< 0.5ms` |
| التحضير المسبق | `Vulkan Compute` (`YUV/RGBA` → `320×320`/`416×416` + Norm) | `< 0.5ms` |
| الاستدلال (Inference) | `LiteRT` (`NPU` / `GPU` / `CPU`) | `< 9ms` (يُقاس على الجهاز) |
| المعالجة البعدية والتتبع | `C++20` (`NMS` + `ByteTrack` / `Kalman Filter`) | `< 1ms` (الإطار البيني `< 0.5ms`) |
| الطمس العتادي | `Dual Kawase Blur` (`Vulkan` / `AGSL`) | `< 0.5ms` |
| **المجموع المستهدف** | **من الالتقاط حتى الرسم** | **`< 12ms`** |

## 5. قيود النظام ومبادئ الأمان

- لا يمكن لأي تطبيق أندرويد عادي تعديل `SurfaceFlinger` مباشرة؛ لذلك فإن `Zero-Leak` الكامل مضمون فقط في المتصفح المدمج، بينما يسعى الوضع الشامل إلى أقصى سرعة ممكنة ضمن حدود النظام.
- كل معالجة بصرية محلية بالكامل؛ لا تُرسَل إطارات أو صور أو روابط حساسة إلى أي خادم خارجي.
- أي قرار تغيير في المعمارية يُوثَّق عبر ADR في [docs/adr/README.md](./docs/adr/README.md).
