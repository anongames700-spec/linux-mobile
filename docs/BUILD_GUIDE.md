# دليل البناء والتشغيل — Linux Mobile

## 1. البناء السحابي بدون كمبيوتر (GitHub Actions)

يمكنك إنتاج ملف APK حقيقي بالكامل عبر GitHub دون الحاجة لجهاز كمبيوتر:

1. ارفع هذا المستودع إلى GitHub.
2. افتح تبويب **Actions** ثم شغّل مسار **Build QEMU AArch64 for Android (arm64-v8a)** وانتظر اكتماله (ينتج `libqemu_system_aarch64.so` و `libqemu_img.so` و `QEMU_EFI.fd`).
3. انسخ رقم التشغيل (**Run ID**) لمسار بناء QEMU.
4. شغّل مسار **Build Linux Mobile APK** ومرّر رقم التشغيل في حقل `include_qemu_run_id`.
5. نزّل الحزمة الناتجة `LinuxMobile-arm64-v8a-debug-apk` وثبّت ملف `.apk` على هاتف ARM64 (مثل Redmi Note 8 Pro).

> ملاحظة: إذا شغّلت `Build Linux Mobile APK` دون تمرير `include_qemu_run_id` سيُبنى التطبيق كاملاً مع مكتبة JNI والواجهات، لكنه سيعرض بوضوح تنبيه `MISSING_QEMU_BINARY` عند الضغط على تشغيل Linux حتى يتم تضمين QEMU.

---

## 2. البناء المحلي (Linux / macOS مع Android NDK r27c)

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk-r27c
bash native/build-deps-android.sh
bash native/build-qemu-android.sh
gradle assembleDebug
```

الناتج: `app/build/outputs/apk/debug/app-debug.apk`.

---

## 3. إعداد نظام Ubuntu أو Debian ARM64 XFCE

### الطريقة التلقائية من داخل الهاتف
1. افتح التطبيق ← **معالج الإعداد الأولي**.
2. اختر **Ubuntu 24.04 LTS ARM64 — XFCE** أو **Debian 12 ARM64 — XFCE**.
3. اضغط **تنزيل التوزيعة الرسمية والتحقق بـ SHA-256**.
4. ينشئ التطبيق تلقائياً قرص `seed.iso` (`cidata`) لتثبيت سطح مكتب **XFCE4**، مدير الملفات **Thunar**، الطرفية، المتصفح، **Python** و**Git** عند أول إقلاع.
5. بيانات الدخول الافتراضية: المستخدم `linux` — كلمة المرور `linux`.

### الطريقة اليدوية على خادم/حاسوب
```bash
bash scripts/prepare_ubuntu_arm64_xfce.sh ./images/ubuntu
# أو Debian:
bash scripts/prepare_debian_arm64_xfce.sh ./images/debian
# اختبار الإقلاع بـ QEMU:
bash scripts/qemu_test_boot.sh ./images/ubuntu/noble-server-cloudimg-arm64.img ./images/ubuntu/seed.iso
```

---

## 4. تشغيل اختبارات الوحدة الأصلية (C++)

```bash
cmake -S tests/native -B tests/native/build
cmake --build tests/native/build
ctest --test-dir tests/native/build --output-on-failure
```
