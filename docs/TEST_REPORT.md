# تقرير الاختبارات والتحقق الصريح — Linux Mobile

يوضح هذا التقرير بدقة وشفافية ما تم اختباره فعلياً وما لم يتم اختباره داخل بيئة التطوير الحالية (Linux x86_64 معزولة عن الإنترنت وبدون Android NDK أو هاتف Android متصل).

---

## 1. الاختبارات التي نُفذت ونجحت فعلياً ✅

| الاختبار | الأداة / الأمر | النتيجة |
|---|---|---|
| فحص العتاد الحقيقي وقراءة `/proc/meminfo` و`sysconf` و`/dev/kvm` و`statvfs` | `ctest` (`test_core`) | ✅ نجح (`arch=x86_64 cores=4 ram=16010MB recRam=2048MB maxSafe=4096MB kvm=no`) |
| ضبط موارد Redmi Note 8 Pro (Begonia 6GB / 8 أنوية) والهواتف المحدودة (3GB) | `ctest` (`test_begonia_and_low_ram_profiles`) | ✅ نجح (تحديد RAM الآمن `1536 MB` وCPU `4` وTB `256 MB`) |
| بناء أوامر `qemu-system-aarch64` (TCG / KVM / VirtIO / SLIRP / VNC / 9p / VVFAT / QMP) ورفض الإعدادات الخاطئة | `ctest` (`test_qemu_args_tcg_and_kvm`) | ✅ نجح |
| بروتوكول QMP JSON + اختبار **خادم Unix Socket فعلي** (greeting + `qmp_capabilities` + تخطي الأحداث + قراءة الحالة) | `ctest` (`test_qmp_helpers_and_live_socket`) | ✅ نجح |
| قراءة إحصائيات `/proc/<pid>` الحقيقية + فحص ترويسات `QCOW2 v3` و`ISO-9660` (`CD001`) | `ctest` (`test_process_stats_and_disk_inspection`) | ✅ نجح |
| تدقيق صارم للمحرك الأصلي C++17 بـ `-Wall -Wextra -Werror` | `clang++ 18.1.3` | ✅ نجح (0 تحذيرات / 0 أخطاء في الوحدات الأربع) |
| مطابقة جميع دوال `NativeVmBridge.kt` مع رموز JNI في `qemu_bridge.cpp` | فحص آلي Python | ✅ نجح (11 / 11 مطابقة) |
| فحص جميع ملفات XML (`AndroidManifest.xml` + `res/**/*.xml`) | `xml.etree.ElementTree` | ✅ نجح (18 / 18) |
| تجميع موارد Android الفعلية (الأيقونات المتجهة، الواجهات، السمات، النصوص العربية) | Android SDK `build-tools/35.0.0/aapt2 compile` | ✅ نجح (نتج `resources.zip` بحجم 87 KB بدون أخطاء) |
| مطابقة جميع معرفات ViewBinding (`binding.*`) و`R.string` و`R.color` و`R.drawable` عبر جميع الأنشطة الثمانية | فحص آلي Python | ✅ نجح (0 معرفات مفقودة) |
| فحص الصياغة النحوية لجميع سكربتات البناء والتوزيعات | `bash -n` | ✅ نجح (5 / 5) |

---

## 2. الاختبارات الإلزامية التي لم تُنفّذ بعد داخل هذه البيئة ⚠️

هذه المهام **غير مكتملة داخل هذه الجلسة** للأسباب التقنية التالية فقط:

| المهمة / الاختبار | السبب التقني الدقيق | الحل الواقعي الجاهز |
|---|---|---|
| تجميع `qemu-system-aarch64` و `qemu-img` لمعمارية Android `arm64-v8a` | البيئة الحالية لا تحتوي Android NDK ولا يوجد اتصال إنترنت لتنزيل مصادر QEMU/GLib/libslirp | شغّل مسار GitHub Actions الجاهز: `.github/workflows/build-qemu-android.yml` |
| تجميع ملف APK النهائي (`assembleDebug`) وتشغيل `CloudInitAndKeysymTest` | البيئة معزولة عن الإنترنت ولا تحتوي كاش Gradle/Maven/Kotlin أو Android NDK | شغّل مسار GitHub Actions الجاهز: `.github/workflows/build-apk.yml` (مع `include_qemu_run_id`) |
| تثبيت APK على Redmi Note 8 Pro (Android ARM64) | لا يوجد هاتف Android ARM64 متصل عبر `adb` داخل الحاوية السحابية | نزّل APK من Actions وثبّته على الهاتف |
| إقلاع نواة Ubuntu/Debian ARM64 والوصول لشاشة الدخول وسطح مكتب XFCE | يتطلب `qemu-system-aarch64` وملف صورة Ubuntu/Debian ARM64 | جاهز عبر `scripts/prepare_ubuntu_arm64_xfce.sh` و`scripts/qemu_test_boot.sh` ومن داخل معالج الإعداد في التطبيق |
| اختبار الطرفية وAPT والإنترنت وحفظ الملفات بعد إعادة التشغيل ونقص الذاكرة على الهاتف | يعتمد على تثبيت APK وإقلاع الصورة على الجهاز | اتبع قائمة التحقق الميدانية في القسم 3 |

---

## 3. قائمة التحقق الميدانية بعد إنتاج APK

1. تثبيت `app-debug.apk` على Redmi Note 8 Pro (Begonia).
2. فتح معالج الإعداد والتأكد من قراءة RAM الفعلية وعدد الأنوية وحالة `/dev/kvm`.
3. تنزيل Ubuntu 24.04 ARM64 والتحقق من SHA-256 وإنشاء `seed.iso`.
4. تشغيل الآلة الافتراضية ومراقبة `LogsActivity` و`serial_console.log`.
5. فتح سطح المكتب المدمج (VNC/RFB 3.8) والتحقق من دخول XFCE.
6. فتح الطرفية وتشغيل `uname -m && free -h && sudo apt update && sudo apt install -y htop`.
7. إنشاء ملف داخل `/home/linux/` ثم إيقاف التطبيق وإعادة تشغيل Linux والتحقق من بقاء الملف.
8. اختبار الإنترنت (`curl -I https://ubuntu.com` — مع العلم أن ICMP `ping` قد يكون مقيداً في SLIRP غير المروت).
9. اختبار الإيقاف المؤقت عند ضغط الذاكرة أو الحرارة (`VmForegroundService`).
