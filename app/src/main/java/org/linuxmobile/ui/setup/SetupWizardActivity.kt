package org.linuxmobile.ui.setup

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.linuxmobile.core.distro.CloudInitIsoBuilder
import org.linuxmobile.core.distro.DistroCatalog
import org.linuxmobile.core.distro.DistroDownloader
import org.linuxmobile.core.model.DeviceCapabilities
import org.linuxmobile.core.model.DistroProfile
import org.linuxmobile.core.model.InstalledDistro
import org.linuxmobile.core.util.AppLogger
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivitySetupWizardBinding
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SetupWizardActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupWizardBinding
    private lateinit var vmManager: VmManager
    private lateinit var caps: DeviceCapabilities
    private var selectedProfile: DistroProfile = DistroCatalog.UBUNTU_24_04_XFCE
    private val cancelFlag = AtomicBoolean(false)
    private var selectedRamMb = 1536
    private var selectedCpu = 4

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importExistingImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupWizardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        caps = vmManager.preferences.probeDeviceCapabilities()

        renderCompatReport()
        setupDistroPicker()
        setupResourceSliders()
        wireActions()
    }

    private fun renderCompatReport() {
        val engine = vmManager.preferences.checkQemuEngine()
        val report = buildString {
            appendLine("• المعمارية: ${caps.arch} (${if (caps.isArm64) "ARM64 مدعوم ✓" else "ليست ARM64"})")
            appendLine("• المعالج: ${caps.socHint} (${caps.cpuCores} أنوية)")
            appendLine("• الذاكرة الفعلية: ${caps.totalRamMb} MB (متاح: ${caps.availableRamMb} MB)")
            appendLine("• المساحة الحرة: ${caps.freeStorageMb / 1024} GB")
            appendLine("• KVM: ${if (caps.kvmAccessible) "متاح (تسريع عتادي ✓)" else "غير متاح — سيُستخدم TCG البرمجي"}")
            appendLine("• محرك QEMU: ${engine.message}")
        }
        binding.tvCompatReport.text = report
    }

    private fun setupDistroPicker() {
        binding.tvDistroDesc.text = selectedProfile.descriptionAr
        binding.rgDistros.setOnCheckedChangeListener { _, checkedId ->
            selectedProfile = if (checkedId == binding.rbDebian.id) {
                DistroCatalog.DEBIAN_12_XFCE
            } else {
                DistroCatalog.UBUNTU_24_04_XFCE
            }
            binding.tvDistroDesc.text = selectedProfile.descriptionAr
        }
    }

    private fun setupResourceSliders() {
        val minRam = 512
        val maxRam = caps.maxSafeRamMb.coerceAtLeast(minRam)
        val steps = ((maxRam - minRam) / 128).coerceAtLeast(1)
        selectedRamMb = caps.recommendedRamMb.coerceIn(minRam, maxRam)
        binding.sbSetupRam.max = steps
        binding.sbSetupRam.progress = ((selectedRamMb - minRam) / 128).coerceIn(0, steps)
        binding.tvSetupRamLabel.text = "الذاكرة RAM: $selectedRamMb MB (الحد الآمن: $maxRam MB)"
        binding.sbSetupRam.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                selectedRamMb = minRam + progress * 128
                binding.tvSetupRamLabel.text = "الذاكرة RAM: $selectedRamMb MB (الحد الآمن: $maxRam MB)"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        val maxCpu = caps.cpuCores.coerceAtLeast(1)
        selectedCpu = caps.recommendedCpuCores.coerceIn(1, maxCpu)
        binding.sbSetupCpu.max = (maxCpu - 1).coerceAtLeast(0)
        binding.sbSetupCpu.progress = (selectedCpu - 1).coerceAtLeast(0)
        binding.tvSetupCpuLabel.text = "أنوية المعالج vCPU: $selectedCpu من $maxCpu"
        binding.sbSetupCpu.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                selectedCpu = progress + 1
                binding.tvSetupCpuLabel.text = "أنوية المعالج vCPU: $selectedCpu من $maxCpu"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun saveChosenResources(activeDistroId: String) {
        val current = vmManager.preferences.loadVmConfig(caps)
        vmManager.preferences.saveVmConfig(
            current.copy(
                ramMb = selectedRamMb,
                cpuCores = selectedCpu,
                tbSizeMb = caps.recommendedTbSizeMb,
                activeDistroId = activeDistroId.ifEmpty { current.activeDistroId }
            )
        )
    }

    private fun wireActions() {
        binding.btnCancelDownload.setOnClickListener { cancelFlag.set(true) }

        binding.btnDownloadDistro.setOnClickListener {
            startOfficialDownload(selectedProfile)
        }

        binding.btnImportImage.setOnClickListener {
            importLauncher.launch(arrayOf("*/*"))
        }

        binding.btnFinishSetup.setOnClickListener {
            saveChosenResources("")
            vmManager.preferences.setupCompleted = true
            finish()
        }
    }

    private fun startOfficialDownload(profile: DistroProfile) {
        cancelFlag.set(false)
        binding.cardProgress.visibility = View.VISIBLE
        binding.btnDownloadDistro.isEnabled = false
        binding.btnImportImage.isEnabled = false
        binding.pbDownload.progress = 0
        binding.tvProgressStatus.text = "جاري تنزيل ${profile.name} من المصدر الرسمي…"

        val targetDisk = File(vmManager.diskManager.disksDir, "${profile.id}.${profile.expectedFormat}")
        val seedIso = File(vmManager.diskManager.disksDir, "${profile.id}-seed.iso")

        Thread {
            try {
                DistroDownloader.downloadWithResume(profile.imageUrl, targetDisk, cancelFlag) { p ->
                    val pct = if (p.totalBytes > 0) ((p.downloadedBytes * 100) / p.totalBytes).toInt() else 0
                    val mb = p.downloadedBytes / (1024L * 1024L)
                    val speedMb = p.speedBytesPerSec / (1024.0 * 1024.0)
                    runOnUiThread {
                        binding.pbDownload.progress = pct.coerceIn(0, 100)
                        binding.tvProgressStatus.text = "التنزيل: $mb MB (${pct}%) • ${"%.2f".format(speedMb)} MB/s"
                    }
                }

                runOnUiThread {
                    binding.tvProgressStatus.text = "جاري التحقق من بصمة الأمان الرسمية…"
                }
                val verify = DistroDownloader.verifyFileChecksum(
                    targetDisk, profile.checksumUrl, profile.checksumFilename, cancelFlag
                )
                AppLogger.info("Setup", "Checksum result: ${verify.message}")
                if (!verify.verified) {
                    runOnUiThread {
                        binding.tvProgressStatus.text = "تحذير أمني: ${verify.message}"
                        binding.btnDownloadDistro.isEnabled = true
                        binding.btnImportImage.isEnabled = true
                    }
                    return@Thread
                }

                // Generate local cloud-init NoCloud ISO so XFCE installs automatically on first boot
                runOnUiThread { binding.tvProgressStatus.text = "جاري إنشاء قرص إعداد XFCE (cloud-init cidata)…" }
                val meta = CloudInitIsoBuilder.buildMetaDataYaml("${profile.id}-1", "linux-mobile")
                val user = CloudInitIsoBuilder.buildUserDataYaml("linux-mobile", "linux", "linux", profile)
                CloudInitIsoBuilder.generateNoCloudIso(seedIso, meta, user)

                // Attempt to grow disk image to target virtual size when qemu-img is available
                vmManager.diskManager.resizeDisk(targetDisk, profile.defaultDiskGb)

                val fmt = vmManager.diskManager.detectFormat(targetDisk)
                val distro = InstalledDistro(
                    id = profile.id,
                    name = profile.name,
                    version = profile.version,
                    diskPath = targetDisk.absolutePath,
                    diskFormat = if (fmt == "raw") "raw" else "qcow2",
                    seedIsoPath = seedIso.absolutePath,
                    virtualSizeMb = profile.defaultDiskGb * 1024L,
                    allocatedSizeMb = targetDisk.length() / (1024L * 1024L),
                    installedAtMs = System.currentTimeMillis(),
                    defaultUser = "linux",
                    sha256Verified = true,
                    source = "official"
                )
                vmManager.diskManager.registerDistro(distro)
                saveChosenResources(distro.id)
                vmManager.preferences.setupCompleted = true

                runOnUiThread {
                    binding.pbDownload.progress = 100
                    binding.tvProgressStatus.text = "اكتمل الإعداد! تم التحقق (${verify.algorithm}). يمكنك الآن تشغيل Linux.\nالمستخدم: linux | كلمة المرور: linux"
                    binding.btnDownloadDistro.isEnabled = true
                    binding.btnImportImage.isEnabled = true
                }
            } catch (e: Exception) {
                AppLogger.error("Setup", "Download/setup failed: ${e.message}")
                runOnUiThread {
                    binding.tvProgressStatus.text = "فشل الإعداد: ${e.message}"
                    binding.btnDownloadDistro.isEnabled = true
                    binding.btnImportImage.isEnabled = true
                }
            }
        }.start()
    }

    private fun importExistingImage(uri: Uri) {
        cancelFlag.set(false)
        binding.cardProgress.visibility = View.VISIBLE
        binding.btnDownloadDistro.isEnabled = false
        binding.btnImportImage.isEnabled = false
        binding.pbDownload.isIndeterminate = true
        binding.tvProgressStatus.text = "جاري استيراد الصورة المحلية…"

        val ts = System.currentTimeMillis()
        val dest = File(vmManager.diskManager.disksDir, "imported-$ts.qcow2")

        Thread {
            try {
                DistroDownloader.importFromUri(this, uri, dest, cancelFlag) { bytes ->
                    runOnUiThread {
                        binding.tvProgressStatus.text = "تم نسخ ${bytes / (1024L * 1024L)} MB…"
                    }
                }
                val fmt = vmManager.diskManager.detectFormat(dest)
                val finalFile = if (fmt == "raw") {
                    val renamed = File(vmManager.diskManager.disksDir, "imported-$ts.raw")
                    if (dest.renameTo(renamed)) renamed else dest
                } else dest

                val distro = InstalledDistro(
                    id = "imported-$ts",
                    name = "صورة مستوردة (${fmt.uppercase()})",
                    version = "Custom",
                    diskPath = finalFile.absolutePath,
                    diskFormat = if (fmt == "raw") "raw" else "qcow2",
                    seedIsoPath = "",
                    virtualSizeMb = finalFile.length() / (1024L * 1024L),
                    allocatedSizeMb = finalFile.length() / (1024L * 1024L),
                    installedAtMs = ts,
                    sha256Verified = false,
                    source = "imported"
                )
                vmManager.diskManager.registerDistro(distro)
                saveChosenResources(distro.id)
                vmManager.preferences.setupCompleted = true

                runOnUiThread {
                    binding.pbDownload.isIndeterminate = false
                    binding.pbDownload.progress = 100
                    binding.tvProgressStatus.text = "تم استيراد الصورة بنجاح (${fmt.uppercase()})"
                    binding.btnDownloadDistro.isEnabled = true
                    binding.btnImportImage.isEnabled = true
                    Toast.makeText(this, "تمت إضافة الصورة المستوردة", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                AppLogger.error("Setup", "Import failed: ${e.message}")
                runOnUiThread {
                    binding.pbDownload.isIndeterminate = false
                    binding.tvProgressStatus.text = "فشل الاستيراد: ${e.message}"
                    binding.btnDownloadDistro.isEnabled = true
                    binding.btnImportImage.isEnabled = true
                }
            }
        }.start()
    }
}
