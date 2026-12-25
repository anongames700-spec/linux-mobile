package org.linuxmobile.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.linuxmobile.R
import org.linuxmobile.core.model.EngineStatus
import org.linuxmobile.core.model.VmState
import org.linuxmobile.core.model.VmTelemetry
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivityMainBinding
import org.linuxmobile.service.VmForegroundService
import org.linuxmobile.ui.desktop.DesktopActivity
import org.linuxmobile.ui.distros.DistrosActivity
import org.linuxmobile.ui.files.FilesActivity
import org.linuxmobile.ui.licenses.LicensesActivity
import org.linuxmobile.ui.logs.LogsActivity
import org.linuxmobile.ui.settings.SettingsActivity
import org.linuxmobile.ui.setup.SetupWizardActivity

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var vmManager: VmManager

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification is optional but helpful for foreground VM status */ }

    private val telemetryListener: (VmTelemetry) -> Unit = { t ->
        runOnUiThread { renderTelemetry(t) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        requestNotificationPermissionIfNeeded()

        if (!vmManager.preferences.setupCompleted && vmManager.diskManager.listInstalledDistros().isEmpty()) {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        }

        wireButtons()
    }

    override fun onResume() {
        super.onResume()
        refreshStaticInfo()
        vmManager.addListener(telemetryListener)
    }

    override fun onPause() {
        vmManager.removeListener(telemetryListener)
        super.onPause()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun wireButtons() {
        binding.btnStart.setOnClickListener {
            VmForegroundService.sendAction(this, VmForegroundService.ACTION_START_VM)
        }

        binding.btnStop.setOnClickListener {
            val state = vmManager.telemetry.state
            if (state == VmState.STOPPED) {
                Toast.makeText(this, "النظام متوقف بالفعل", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle("إيقاف Linux")
                .setMessage("هل تريد إيقاف التشغيل بأمان (ACPI) أم الإيقاف القسري؟ الإيقاف الآمن يحمي القرص الافتراضي.")
                .setPositiveButton("إيقاف آمن") { _, _ ->
                    VmForegroundService.sendAction(this, VmForegroundService.ACTION_STOP_VM)
                }
                .setNegativeButton("إيقاف قسري") { _, _ ->
                    VmForegroundService.sendAction(this, VmForegroundService.ACTION_FORCE_STOP_VM)
                }
                .setNeutralButton(getString(R.string.cancel), null)
                .show()
        }

        binding.btnRestart.setOnClickListener {
            Thread {
                val (_, msg) = vmManager.rebootVm()
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            }.start()
        }

        binding.btnPauseResume.setOnClickListener {
            val isPaused = vmManager.telemetry.state == VmState.PAUSED
            val action = if (isPaused) VmForegroundService.ACTION_RESUME_VM else VmForegroundService.ACTION_PAUSE_VM
            VmForegroundService.sendAction(this, action)
        }

        binding.btnOpenDesktop.setOnClickListener {
            if (vmManager.telemetry.state != VmState.RUNNING &&
                vmManager.telemetry.state != VmState.STARTING
            ) {
                Toast.makeText(this, "شغّل الآلة الافتراضية أولاً لفتح سطح المكتب", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startActivity(Intent(this, DesktopActivity::class.java))
        }

        binding.btnNavSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnNavDistros.setOnClickListener {
            startActivity(Intent(this, DistrosActivity::class.java))
        }
        binding.btnNavFiles.setOnClickListener {
            startActivity(Intent(this, FilesActivity::class.java))
        }
        binding.btnNavLogs.setOnClickListener {
            startActivity(Intent(this, LogsActivity::class.java))
        }
        binding.btnNavSetup.setOnClickListener {
            startActivity(Intent(this, SetupWizardActivity::class.java))
        }
        binding.btnNavLicenses.setOnClickListener {
            startActivity(Intent(this, LicensesActivity::class.java))
        }
    }

    private fun refreshStaticInfo() {
        val caps = vmManager.preferences.probeDeviceCapabilities()
        val cfg = vmManager.preferences.loadVmConfig(caps)
        val engine = vmManager.preferences.checkQemuEngine()
        val distro = vmManager.getActiveDistro()

        binding.tvActiveDistro.text = distro?.let { "${it.name} (${it.diskFormat.uppercase()})" }
            ?: "لا توجد توزيعة مثبتة — افتح معالج الإعداد"

        val accelMsg = if (caps.kvmAccessible) {
            "التسريع العتادي KVM متاح (/dev/kvm) • RAM المخصصة: ${cfg.ramMb} MB • CPU: ${cfg.cpuCores}"
        } else {
            "المحاكاة البرمجية TCG (بدون KVM على هذا الجهاز — الأداء أبطأ) • RAM: ${cfg.ramMb} MB • CPU: ${cfg.cpuCores}"
        }
        binding.tvAccelHint.text = accelMsg
        binding.tvHostArch.text = "${caps.arch} • ${caps.cpuCores} أنوية"

        if (engine.status != EngineStatus.READY) {
            binding.cardEngineBanner.visibility = View.VISIBLE
            binding.tvEngineBanner.text = "تنبيه تقني: ${engine.message}"
        } else {
            binding.cardEngineBanner.visibility = View.GONE
        }
    }

    private fun renderTelemetry(t: VmTelemetry) {
        val (statusText, statusColor) = when (t.state) {
            VmState.STOPPED -> getString(R.string.state_stopped) to ContextCompat.getColor(this, R.color.lm_text_secondary)
            VmState.STARTING -> getString(R.string.state_starting) to ContextCompat.getColor(this, R.color.lm_accent_amber)
            VmState.RUNNING -> getString(R.string.state_running) to ContextCompat.getColor(this, R.color.lm_accent_green)
            VmState.PAUSED -> getString(R.string.state_paused) to ContextCompat.getColor(this, R.color.lm_primary)
            VmState.STOPPING -> getString(R.string.state_stopping) to ContextCompat.getColor(this, R.color.lm_accent_amber)
            VmState.ERROR -> getString(R.string.state_error) to ContextCompat.getColor(this, R.color.lm_accent_red)
        }
        binding.tvVmStatus.text = statusText
        binding.tvVmStatus.setTextColor(statusColor)

        val isRunningOrStarting = t.state == VmState.RUNNING || t.state == VmState.STARTING
        binding.btnStart.isEnabled = t.state == VmState.STOPPED || t.state == VmState.ERROR
        binding.btnStop.isEnabled = isRunningOrStarting || t.state == VmState.PAUSED
        binding.btnRestart.isEnabled = t.state == VmState.RUNNING
        binding.btnPauseResume.isEnabled = t.state == VmState.RUNNING || t.state == VmState.PAUSED
        binding.btnPauseResume.text = if (t.state == VmState.PAUSED) getString(R.string.action_resume) else getString(R.string.action_pause)
        binding.btnOpenDesktop.isEnabled = isRunningOrStarting

        // RAM
        val usedHostMb = (t.hostTotalRamMb - t.hostAvailRamMb).coerceAtLeast(0)
        val ramPct = if (t.hostTotalRamMb > 0) ((usedHostMb * 100) / t.hostTotalRamMb).toInt().coerceIn(0, 100) else 0
        binding.pbRam.progress = ramPct
        binding.tvRamValue.text = if (t.vmRssMb > 0) "VM: ${t.vmRssMb} MB" else "$usedHostMb / ${t.hostTotalRamMb} MB"
        binding.tvRamDetail.text = "متاح للهاتف: ${t.hostAvailRamMb} MB"

        // CPU
        binding.pbCpu.progress = t.vmCpuPercent.toInt().coerceIn(0, 100)
        binding.tvCpuValue.text = "${"%.1f".format(t.vmCpuPercent)}%"
        binding.tvCpuDetail.text = if (t.pid > 0) "QEMU PID: ${t.pid}" else "متوقف"

        // Disk
        if (t.diskVirtualMb > 0) {
            binding.tvDiskValue.text = "${t.diskAllocatedMb} / ${t.diskVirtualMb} MB"
        } else {
            binding.tvDiskValue.text = "—"
        }
        binding.tvDiskDetail.text = "متاح بالهاتف: ${t.hostFreeStorageMb / 1024} GB"

        // Thermal
        binding.tvThermalValue.text = if (t.thermalCelsius > 0) {
            "${"%.1f".format(t.thermalCelsius)} °C • ${t.effectiveAccel.uppercase()}"
        } else {
            t.effectiveAccel.uppercase()
        }

        if (t.state == VmState.ERROR && t.lastError.isNotEmpty()) {
            binding.cardEngineBanner.visibility = View.VISIBLE
            binding.tvEngineBanner.text = t.lastError
        }
    }
}
