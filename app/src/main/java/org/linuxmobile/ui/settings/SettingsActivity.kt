package org.linuxmobile.ui.settings

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.linuxmobile.core.model.AccelMode
import org.linuxmobile.core.model.DeviceCapabilities
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var vmManager: VmManager
    private lateinit var caps: DeviceCapabilities

    private val resolutions = listOf(
        800 to 600,
        1024 to 768,
        1280 to 720,
        1280 to 800,
        1920 to 1080
    )

    private var ramMb = 1536
    private var cpuCores = 4

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        caps = vmManager.preferences.probeDeviceCapabilities()
        val cfg = vmManager.preferences.loadVmConfig(caps)

        binding.tvSettingsDeviceInfo.text =
            "${caps.socHint} • ${caps.arch} • RAM فعلية: ${caps.totalRamMb} MB • KVM: ${if (caps.kvmAccessible) "متاح" else "غير متاح"}"

        // RAM slider strictly clamped to device safe ceiling
        val minRam = 512
        val maxRam = caps.maxSafeRamMb.coerceAtLeast(minRam)
        ramMb = cfg.ramMb.coerceIn(minRam, maxRam)
        binding.sbRam.max = ((maxRam - minRam) / 128).coerceAtLeast(1)
        binding.sbRam.progress = ((ramMb - minRam) / 128).coerceIn(0, binding.sbRam.max)
        binding.tvRamLabel.text = "الذاكرة المخصصة RAM: $ramMb MB (الحد الآمن: $maxRam MB)"
        binding.sbRam.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                ramMb = minRam + progress * 128
                binding.tvRamLabel.text = "الذاكرة المخصصة RAM: $ramMb MB (الحد الآمن: $maxRam MB)"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // CPU slider
        val maxCpu = caps.cpuCores.coerceAtLeast(1)
        cpuCores = cfg.cpuCores.coerceIn(1, maxCpu)
        binding.sbCpu.max = (maxCpu - 1).coerceAtLeast(0)
        binding.sbCpu.progress = (cpuCores - 1).coerceAtLeast(0)
        binding.tvCpuLabel.text = "الأنوية المخصصة CPU: $cpuCores من $maxCpu"
        binding.sbCpu.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                cpuCores = progress + 1
                binding.tvCpuLabel.text = "الأنوية المخصصة CPU: $cpuCores من $maxCpu"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Acceleration spinner
        val accelItems = listOf(
            "تلقائي (KVM عند التوفر، وإلا TCG)",
            "TCG برمجي متعدد الخيوط (دون Root)",
            "KVM عتادي (يتطلب /dev/kvm)"
        )
        binding.spAccel.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, accelItems)
        binding.spAccel.setSelection(cfg.accelMode.code.coerceIn(0, 2))

        // Resolution spinner
        val resLabels = resolutions.map { "${it.first} × ${it.second}" }
        binding.spResolution.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, resLabels)
        val resIdx = resolutions.indexOfFirst { it.first == cfg.displayWidth && it.second == cfg.displayHeight }.takeIf { it >= 0 } ?: 1
        binding.spResolution.setSelection(resIdx)

        binding.swNetwork.isChecked = cfg.enableNetwork
        binding.swUse9p.isChecked = cfg.use9pSharing
        binding.swAutoPauseMem.isChecked = cfg.autoPauseLowMemory
        binding.swAutoPauseThermal.isChecked = cfg.autoPauseThermal

        binding.btnSaveSettings.setOnClickListener {
            val accel = AccelMode.fromCode(binding.spAccel.selectedItemPosition)
            if (accel == AccelMode.KVM && !caps.kvmAccessible) {
                Toast.makeText(this, "تحذير: /dev/kvm غير متاح على هذا الهاتف؛ سيُرفض الإقلاع بوضع KVM", Toast.LENGTH_LONG).show()
            }
            val (w, h) = resolutions[binding.spResolution.selectedItemPosition.coerceIn(0, resolutions.lastIndex)]
            vmManager.preferences.saveVmConfig(
                cfg.copy(
                    ramMb = ramMb,
                    cpuCores = cpuCores,
                    accelMode = accel,
                    displayWidth = w,
                    displayHeight = h,
                    enableNetwork = binding.swNetwork.isChecked,
                    use9pSharing = binding.swUse9p.isChecked,
                    autoPauseLowMemory = binding.swAutoPauseMem.isChecked,
                    autoPauseThermal = binding.swAutoPauseThermal.isChecked
                )
            )
            Toast.makeText(this, "تم حفظ إعدادات الآلة الافتراضية", Toast.LENGTH_SHORT).show()
            finish()
        }

        binding.btnSettingsBack.setOnClickListener { finish() }
    }
}
