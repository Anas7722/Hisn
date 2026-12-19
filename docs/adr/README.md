# سجل القرارات المعمارية (ADR Index)

يوثّق هذا المجلد كل قرار تقني كبير في مشروع **حصن (Hisn)** مع السياق والخيارات البديلة وأسباب الاختيار والنتائج المترتبة.

## قاعدة التحديث

- كل قرار معماري جوهري يُكتب في ملف جديد بالتنسيق: `NNNN-short-title.md`.
- لا يُحذف ADR قديم ولا يُعاد كتابة تاريخه؛ عند استبدال قرار قديم يُنشأ ADR جديد وتُغيّر حالة القديم إلى `Superseded by ADR-XXXX`.

## قائمة القرارات

| الرقم | العنوان | الحالة |
|---|---|---|
| [ADR-0001](./0001-dual-mode-architecture.md) | اعتماد وضعين للعمل (المتصفح المدمج Zero-Leak + الوضع الشامل Overlay) | مقبول |
| [ADR-0002](./0002-cpp20-ndk-and-zero-copy-vulkan-pipeline.md) | بناء النواة بلغة C++20 وخط أنابيب صفري النسخ عبر Vulkan و AHardwareBuffer | مقبول |
| [ADR-0003](./0003-litert-hybrid-inference-fallback.md) | محرك الاستدلال الهجين عبر LiteRT مع تسلسل NPU → GPU → CPU | مقبول |
| [ADR-0004](./0004-gpu-dual-kawase-blur-and-tracking.md) | الطمس العتادي Dual Kawase Blur والتتبع الزمني ByteTrack/Kalman وكاش pHash | مقبول |
| [ADR-0005](./0005-unified-model-distillation-qat-hnm.md) | نموذج واحد موحد متعدد المهام مع تقطير المعرفة و QAT INT8 و Hard Negative Mining | مقبول |
| [ADR-0006](./0006-embedded-browser-engine-webview-vs-geckoview.md) | اختيار محرك المتصفح المدمج: Android WebView + `Blur-by-default` + `AImageDecoder` (C++) مقابل GeckoView | مقبول |
| [ADR-0007](./0007-portrait-inputs-and-qnn-htp.md) | المدخلات العمودية المستطيلة (`640×320`, `416×192`) ودعم Qualcomm QNN HTP الاختياري | مقترح |

## قرارات مؤجلة (تُحسم في المراحل اللاحقة)

- اختيار معمارية النموذج النهائية بعد القياس على الجهاز: `YOLOv11n` مقابل `MobileNetV4-SSD` مقابل `RT-DETR` مصغّر (خلال المرحلة 1 و3).
- مقارنة `LiteRT` مع `ExecuTorch` / `ONNX Runtime` في حال ظهرت قيود توافق أو أداء مع `QNN` أو `NeuroPilot`.
