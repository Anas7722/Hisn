# سجل التغييرات (Changelog)

تُوثَّق في هذا الملف كافة التغييرات الجوهرية في مشروع **حِصن (Hisn)** وفق معيار [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### المرحلة 0 — التأسيس وإثبات المفهوم الهندسي (Foundation & Spikes)
- تنظيم وثائق المشروع المرجعية (`AGENTS.md`, `docs/PRD.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`, `docs/PARITY.md`, `docs/OVERVIEW.md`, `docs/adr/ADR.md`).
- إضافة `.gitignore` وسكربت التحقق من سلامة الوثائق والروابط النسبية ومنع ساعة النظام في `:core-engine` ومسار CI موجه لأندرويد.
- تأسيس هيكل مشروع أندرويد متعدد الوحدات (`:app`, `:core-engine`, `:core-data`, `:vision-shield`, `:recovery-domain`) مع ضبط `minSdk = 26` و`targetSdk = 35` ونكهتي `standard` و`fortress` وفرض `android:testOnly="false"` في نسخ الإصدار مع قواعد R8 لـ `HisnDeviceAdminReceiver` وبناء `Release` في CI، ومنع النسخ والنقل المباشر (`dataExtractionRules` + `fullBackupContent`).
- تحصين `CooldownEvaluator` ضد تراجع `bootCount` وفجوات الإقلاع المتعددة وتجاوز `Long` مع إضافة `AndroidMonotonicClockProvider`.
- تنفيذ إثبات المفهوم الهندسي (`Spike`) لتعطيل الوضع الآمن (`DISALLOW_SAFE_BOOT`) وإغلاق الملفات الإضافية والمساحة الخاصة (`no_add_user` + `no_add_managed_profile` على API 26–35 + `no_add_private_profile` على API 35) معزولاً داخل نكهة `fortress` فقط، مع معالجة الفشل الجزئي وتحديث الواجهة عند `ON_RESUME` وتنفيذ Binder IPC على `Dispatchers.IO` واختبارات Robolectric عبر API 26 و29 و35.
- بناء وتحصين أداة `tools/hisn-provisioner` CLI بلغة Rust (تحليل صارم لـ `dumpsys device_policy` بلا إيجابيات كاذبة، رفض الأعلام المجهولة والمكررة، كشف الفشل الصامت لـ `dpm` على API 26–28، و12 اختبار وحدة).
