package org.linuxmobile.ui.licenses

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.linuxmobile.databinding.ActivityLicensesBinding

class LicensesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLicensesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLicensesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tvLicenses.text = buildString {
            appendLine("Linux Mobile Application")
            appendLine("License: Apache License 2.0")
            appendLine()
            appendLine("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            appendLine("مكوّنات الطرف الثالث والتراخيص")
            appendLine("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━")
            appendLine()
            appendLine("1. QEMU (qemu-system-aarch64, qemu-img)")
            appendLine("   License: GNU General Public License v2.0 (GPL-2.0-only)")
            appendLine("   Source:  https://www.qemu.org/download/")
            appendLine("   Note:    يُشغَّل QEMU كعملية منفصلة داخل nativeLibraryDir")
            appendLine("            ويتواصل عبر QMP/VNC IPC. سكربتات البناء والتعديلات")
            appendLine("            متوفرة داخل مجلد native/ في المستودع.")
            appendLine()
            appendLine("2. GLib")
            appendLine("   License: LGPL-2.1-or-later")
            appendLine("   Source:  https://gitlab.gnome.org/GNOME/glib")
            appendLine()
            appendLine("3. Pixman")
            appendLine("   License: MIT License")
            appendLine("   Source:  https://www.pixman.org/")
            appendLine()
            appendLine("4. libslirp")
            appendLine("   License: BSD-3-Clause")
            appendLine("   Source:  https://gitlab.freedesktop.org/slirp/libslirp")
            appendLine()
            appendLine("5. EDK2 / ArmVirtQemu (QEMU_EFI.fd)")
            appendLine("   License: BSD-2-Clause-Patent")
            appendLine("   Source:  https://github.com/tianocore/edk2")
            appendLine()
            appendLine("6. zlib / PCRE2 / libffi")
            appendLine("   zlib License / BSD-3-Clause / MIT License")
            appendLine()
            appendLine("7. توزيعات Linux (تُنزَّل اختيارياً من مصادرها الرسمية)")
            appendLine("   • Ubuntu ARM64 — Canonical Ltd.")
            appendLine("   • Debian ARM64 — Debian Project")
        }

        binding.btnLicensesBack.setOnClickListener { finish() }
    }
}
