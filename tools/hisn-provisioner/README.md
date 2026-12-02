# Hisn Provisioner CLI (`tools/hisn-provisioner`)

أداة سطر أوامر بلغة **Rust** (وفق `ADR-007`) لتفعيل **الوضع الحصين (`Fortress Mode` / `Device Owner`)** لمرة واحدة عبر ADB على أجهزة أندرويد **8.0 إلى 15 (`API 26–35`)**.

## الأوامر
```bash
# فحص اتصال ADB وملاءمة الجهاز (API 26-35) وحالة الحماية
cargo run --manifest-path tools/hisn-provisioner/Cargo.toml -- doctor

# محاكاة التفعيل دون تعديل الجهاز
cargo run --manifest-path tools/hisn-provisioner/Cargo.toml -- provision --apk app-fortress-debug.apk --dry-run

# تثبيت حزمة fortress وتفعيل Device Owner
cargo run --manifest-path tools/hisn-provisioner/Cargo.toml -- provision --apk app-fortress-debug.apk

# التحقق من تفعيل Device Owner وقفل الوضع الآمن والمساحة الخاصة
cargo run --manifest-path tools/hisn-provisioner/Cargo.toml -- verify
```
