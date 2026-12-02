# سجل التغييرات (Changelog)

تُوثَّق في هذا الملف كافة التغييرات الجوهرية في مشروع **حِصن (Hisn)** وفق معيار [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### المرحلة 0 — التأسيس وإثبات المفهوم الهندسي (Foundation & Spikes)
- تنظيم وثائق المشروع المرجعية (`AGENTS.md`, `docs/PRD.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`, `docs/PARITY.md`, `docs/OVERVIEW.md`, `docs/adr/ADR.md`).
- إضافة `.gitignore` وسكربت التحقق من سلامة الوثائق ومسار CI على `Ubuntu` و`Windows`.
- تأسيس هيكل مشروع أندرويد متعدد الوحدات (`:app`, `:core-engine`, `:core-data`, `:vision-shield`, `:recovery-domain`) مع ضبط `minSdk = 26` و`targetSdk = 35` ونكهتي `standard` و`fortress` وفرض `android:testOnly="false"` في نسخ الإصدار، مع اختبارات الوحدة وAndroid Lint وCI على `Ubuntu` و`Windows`.
- تنفيذ إثبات المفهوم الهندسي (`Spike`) لتعطيل الوضع الآمن (`DISALLOW_SAFE_BOOT`) وإغلاق المساحة الخاصة (`DISALLOW_ADD_PRIVATE_PROFILE` على API 35 مع بديل API 26–34) معزولاً داخل نكهة `fortress` فقط، وتجربته فعلياً على جهاز أندرويد (API 29).
- بناء النسخة الأولية من أداة `tools/hisn-provisioner` CLI بلغة Rust (أوامر `doctor` و`provision` و`verify`) مع اختبارات وحدة وتكامل وCI على `Ubuntu` و`Windows`.
