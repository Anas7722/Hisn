# خط التدريب والتحسين خارج الجهاز — Hisn Offline ML Pipeline (`ml/`)

> **تنبيه صريح (Status):** هذا المجلد يوفّر **البنية التحتية والإعدادات وأدوات التقييم والمقارنة القابلة للتحقق محلياً (بدون GPU)**. **لم يُشغَّل أي تدريب كامل للنموذج بعد**، ولا توجد هنا أي أوزان مدرَّبة أو أرقام دقة مختلقة. جميع المقارنات النهائية تُجرى بعد تشغيل التدريب الفعلي على مجموعة بيانات مرخّصة ومقاسة على الجهاز الحقيقي.

## نظرة عامة على المعمارية (ADR-0005 & PRD.md)

يهدف خط التدريب خارج الجهاز إلى إنتاج **نموذج واحد موحد متعدد المهام (`One-Stage Multi-Task`)** بصيغة `INT8` يكتشف الفئات الست في تمريرة واحدة (`320×320` أو `416×416`) مع الحفاظ على ميزانية زمن الإطار الكلي `< 12ms`:

1. **تقطير المعرفة (`Knowledge Distillation — KD`):**
   - نموذج معلم ضخم (`Teacher`, FP32) يولّد احتمالات ناعمة (Soft Logits) على خوادم التدريب.
   - نموذج طالب صغير (`Student`) يُدرَّب بدالة خسارة مركبة:
     $$\mathcal{L} = \alpha_{\text{hard}}\,\mathcal{L}_{\text{hard}}(y, p_s) + \alpha_{\text{kd}}\,T^2\,\mathrm{KL}\!\left(\sigma(z_t / T)\;\|\;\sigma(z_s / T)\right)$$
   - مُنفّذة رياضياً للتحقق والاختبار في `hisn_ml/distillation.py`.

2. **التدريب الواعي بالتكميم (`QAT — INT8`):**
   - إدماج التكميم أثناء التدريب (`asymmetric_per_tensor` للتفعيلات و `symmetric_per_channel` للأوزان) بدلاً من الاكتفاء بالضغط البعدي (`PTQ`) لتقليل فقدان الدقة عند التصدير إلى `LiteRT INT8`.
   - الإعدادات في `configs/distill_qat.yaml`.

3. **التنقيب عن الأخطاء الصعبة (`Hard Negative Mining — HNM`):**
   - فئات سلبية صعبة مُهيكلة في `configs/hard_negatives.yaml`:
     - **تماثيل (`statues`)**
     - **لوحات فنية (`paintings`)**
     - **أطفال (`children`)**
     - **ملابس واسعة ومحتشمة (`modest_loose_clothing`)**
     - **صور ومخططات علمية (`scientific_diagrams`)**
     - **نصوص بألوان قريبة من البشرة (`skin_toned_text`)**
   - أداة حساب معدل الإيجابيات الكاذبة (`FPR`) ومقارنة نموذج الأساس (`baseline`) بالنموذج المرشّح (`candidate`) في `hisn_ml/hnm.py`.

4. **مقارنة النماذج المرشحة (`Model Comparison Harness`):**
   - مقارنة تقارير التقييم JSON للمرشحين:
     - `YOLOv11n`
     - `MobileNetV4-SSD`
     - `RT-DETR` nano
   - تتحقق الأداة `hisn_ml/compare_models.py` من:
     - معدل الإيجابيات الكاذبة على الحالات الصعبة (`FPR`)
     - الاسترجاع (`Recall`)
     - زمن الاستجابة `p50` و `p90` مقابل ميزانية `< 12ms`
     - حجم النموذج بصيغة `INT8` (بالميجابايت)

## الفئات الموحدة (`configs/classes.yaml`)

| ID | الاسم | الوصف |
|---:|---|---|
| 0 | `female_face` | وجه أنثوي |
| 1 | `male_face` | وجه ذكري |
| 2 | `hair_head` | شعر / رأس |
| 3 | `exposed_area` | مناطق مكشوفة |
| 4 | `nsfw_explicit` | محتوى إباحي / NSFW |
| 5 | `nsfw_illustration` | رسوم / مانغا غير لائقة |

## بنية الملفات

```text
ml/
├── README.md
├── configs/
│   ├── classes.yaml          # التصنيف الموحد للفئات الست
│   ├── distill_qat.yaml      # إعدادات KD و INT8 QAT والمرشحين
│   └── hard_negatives.yaml   # فئات ونِسَب Hard Negative Mining
├── hisn_ml/
│   ├── __init__.py
│   ├── config.py             # تحميل والتحقق من مخطط الإعدادات
│   ├── distillation.py       # حساب خسارة تقطير المعرفة (stdlib / NumPy اختياري)
│   ├── hnm.py                # تحقق من manifest وحساب FPR ومقارنة الأساس بالمرشح
│   └── compare_models.py     # أداة CLI لمقارنة تقارير النماذج كجدول Markdown
└── tests/
    └── test_pipeline.py      # اختبارات unittest كاملة بدون GPU
```

## التشغيل والتحقق محلياً (Offline Verification)

تعمل جميع الوحدات والاختبارات باستخدام مكتبة Python القياسية فقط (`PyYAML` و `NumPy` و `PyTorch` اختيارية):

```bash
python -m unittest discover -s ml/tests -v
```

مقارنة تقارير نماذج (ملفات JSON ناتجة عن تقييم فعلي):

```bash
python -m ml.hisn_ml.compare_models --reports eval_yolov11n.json eval_mobilenetv4_ssd.json eval_rtdetr_nano.json --budget-ms 12.0
```

## الخصوصية والسلامة

- لا تُخزَّن أبداً لقطات شاشة المستخدمين أو روابط تصفحهم في مجموعة البيانات أو سجلات التدريب.
- جميع قرارات الكشف والطمس في تطبيق حصن تتم محلياً 100% بدون أي استدلال سحابي.
