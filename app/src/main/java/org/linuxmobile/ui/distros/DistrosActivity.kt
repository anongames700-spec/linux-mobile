package org.linuxmobile.ui.distros

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import org.linuxmobile.R
import org.linuxmobile.core.model.InstalledDistro
import org.linuxmobile.core.model.VmState
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivityDistrosBinding
import org.linuxmobile.ui.setup.SetupWizardActivity
import java.io.File

class DistrosActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDistrosBinding
    private lateinit var vmManager: VmManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDistrosBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        binding.btnAddDistro.setOnClickListener {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        }
        binding.btnDistrosBack.setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        renderDistros()
    }

    private fun renderDistros() {
        binding.containerDistros.removeAllViews()
        val caps = vmManager.preferences.probeDeviceCapabilities()
        val cfg = vmManager.preferences.loadVmConfig(caps)
        val distros = vmManager.diskManager.listInstalledDistros()

        if (distros.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد توزيعات مثبتة بعد.\nاضغط الزر بالأسفل لتنزيل Ubuntu/Debian ARM64 أو استيراد صورة."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(16, 32, 16, 32)
            }
            binding.containerDistros.addView(empty)
            return
        }

        for (d in distros) {
            val isActive = d.id == cfg.activeDistroId || (cfg.activeDistroId.isEmpty() && d == distros.first())
            val card = MaterialCardView(this).apply {
                radius = 24f
                setCardBackgroundColor(Color.parseColor("#1E293B"))
                strokeColor = if (isActive) Color.parseColor("#38BDF8") else Color.parseColor("#334155")
                strokeWidth = if (isActive) 3 else 1
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 20 }
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(28, 24, 28, 20)
            }

            val title = TextView(this).apply {
                text = if (isActive) "● ${d.name} (نشطة)" else d.name
                textSize = 16f
                setTextColor(Color.WHITE)
            }
            val meta = TextView(this).apply {
                text = "التنسيق: ${d.diskFormat.uppercase()} | المستخدم: ${d.defaultUser}\nالحجم الفعلي/الافتراضي: ${d.allocatedSizeMb} / ${d.virtualSizeMb} MB | SHA: ${if (d.sha256Verified) "مؤكد ✓" else "مستوردة"}\nالمسار: ${d.diskPath}"
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, 8, 0, 14)
            }

            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

            val btnActivate = Button(this).apply {
                text = if (isActive) "مفعّلة" else "تفعيل"
                isEnabled = !isActive
                setOnClickListener {
                    vmManager.preferences.saveVmConfig(cfg.copy(activeDistroId = d.id))
                    renderDistros()
                    Toast.makeText(this@DistrosActivity, "تم اختيار ${d.name}", Toast.LENGTH_SHORT).show()
                }
            }

            val btnResize = Button(this).apply {
                text = "توسيع القرص"
                setOnClickListener { promptResize(d) }
            }

            val btnDelete = Button(this).apply {
                text = "حذف"
                setTextColor(Color.parseColor("#EF4444"))
                setOnClickListener { promptDelete(d) }
            }

            actions.addView(btnActivate)
            actions.addView(btnResize)
            actions.addView(btnDelete)

            box.addView(title)
            box.addView(meta)
            box.addView(actions)
            card.addView(box)
            binding.containerDistros.addView(card)
        }
    }

    private fun promptResize(d: InstalledDistro) {
        if (vmManager.telemetry.state != VmState.STOPPED) {
            Toast.makeText(this, "أوقف الآلة الافتراضية أولاً قبل توسيع القرص", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            hint = "الحجم الجديد بـ GB (مثال: 24)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("توسيع قرص ${d.name}")
            .setView(input)
            .setPositiveButton(getString(R.string.confirm)) { _, _ ->
                val gb = input.text.toString().toIntOrNull()
                if (gb == null || gb < 4 || gb > 128) {
                    Toast.makeText(this, "أدخل حجماً صحيحاً بين 4 و 128 GB", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val (_, msg) = vmManager.diskManager.resizeDisk(File(d.diskPath), gb)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                renderDistros()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun promptDelete(d: InstalledDistro) {
        if (vmManager.telemetry.state != VmState.STOPPED) {
            Toast.makeText(this, "أوقف الآلة الافتراضية أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("تأكيد حذف ${d.name}")
            .setMessage("سيُحذف ملف القرص الافتراضي نهائياً فقط إذا اخترت «حذف مع الملفات».")
            .setPositiveButton("حذف مع الملفات") { _, _ ->
                vmManager.diskManager.deleteDistroExplicitly(d.id, deleteDiskFile = true)
                renderDistros()
            }
            .setNeutralButton("إزالة من القائمة فقط") { _, _ ->
                vmManager.diskManager.deleteDistroExplicitly(d.id, deleteDiskFile = false)
                renderDistros()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }
}
