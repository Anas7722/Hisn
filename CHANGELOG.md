# سجل التغييرات (Changelog)

تُوثَّق في هذا الملف كافة التغييرات الجوهرية في مشروع **حِصن (Hisn)** وفق معيار [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### المرحلة 0 — التأسيس وإثبات المفهوم الهندسي (Foundation & Spikes)
- تنظيم وثائق المشروع المرجعية (`AGENTS.md`, `docs/PRD.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`, `docs/PARITY.md`, `docs/OVERVIEW.md`, `docs/adr/ADR.md`).
- إضافة `.gitignore` وسكربت التحقق من سلامة الوثائق والروابط وثوابت الكود (`scripts/verify_repo_docs.py`) ومسار CI موجه لأندرويد.
- تأسيس هيكل مشروع أندرويد متعدد الوحدات (`:app`, `:core-engine`, `:core-data`, `:vision-shield`, `:recovery-domain`) مع ضبط `minSdk = 26` و`targetSdk = 35` ونكهتي `standard` و`fortress` وفرض `android:testOnly="false"` في نسخ الإصدار مع قواعد R8/ProGuard والتحقق الآلي في CI.
- تنفيذ إثبات المفهوم الهندسي (`Spike`) لتعطيل الوضع الآمن (`DISALLOW_SAFE_BOOT`) وإغلاق المساحة الخاصة والملفات الإضافية (`API 26–35`) معزولاً داخل نكهة `fortress` فقط، وتجربته فعلياً على محاكي أندرويد (`API 29`).
- بناء النسخة الأولية من أداة `tools/hisn-provisioner` CLI بلغة Rust (أوامر `doctor` و`provision` و`verify`) مع تحليل صارم لمخرجات `dumpsys device_policy` وتدقيق أعلام CLI.
- تحصينات ما بعد المراجعة للمرحلة 0: كشف تراجع `bootCount` وفجوات الإقلاع في `CooldownEvaluator` + `AndroidMonotonicClockProvider`، وقواعد `dataExtractionRules` لمنع النقل المباشر (D2D) على API 31–35، واختبارات Robolectric عبر API 26/29/35، ومعالجة الفشل الجزئي وتحديث الحالة في `ON_RESUME` على `Dispatchers.IO`.
