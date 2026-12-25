# المعمارية التقنية لمشروع Linux Mobile

تطبيق **Linux Mobile** هو مضيف افتراضي حقيقي لنظام Android مبني بـ **Kotlin** و **C/C++ (Android NDK)** و **JNI** لتشغيل توزيعة **Linux ARM64/AArch64** كاملة ومستقلة عبر **QEMU System Emulation**، بدون Root وبدون PRoot وبدون Termux وبدون تطبيقات VNC خارجية.

---

## 1. نظرة عامة على المعمارية

```mermaid
flowchart TB
    subgraph AndroidUI["طبقة واجهة Android (Kotlin + Material 3)"]
        Dash["MainActivity (لوحة التحكم)"]
        Setup["SetupWizardActivity (الإعداد الأولي)"]
        Desk["DesktopActivity (عارض سطح المكتب المدمج)"]
        Set["SettingsActivity (إعدادات الموارد)"]
        Distro["DistrosActivity (إدارة التوزيعات)"]
        Files["FilesActivity (مشاركة الملفات)"]
        Logs["LogsActivity (سجلات QEMU)"]
    end

    subgraph Services["طبقة الخدمات والإدارة"]
        FGS["VmForegroundService (WakeLock + Thermal + TrimMemory)"]
        Repo["VmManager / DistroRepository / DiskManager"]
        ISO["CloudInitIsoBuilder (ISO-9660 cidata)"]
        RFB["RfbClient (بروتوكول VNC/RFB 3.8 مدمج)"]
    end

    subgraph Native["طبقة المحرك الأصلي (C++ / JNI / NDK)"]
        JNI["qemu_bridge.cpp (دورة الحياة + المراقبة)"]
        Args["qemu_args_builder.cpp (بناء أوامر QEMU)"]
        Probe["capability_probe.cpp (فحص العتاد وKVM)"]
        QMP["qmp_client.cpp (تحكم QMP JSON عبر Unix Socket)"]
    end

    subgraph Guest["عملية QEMU المستقلة (libqemu_system_aarch64.so)"]
        QEMU["qemu-system-aarch64 (TCG / KVM + VirtIO)"]
        SLIRP["libslirp (User Networking + NAT + DNS)"]
        VNC["مخدم VNC داخلي (127.0.0.1:5901)"]
        Linux["نواة Linux ARM64 + Ubuntu/Debian XFCE + قرص QCOW2"]
    end

    Dash --> Repo
    Setup --> Repo
    Setup --> ISO
    Desk --> RFB
    Repo --> FGS
    FGS --> JNI
    JNI --> Args
    JNI --> Probe
    JNI --> QMP
    JNI -- "execve() + pipe()" --> QEMU
    QMP -- "Unix Socket" --> QEMU
    RFB -- "TCP 127.0.0.1" --> VNC
    QEMU --> SLIRP
    QEMU --> VNC
    QEMU --> Linux
```

---

## 2. لماذا يعمل QEMU بدون Root على Android 10–15؟

تفرض سياسة **W^X / SELinux** في Android 10+ منع تنفيذ أي ملف ثنائي من مجلد بيانات التطبيق (`getFilesDir()`).
لذلك يعتمد Linux Mobile الحل الهندسي القياسي المتوافق مع Android:

1. تجميع `qemu-system-aarch64` و `qemu-img` مع مكتباتهما (`glib`, `pixman`, `libslirp`, `zlib`, `libffi`, `pcre2`) لمعمارية `arm64-v8a` باستخدام Android NDK مع محاذاة صفحات **16 KB** (`-Wl,-z,max-page-size=16384`) لدعم Android 15+.
2. تغليفهما ضمن `app/src/main/jniLibs/arm64-v8a/` بأسماء:
   - `libqemu_system_aarch64.so`
   - `libqemu_img.so`
3. تفعيل `android:extractNativeLibs="true"` ليضعهما النظام داخل `applicationInfo.nativeLibraryDir` بصلاحية تنفيذ قانونية تسمح باستدعاء `execve()` من داخل التطبيق بدون Root.
4. تمرير `LD_LIBRARY_PATH=<nativeLibraryDir>` ومجلد بيانات UEFI (`QEMU_EFI.fd`) عبر `execve()`.

> **قاعدة الشفافية:** إذا لم تكن ملفات `libqemu_system_aarch64.so` و `QEMU_EFI.fd` مضمنة في البناء، يكتشف التطبيق ذلك فعلياً عبر `EngineStatus.MISSING_QEMU_BINARY` ويعرض للمستخدم تعليمات البناء/التضمين ولا يقدّم أي تشغيل وهمي أو PRoot.

---

## 3. التسريع العتادي: KVM مقابل TCG

يقوم [`capability_probe.cpp`](../app/src/main/cpp/capability_probe.cpp) بالفحص الحقيقي عند كل تشغيل:

1. التحقق من وجود `/dev/kvm` (`access`).
2. محاولة فتح `/dev/kvm` بوضع القراءة والكتابة (`open(O_RDWR)`).
3. استدعاء `ioctl(fd, KVM_GET_API_VERSION, 0)` والتأكد من القيمة `12`.

- **الواقع على الهواتف غير المروتة (مثل Redmi Note 8 Pro / Begonia - Helio G90T):** لا يسمح Kernel Android الرسمي ولا SELinux للتطبيقات بفتح `/dev/kvm`. لذلك يكون **TCG متعدد الخيوط** (`-accel tcg,thread=multi,tb-size=256`) هو الوضع الافتراضي الواقعي.
- **تأثير الأداء:** المحاكاة البرمجية TCG أبطأ من الأداء العتادي الأصلي (عادة 4×–10× في إقلاع سطح المكتب وفتح المتصفح)، لذا يعرض التطبيق تنبيهاً واضحاً في الإعداد الأولي ولوحة التحكم ويضبط الإعدادات الافتراضية للتوازن بين السرعة والحرارة.
- عند توفر `/dev/kvm` فعلياً (Kernel مخصص + صلاحية وصول)، ينتقل التطبيق تلقائياً إلى `-accel kvm -cpu host`.

---

## 4. ملف ضبط الجهاز المرجعي: Redmi Note 8 Pro (Begonia)

| المكوّن | المواصفة | الإعداد الافتراضي في Linux Mobile |
|---|---|---|
| المعالج | MediaTek Helio G90T (2× A76 + 6× A55، ARM64) | `4` أنوية افتراضية (`-smp 4`) لترك أنوية لواجهة Android وتفادي الاختناق الحراري |
| الذاكرة | 6 GB أو 8 GB LPDDR4X | `1536 MB` على 6GB (أو `2048 MB` كحد موصى به)؛ السقف الآمن = 65% من الذاكرة المتاحة مع ترك هامش `1536 MB` لنظام Android |
| التخزين | UFS 2.1 | قرص افتراضي `qcow2` قابل للتوسعة (افتراضياً `16 GB` أو `24 GB`) |
| العرض | شاشة 1080×2340 | دقة افتراضية للضيف `1024×768` أو `1280×720` لخفض حمل TCG والبطارية |
| ذاكرة الترجمة TCG | — | `tb-size=256` (أو `128` على أجهزة ≤ 4GB) |

---

## 5. إدارة الشبكة والملفات بدون Root

### الإنترنت (SLIRP User Networking)
يُشغَّل QEMU مع:
```text
-netdev user,id=net0,ipv4=on,dns=10.0.2.3,hostfwd=tcp:127.0.0.1:2222-:22
-device virtio-net-pci,netdev=net0
```
- يوفّر إنترنت فعلياً للضيف عبر Wi-Fi أو بيانات الهاتف دون `CAP_NET_ADMIN` أو `TUN/TAP`.
- ملاحظة تقنية: حزم ICMP (`ping`) قد تكون مقيّدة في مآخذ Android غير المميزة، بينما يعمل **TCP/UDP/HTTP/HTTPS/DNS/APT/SSH** بصورة طبيعية.

### مشاركة الملفات (Android ↔ Linux)
1. **مجلد مشترك (`shared/`) عبر VirtIO-9p أو VVFAT:** يُمكن للمستخدم استيراد الملفات عبر Android SAF إلى المجلد المشترك وتصدير الملفات منه إلى الهاتف.
   - في وضع VVFAT (`fat:rw:<dir>`) لا يُنصح بالكتابة المتزامنة أثناء تشغيل النظام؛ لذلك يُحدّث التطبيق التحذير بوضوح.
2. **SFTP/SCP عبر `127.0.0.1:2222`:** خيار آمن للمزامنة الحية أثناء تشغيل Linux دون إيقاف الآلة الافتراضية.

---

## 6. الإقلاع التلقائي لتوزيعات Ubuntu و Debian ARM64 XFCE

يعتمد المشروع صوراً رسمية مع تحقق **SHA-256**:
- **Ubuntu 24.04 LTS ARM64 Cloud Image** (`ubuntu-24.04-server-cloudimg-arm64.img`)
- **Debian 12 Bookworm ARM64 Generic Cloud Image** (`debian-12-generic-arm64.qcow2`)

لتحويل صورة السحابة الرسمية إلى سطح مكتب **XFCE كامل** بدون كمبيوتر، يحتوي التطبيق على مولّد حقيقي لصورة ISO-9660 ([`CloudInitIsoBuilder.kt`](../app/src/main/java/org/linuxmobile/core/distro/CloudInitIsoBuilder.kt)) ينشئ قرص `cidata` محلياً يحتوي `meta-data` و `user-data` لتثبيت:
- `xfce4`, `xfce4-goodies`, `xorg`, `lightdm`, `dbus-x11`
- `xfce4-terminal`, `thunar`, `mousepad`
- `chromium` أو `firefox-esr`
- `python3`, `python3-pip`, `git`, `curl`, `openssh-server`, `spice-vdagent`

---

## 7. الحماية من تلف القرص الافتراضي واستهلاك الطاقة

- **إيقاف آمن:** يرسل التطبيق أمر QMP `system_powerdown` أولاً، وينتظر إغلاق نواة Linux النظيف قبل أي إيقاف قسري.
- **مراقبة `onTrimMemory`:** عند `TRIM_MEMORY_RUNNING_CRITICAL` يُسجّل تحذير فوري، وإذا كان الخيار مفعلاً يوقف التطبيق الآلة الافتراضية مؤقتاً عبر QMP `stop` ويخفف الضغط لتجنب قتل `lmkd` المفاجئ للعملية وتلف بيانات `qcow2`.
- **الحرارة:** يراقب `PowerManager.ThermalStatusListener` (API 29+) وقراءات مناطق الحرارة، وينبه المستخدم عند `THERMAL_STATUS_SEVERE` أو يوقف الآلة مؤقتاً لحماية الهاتف.
- **WakeLock:** يُحتفظ بـ `PARTIAL_WAKE_LOCK` فقط أثناء حالة التشغيل الفعلي (`RUNNING`/`STARTING`) ويُحرَّر فوراً عند الإيقاف أو الإيقاف المؤقت.
- **استعادة الحالة:** تُحفظ حالة `pid` و `qmp.sock` في ملف حالة، وعند إعادة فتح التطبيق يتحقق المحرك من بقاء العملية الحقيقية (`kill(pid, 0)`) ولا يحذف أي قرص افتراضي تلقائياً أبداً.

---

## 8. هيكل الوحدات البرمجية

```text
linux-mobile/
├── docs/
│   ├── ARCHITECTURE.md       # هذا المستند
│   ├── BUILD_GUIDE.md        # خطوات بناء QEMU وAPK
│   └── TEST_REPORT.md        # تقرير الاختبارات الصريح
├── native/
│   ├── build-deps-android.sh # تجميع اعتماديات QEMU لـ arm64-v8a
│   └── build-qemu-android.sh # تجميع qemu-system-aarch64 و qemu-img و QEMU_EFI.fd
├── scripts/
│   ├── prepare_ubuntu_arm64_xfce.sh
│   ├── prepare_debian_arm64_xfce.sh
│   └── qemu_test_boot.sh
├── .github/workflows/
│   ├── build-qemu-android.yml
│   └── build-apk.yml
├── app/
│   └── src/main/
│       ├── cpp/              # محرك C++/JNI الأصلي + بروتوكول QMP + RFB
│       ├── java/org/linuxmobile/
│       │   ├── core/
│       │   │   ├── model/    # نماذج البيانات والإعدادات والحالات
│       │   │   ├── vm/       # VmManager وقياس الموارد وQMP
│       │   │   ├── vnc/      # عميل RFB 3.8 مدمج وخريطة المفاتيح
│       │   │   ├── distro/   # كتالوج التوزيعات والتحميل وSHA-256 وCloudInitIsoBuilder
│       │   │   ├── storage/  # إدارة الأقراص الافتراضية ومشاركة الملفات
│       │   │   └── util/     # السجلات وقراءة عتاد Android
│       │   ├── service/      # VmForegroundService
│       │   └── ui/           # الشاشات والأنشطة (Dashboard, Setup, Desktop, ...)
│       └── res/              # الواجهات، العربية/الإنجليزية، الأيقونة المتجهة
└── tests/native/             # اختبارات وحدة C++ قابلة للتشغيل محلياً
```

---

## 9. التراخيص والامتثال

- شيفرة تطبيق **Linux Mobile** الأصلية: **Apache License 2.0**.
- **QEMU**: **GPLv2** (يُستدعى كعملية منفصلة عبر `execve` والتواصل عبر QMP/VNC، ويُرفق رابط المصدر وتعليمات إعادة البناء والتعديلات).
- **GLib / libslirp / Pixman / libffi**: **LGPLv2.1+** / **BSD-3-Clause** / **MIT**.
- **EDK2 / AAVMF (`QEMU_EFI.fd`)**: **BSD-2-Clause-Patent**.
- تُعرض إشعارات التراخيص الكاملة داخل شاشة التراخيص في التطبيق وفي ملف `NOTICE`.
