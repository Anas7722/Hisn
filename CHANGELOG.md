# سجل التغييرات (Changelog)

تُوثَّق في هذا الملف كافة التغييرات الجوهرية في مشروع **حِصن (Hisn)** وفق معيار [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### تحصينات ما بعد المراجعة للمرحلتين 0 و1 (Pre-Release Hardening)
- تحصين `CooldownLockManager` بتشفير `AES-256-GCM` عبر `Android Keystore` مع `.commit()` والفشل المغلق، وإصلاح تصفير `missedBootGaps`، وإضافة التحقق الصامت من `NTP` (`SntpTimeVerifier`)، ومنع مسح علامة التلاعب، واستكمال `isFullPhase1Hardened` وكاشف التلاعب `TamperDetector` + `HisnBootCompletedReceiver` (PR #17).
- إصلاح محرك `Local VPN` (`HisnVpnService`) لتوجيه شامل (`0.0.0.0/0` و`::/0`) مع فحص `TLS SNI` وحجب `DoT (853)` و`DoH` بالـ IP بدون MITM، ومعالجة DNS متزامنة مع خوادم احتياطية، وضبط `android:exported="true"` وإيقاف آمن من الخلفية، وتوسيع `SafeSearch` للنطاقات الإقليمية وحل CNAME الديناميكي (PR #18).
- ربط بوابة `CooldownLockManager` فعلياً بأزرار إيقاف الحماية في `ShieldViewModel` (`MVI / StateFlow`)، وتنفيذ تعليق التطبيقات في `ScheduledLockdownEngine` وربط مستشعر الخطوات في الإنقاذ 90 ثانية وإصلاح `GrayscaleModeEngine` للوضع القياسي (PR #19).
- تحصين `tools/hisn-provisioner` (دعم `Global/Local restrictions` و`=false` في `dumpsys`، قابلية إعادة التشغيل، ومنح `WRITE_SECURE_SETTINGS` عبر `pm grant`) وتقوية فحوصات CI (`aapt2` لـ `testOnly="false"` وLint شامل) و`verify_repo_docs.py` ونقل قاعدة R8 إلى `core-engine/src/fortress/consumer-rules.pro`.

### المرحلة 1 — النسخة الأولية الصلبة: الدرع ومؤقت التبريد (MVP — The Shield)
- استكمال كافة سياسات `Fortress Mode` المتوافقة مع Android 8.0–15 (`API 26–35`): إغلاق الوضع الآمن (`DISALLOW_SAFE_BOOT`)، منع الحذف (`setUninstallBlocked`)، فرض `Always-On VPN + Lockdown` (مع بديل `API 26–28`)، منع تعديل الوقت (`DISALLOW_CONFIG_DATE_TIME`)، منع `USB Debugging` والمصادر غير المعروفة وعزل الملفات و`Private Space`، وإضافة كاشف التلاعب `TamperDetector` بإشارات عديمة المعرفة (`Zero-Knowledge`) (#11).
- تنفيذ محرك مؤقت التبريد الدائم `CooldownLockManager` (24–72 ساعة) المعتمد حصراً على الساعة التصاعدية (`elapsedRealtime` + `BOOT_COUNT`) دون أي ساعة نظام (`No Wall-Clock Locks`) مع حفظ محلي ومقاومة تقديم الساعة وإعادة التشغيل والعمل بدون إنترنت (#12).
- بناء محرك الشبكة المحلي `HisnVpnService` (`Local VPN` بـ `FOREGROUND_SERVICE_SPECIAL_USE`) لتصفية `DNS` و`TLS SNI` (دون `MITM` نهائياً) مع فرض `SafeSearch` وحجب النطاقات المحرمة و`DoH` الالتفافي بزمن استجابة محلي `< 15ms` (#13).
- تنفيذ قفل النوافذ المظلمة `ScheduledLockdownEngine` (افتراضياً `23:30–05:30` مع قائمة الاستثناءات الضرورية) وبروتوكول الإنقاذ الفوري 90 ثانية `EmergencyRescueProtocol` في `:recovery-domain` النقي (تنفس 4-7-8 و40 خطوة) (#14).
- إدراج الدرع البصري — خيار الوضع الرمادي الشامل بدون إنترنت `GrayscaleModeEngine` في `:vision-shield` لكافة التطبيقات (`AllApps` / `ExcludePackages`) مع تفعيل `Daltonizer` النظامي في `Fortress Mode` وخيار التوافق القياسي في `Standard Mode` (#15).
- ربط كافة ميزات المرحلة 1 بواجهة Jetpack Compose RTL عربية/إنجليزية في `:app` (دون استدعاء مباشر لـ `DevicePolicyManager` أو `VpnService`) وتجربتها عملياً على محاكي أندرويد `API 29` بصلاحية `Device Owner`.

### المرحلة 0 — التأسيس وإثبات المفهوم الهندسي (Foundation & Spikes)
- تنظيم وثائق المشروع المرجعية (`AGENTS.md`, `docs/PRD.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`, `docs/PARITY.md`, `docs/OVERVIEW.md`, `docs/adr/ADR.md`).
- إضافة `.gitignore` وسكربت التحقق من سلامة الوثائق والروابط وثوابت الكود (`scripts/verify_repo_docs.py`) ومسار CI موجه لأندرويد.
- تأسيس هيكل مشروع أندرويد متعدد الوحدات (`:app`, `:core-engine`, `:core-data`, `:vision-shield`, `:recovery-domain`) مع ضبط `minSdk = 26` و`targetSdk = 35` ونكهتي `standard` و`fortress` وفرض `android:testOnly="false"` في نسخ الإصدار مع قواعد R8/ProGuard والتحقق الآلي في CI.
- تنفيذ إثبات المفهوم الهندسي (`Spike`) لتعطيل الوضع الآمن (`DISALLOW_SAFE_BOOT`) وإغلاق المساحة الخاصة والملفات الإضافية (`API 26–35`) معزولاً داخل نكهة `fortress` فقط، وتجربته فعلياً على محاكي أندرويد (`API 29`).
- بناء النسخة الأولية من أداة `tools/hisn-provisioner` CLI بلغة Rust (أوامر `doctor` و`provision` و`verify`) مع تحليل صارم لمخرجات `dumpsys device_policy` وتدقيق أعلام CLI.
- تحصينات ما بعد المراجعة للمرحلة 0: كشف تراجع `bootCount` وفجوات الإقلاع في `CooldownEvaluator` + `AndroidMonotonicClockProvider`، وقواعد `dataExtractionRules` لمنع النقل المباشر (D2D) على API 31–35، واختبارات Robolectric عبر API 26/29/35، ومعالجة الفشل الجزئي وتحديث الحالة في `ON_RESUME` على `Dispatchers.IO`.
