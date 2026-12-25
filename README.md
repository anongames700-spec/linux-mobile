# Linux Mobile

تطبيق Android حقيقي (**Kotlin + C/C++ + Android NDK + JNI + Foreground Service**) لتشغيل نظام **Linux ARM64/AArch64** كامل مع سطح مكتب **XFCE** عبر **QEMU System Emulation**، بدون Root، وبدون PRoot، وبدون Termux، وبدون تطبيقات VNC خارجية.

> **ملاحظة الشفافية:** التزاماً بالقواعد الصارمة للمشروع، هذه البيئة السحابية معزولة عن الإنترنت ولا تحتوي Android NDK أو هاتف Android متصل؛ لذلك تم بناء المشروع الكامل واختبار المحرك الأصلي والموارد محلياً، مع تجهيز مسارات **GitHub Actions** السحابية لإنتاج APK النهائي المتضمن لـ `qemu-system-aarch64` دون الحاجة لجهاز كمبيوتر. راجع [`docs/TEST_REPORT.md`](docs/TEST_REPORT.md).

## المستندات الرئيسية

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): المعمارية التقنية، KVM مقابل TCG، ملف ضبط Redmi Note 8 Pro (Begonia)، الشبكة، ومشاركة الملفات.
- [`docs/BUILD_GUIDE.md`](docs/BUILD_GUIDE.md): خطوات إنتاج APK عبر GitHub Actions أو محلياً، وطريقة إعداد Ubuntu/Debian ARM64 XFCE.
- [`docs/TEST_REPORT.md`](docs/TEST_REPORT.md): نتائج الاختبارات الفعلية المنفذة وما تبقّى للتنفيذ على الهاتف الحقيقي.
- [`NOTICE`](NOTICE) و [`LICENSE`](LICENSE): التراخيص وإشعارات الامتثال لـ QEMU (GPLv2) و GLib (LGPLv2.1) و libslirp و Pixman.

## خطوات إنتاج APK عبر GitHub

1. ارفع مجلد `linux-mobile` إلى مستودع GitHub.
2. شغّل مسار **Actions → Build QEMU AArch64 for Android (arm64-v8a)**.
3. شغّل مسار **Actions → Build Linux Mobile APK** ومرّر رقم تشغيل بناء QEMU في `include_qemu_run_id`.
4. نزّل ملف `app-debug.apk` من Artifacts وثبّته على هاتفك.
