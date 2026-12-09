# سجل التغييرات (Changelog)

تُوثَّق في هذا الملف كافة التغييرات الجوهرية في مشروع **حِصن (Hisn)** وفق معيار [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### المرحلة 3 — الدرع البصري الذكي حسب الجنس لكل التطبيقات (Universal Gender Vision Shield)
- إضافة مكدس الذكاء الاصطناعي المحلي بـ `LiteRT 1.4.2` مع 3 نماذج مُكمَّمة مفتوحة المصدر (`blaze_face_short_range.tflite`, `ssd_mobilenet_v1_person_quant.tflite`, `gender_classifier_q.tflite` بإجمالي `5.5 MB < 25MB`) وخط الأنابيب `LiteRtGenderVisionPipeline` (`Memory-Only`, `Zero-Disk-Write`, `System.nanoTime()`) وفك الترميز `BlazeFaceDecoder` وربط الوجوه بالأشخاص `PersonFaceAssociator` وكاشف ثبات الشاشة `FrameChangeDetector` (#31).
- بناء خدمة الالتقاط الشامل `HisnGenderVisionService` المتوافقة مع Android 8.0–15 (`API 26–35`) بنوع `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` ومعالجة قيود `API 34–35` (`MediaProjection.Callback` قبل `createVirtualDisplay` ومنع إعادة استخدام رمز الموافقة) والإيقاف الفوري عند إطفاء الشاشة (`ACTION_SCREEN_OFF`) وشاشات `FLAG_SECURE` والتطبيقات المستثناة (`ForegroundAppTracker`)، مع معدل تكيفي (`2–5 FPS` و`0 FPS` عند الثبات) وطبقة الطمس `WindowGenderOverlayRenderer` (`TYPE_APPLICATION_OVERLAY` + `RenderEffect` لـ API 31+) وواجهة `GenderVisionController`/`GenderVisionEngine` المعزولة عن `:app` (#33).
- إضافة `CooldownProtectedAction.DISABLE_GENDER_VISION` في `:core-engine` وربط الدرع البصري الذكي حسب الجنس بـ `ShieldViewModel` و`MainActivity` وبطاقة `HisnHomeScreen` العربية RTL والإنجليزية (النساء / الرجال / كليهما، طمس موضعي / شامل، استثناءات التطبيقات، ومؤشرات الزمن وعدم الحفظ على القرص) مع اختبارات الحدود المعمارية (#34).
- التحقق العملي الحي على محاكي أندرويد (`Pixel_8_API_29`، وضع الطيران بدون إنترنت): إصلاح `Letterboxing` الحافظ لنسبة الأبعاد `1:1` ونسخ `rowStride` ومنع التعتيم المتكرر (`ignoredRegions`)، واجتياز `GenderVisionOnDeviceVerificationTest` بمتوسط زمن استدلال **`22 ms`** (`< 120ms`) و`0` كتابات على القرص، وإثبات الطمس الحي على صورة محلية في معرض الصور (PR 4).

### توحيد الهوية البصرية الفاخرة واللغة العربية RTL ودمج مراجعات المرحلة 1 (UI Brand Theme & PR Integration)
- دمج كافة طلبات الدمج المفتوحة الخاصة بتحصينات ومراجعات المرحلة 1 والدرع البصري ومؤقت التبريد وأداة التفعيل وCI في الفرع الرئيسي `main` (#17, #18, #19, #20).
- استعادة وتطبيق نظام التصميم الرسمي `HisnTheme` و`HisnUiComponents` (`Deep Navy #1F2D3F`، `Turquoise #13DCC1`، `Premium Gold #C6A15B`، `Pure White #FFFFFF`) مع السمة الليلية الداكنة (`#0F1722`) في `themes.xml`.
- فرض اللغة العربية الفصحى واتجاه `RTL` افتراضياً عبر `attachBaseContext` و`LocalLayoutDirection = LayoutDirection.Rtl` في `MainActivity` مع توحيد الهوية البصرية عبر جميع شاشات المرحلتين 1 و2 (`HisnHomeScreen`, `EmergencyRescueScreen`, `RecoveryTabScreen`, `TawbahFlowScreen`, `CompanionTabScreen`).

### المرحلة 2 — الطبقة السلوكية والإيمانية والرفيق الصامت (Behavioral & Recovery Layer)
- تشفير قاعدة البيانات المحلية بالكامل في `:core-data` عبر `Room + SQLCipher + EncryptedSharedPreferences (Android Keystore)` المتوافقة مع Android 8.0–15 (`API 26–35`) مع اختبارات Robolectric واختبار أداة حقيقي على الجهاز (`SqlCipherOnDeviceEncryptionTest`) يثبت غياب أي نص صريح أو ترويسة `SQLite` على القرص (#22).
- تنفيذ مؤشر «نسبة النقاء» المرن `PurityScoreCalculator` (نوافذ 30 و90 يوماً دون تصفير الإنجاز التراكمي عند الزلة — `FR-08`) وخريطة المحفزات المحلية السريعة (<5 ثوانٍ) `TriggerMapEngine` مع توصيات استباقية محلية (`FR-09`) وحفظهما عبر `PurityAndTriggerRepository` (#23).
- تنفيذ محرك بدائل الدوبامين الشخصية `DopamineAlternativesEngine` (`FR-10`) ومسار ما بعد الزلة «فقه التوبة العملي» `TawbahFlowEngine` (`FR-11`: فصل الذنب عن الهوية، التذكير بركعتي التوبة، وسؤال الثغرة العملية لإغلاقها) مع `DopamineTawbahRepository` (#24).
- بناء بروتوكول الرفيق الصامت عديم المعرفة `ZeroKnowledgeCompanionProtocol` (`FR-12`, `ADR-006`) بحزم رمزية مشفرة `AES-256-GCM` ثابتة الحجم (69 بايت فقط)، ورمز موافقة من 6 أرقام عبر `CompanionCooldownGate` في `:core-engine`، ومدقق حزم الشبكة `ZeroKnowledgePacketAuditor` واختبار التدقيق الحي عبر مقبس TCP محلي `ZeroKnowledgePacketAuditTest` (#25).
- ربط كافة ميزات المرحلة 2 بواجهة `Jetpack Compose RTL` عربية/إنجليزية في `:app` (`RecoveryTabScreen`, `TawbahFlowScreen`, `CompanionTabScreen`, ودمج بدائل الدوبامين داخل شاشة الإنقاذ الفوري 90 ثانية) مع تغليف `HisnRecoveryVault` واختبارات الحدود المعمارية (#26).
- التحقق العملي الحي على محاكي أندرويد (`API 29`) من تشفير `hisn_encrypted.db` على القرص، واجتياز `SqlCipherOnDeviceEncryptionTest` و`ZeroKnowledgePacketAuditTest` وتدفقات الواجهة الحية (#27).

### تحصينات البنية التحتية، النشر، والتحقق الآلي (Provisioner, CI & Verification)
- تحصين أداة `tools/hisn-provisioner`: منع تمرير مسارات تبدأ بـ `-` إلى `adb install` (`--apk` و`validate_apk_path`)، وحفظ قيود `Global/Device Owner` من التصفير عند ظهور `Local restrictions: =false`، وتحسين قابلية إعادة التشغيل الآمن دون الاعتماد على `WRITE_SECURE_SETTINGS`، مع استعادة اختبارات الفشل وعزل الملفات المؤقتة.
- تقوية مسار `.github/workflows/android-ci.yml`: تشغيل `verify_repo_docs.py` و`cargo test` وتصحيح فحص `aapt2 dump xmltree` ليتحقق بدقة من `android:testOnly="false"` بصيغتي النص والهكس (`0x0`).
- تحديث المحلل المعجمي في `scripts/verify_repo_docs.py` للاحتفاظ بالتعابير البرمجية داخل قوالب السلاسل النصية (`${...}`) عند فحص حظر ساعة النظام (`ADR-005`).
- عزل قواعد R8/ProGuard الخاصة بنكهة `fortress` في `core-engine/src/fortress/consumer-rules.pro` بدلاً من `:app`، ومواءمة نص معيار الخروج للمرحلة 0 في `docs/ROADMAP.md`.

### المرحلة 1 — النسخة الأولية الصلبة: الدرع ومؤقت التبريد (MVP — The Shield)
- استكمال كافة سياسات `Fortress Mode` المتوافقة مع Android 8.0–15 (`API 26–35`): إغلاق الوضع الآمن (`DISALLOW_SAFE_BOOT`)، منع الحذف (`setUninstallBlocked`)، فرض `Always-On VPN + Lockdown` (مع بديل `API 26–28`)، منع تعديل الوقت (`DISALLOW_CONFIG_DATE_TIME`)، منع `USB Debugging` والمصادر غير المعروفة وعزل الملفات و`Private Space`، وإضافة كاشف التلاعب `TamperDetector` بإشارات عديمة المعرفة (`Zero-Knowledge`) (#11).
- تنفيذ محرك مؤقت التبريد الدائم `CooldownLockManager` (24–72 ساعة) المعتمد حصراً على الساعة التصاعدية (`elapsedRealtime` + `BOOT_COUNT`) دون أي ساعة نظام (`No Wall-Clock Locks`) مع حفظ محلي ومقاومة تقديم الساعة وإعادة التشغيل والعمل بدون إنترنت (#12).
- بناء محرك الشبكة المحلي `HisnVpnService` (`Local VPN` بـ `FOREGROUND_SERVICE_SPECIAL_USE`) لتصفية `DNS` و`TLS SNI` (دون `MITM` نهائياً) مع فرض `SafeSearch` وحجب النطاقات المحرمة و`DoH` الالتفافي بزمن استجابة محلي `< 15ms` (#13).
- تنفيذ قفل النوافذ المظلمة الاختياري `ScheduledLockdownEngine` (افتراضياً `23:30–05:30` بقائمة تطبيقات فارغة ابتداءً يُفعّلها المستخدم طوعاً، مع قائمة بيضاء صلبة لتطبيقات النظام واللوحة والاتصال وجدولة `AlarmManager` عبر `HisnLockdownReceiver`) وبروتوكول الإنقاذ الفوري 90 ثانية `EmergencyRescueProtocol` في `:recovery-domain` النقي (تنفس 4-7-8 و40 خطوة بمستشعر الخطوات و`switchMode`) (#14).
- إدراج الدرع البصري — خيار الوضع الرمادي الموجَّه للوسائط بدون إنترنت `GrayscaleModeEngine` على نهج HaramBlur في `:vision-shield` (`HisnVisionAccessibilityService` + `MediaBoundsDetector` عبر `TYPE_ACCESSIBILITY_OVERLAY`) لكافة التطبيقات (`AllApps` / `ExcludePackages`) مع ترك النصوص والقوائم طبيعية ودون الحاجة إلى `WRITE_SECURE_SETTINGS` (#15).
- ربط كافة ميزات المرحلة 1 بواجهة Jetpack Compose RTL عربية/إنجليزية في `:app` (دون استدعاء مباشر لـ `DevicePolicyManager` أو `VpnService`) وتجربتها عملياً على محاكي أندرويد `API 29` بصلاحية `Device Owner`.

### المرحلة 0 — التأسيس وإثبات المفهوم الهندسي (Foundation & Spikes)
- تنظيم وثائق المشروع المرجعية (`AGENTS.md`, `docs/PRD.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`, `docs/PARITY.md`, `docs/OVERVIEW.md`, `docs/adr/ADR.md`).
- إضافة `.gitignore` وسكربت التحقق من سلامة الوثائق والروابط وثوابت الكود (`scripts/verify_repo_docs.py`) ومسار CI موجه لأندرويد.
- تأسيس هيكل مشروع أندرويد متعدد الوحدات (`:app`, `:core-engine`, `:core-data`, `:vision-shield`, `:recovery-domain`) مع ضبط `minSdk = 26` و`targetSdk = 35` ونكهتي `standard` و`fortress` وفرض `android:testOnly="false"` في نسخ الإصدار مع قواعد R8/ProGuard والتحقق الآلي في CI.
- تنفيذ إثبات المفهوم الهندسي (`Spike`) لتعطيل الوضع الآمن (`DISALLOW_SAFE_BOOT`) وإغلاق المساحة الخاصة والملفات الإضافية (`API 26–35`) معزولاً داخل نكهة `fortress` فقط، وتجربته فعلياً على محاكي أندرويد (`API 29`).
- بناء النسخة الأولية من أداة `tools/hisn-provisioner` CLI بلغة Rust (أوامر `doctor` و`provision` و`verify`) مع تحليل صارم لمخرجات `dumpsys device_policy` وتدقيق أعلام CLI.
- تحصينات ما بعد المراجعة للمرحلة 0: كشف تراجع `bootCount` وفجوات الإقلاع في `CooldownEvaluator` + `AndroidMonotonicClockProvider`، وقواعد `dataExtractionRules` لمنع النقل المباشر (D2D) على API 31–35، واختبارات Robolectric عبر API 26/29/35، ومعالجة الفشل الجزئي وتحديث الحالة في `ON_RESUME` على `Dispatchers.IO`.
