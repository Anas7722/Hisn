# حِصن (Hisn)

منظومة حماية وتعافٍ محلية بالكامل (**Local-First, Zero-Cloud**) مخصّصة حصراً لأجهزة **Android 8.0 إلى Android 15 (`API 26–35`)**، تهدف إلى حماية المستخدم من المحتوى المحرم وغير المحتشم عبر طبقات تقنية وسلوكية وإيمانية دون المساس بخصوصيته أو ستره.

## الوثائق المرجعية
- [قواعد عمل وكلاء الذكاء الاصطناعي (AGENTS.md)](AGENTS.md)
- [نظرة عامة على المشروع](docs/OVERVIEW.md)
- [وثيقة متطلبات المنتج (PRD)](docs/PRD.md)
- [البنية المعمارية (ARCHITECTURE)](docs/ARCHITECTURE.md)
- [سجل القرارات المعمارية (ADR)](docs/adr/ADR.md)
- [خطة المراحل وشروط النجاح (ROADMAP)](docs/ROADMAP.md)
- [مصفوفة المقارنة المرجعية (PARITY)](docs/PARITY.md)
- [سجل التغييرات (CHANGELOG)](CHANGELOG.md)

## النطاق التقني الحصري
- **المنصة:** Android Native (Kotlin + Jetpack Compose) — `minSdk = 26`, `targetSdk = 35`
- **النسخ (`Build Flavors`):**
  - `standard`: النسخة القياسية
  - `fortress`: النسخة الحصينة (`Device Owner` معزول داخل نكهة `fortress` فقط)
- **أداة التفعيل:** `tools/hisn-provisioner` (Rust CLI)
