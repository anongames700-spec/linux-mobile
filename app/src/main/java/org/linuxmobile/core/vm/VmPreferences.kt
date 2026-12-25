package org.linuxmobile.core.vm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import org.linuxmobile.core.model.AccelMode
import org.linuxmobile.core.model.DeviceCapabilities
import org.linuxmobile.core.model.DisplayDevice
import org.linuxmobile.core.model.EngineCheckResult
import org.linuxmobile.core.model.EngineStatus
import org.linuxmobile.core.model.VmConfig
import java.io.File

/**
 * Shared preferences & hardware capability helper.
 * Never fabricates values: falls back directly to real Android APIs if JNI is unavailable.
 */
class VmPreferences(private val context: Context) {

    private val prefs = context.getSharedPreferences("linuxmobile_prefs", Context.MODE_PRIVATE)

    var setupCompleted: Boolean
        get() = prefs.getBoolean("setup_completed", false)
        set(value) = prefs.edit().putBoolean("setup_completed", value).apply()

    var lastPid: Int
        get() = prefs.getInt("last_pid", -1)
        set(value) = prefs.edit().putInt("last_pid", value).apply()

    fun loadVmConfig(caps: DeviceCapabilities): VmConfig {
        val defaultRam = caps.recommendedRamMb
        val rawRam = prefs.getInt("ram_mb", defaultRam)
        val clampedRam = rawRam.coerceIn(512, caps.maxSafeRamMb.coerceAtLeast(512))
        val rawCpu = prefs.getInt("cpu_cores", caps.recommendedCpuCores)
        val clampedCpu = rawCpu.coerceIn(1, caps.cpuCores.coerceAtLeast(1))

        return VmConfig(
            ramMb = clampedRam,
            cpuCores = clampedCpu,
            tbSizeMb = prefs.getInt("tb_size_mb", caps.recommendedTbSizeMb),
            vncPort = prefs.getInt("vnc_port", 5901),
            sshHostPort = prefs.getInt("ssh_host_port", 2222),
            displayWidth = prefs.getInt("display_width", 1024),
            displayHeight = prefs.getInt("display_height", 768),
            accelMode = AccelMode.fromCode(prefs.getInt("accel_mode", AccelMode.AUTO.code)),
            displayDevice = if (prefs.getInt("display_device", 0) == 1) DisplayDevice.RAMFB else DisplayDevice.VIRTIO_GPU_PCI,
            use9pSharing = prefs.getBoolean("use_9p_sharing", false),
            enableNetwork = prefs.getBoolean("enable_network", true),
            autoPauseLowMemory = prefs.getBoolean("auto_pause_low_memory", true),
            autoPauseThermal = prefs.getBoolean("auto_pause_thermal", true),
            activeDistroId = prefs.getString("active_distro_id", "") ?: ""
        )
    }

    fun saveVmConfig(cfg: VmConfig) {
        prefs.edit()
            .putInt("ram_mb", cfg.ramMb)
            .putInt("cpu_cores", cfg.cpuCores)
            .putInt("tb_size_mb", cfg.tbSizeMb)
            .putInt("vnc_port", cfg.vncPort)
            .putInt("ssh_host_port", cfg.sshHostPort)
            .putInt("display_width", cfg.displayWidth)
            .putInt("display_height", cfg.displayHeight)
            .putInt("accel_mode", cfg.accelMode.code)
            .putInt("display_device", cfg.displayDevice.code)
            .putBoolean("use_9p_sharing", cfg.use9pSharing)
            .putBoolean("enable_network", cfg.enableNetwork)
            .putBoolean("auto_pause_low_memory", cfg.autoPauseLowMemory)
            .putBoolean("auto_pause_thermal", cfg.autoPauseThermal)
            .putString("active_distro_id", cfg.activeDistroId)
            .apply()
    }

    fun probeDeviceCapabilities(): DeviceCapabilities {
        val storagePath = context.filesDir.absolutePath
        NativeVmBridge.detectCapabilitiesSafe(storagePath)?.let { return it }

        // Fallback using real Android OS APIs when native lib is absent
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val totalRamMb = mi.totalMem / (1024L * 1024L)
        val availRamMb = mi.availMem / (1024L * 1024L)

        val stat = StatFs(storagePath)
        val freeStorageMb = stat.availableBytes / (1024L * 1024L)
        val abis = Build.SUPPORTED_ABIS
        val isArm64 = abis.any { it == "arm64-v8a" }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val reserveMb = if (totalRamMb >= 6144) 2048L else if (totalRamMb >= 4096) 1536L else 1024L
        val maxSafe = minOf(maxOf(512L, totalRamMb - reserveMb), maxOf(512L, (availRamMb * 0.7).toLong()))
            .let { (it / 128L) * 128L }
            .coerceIn(512L, 4096L)
        val recRam = when {
            totalRamMb >= 7500 -> 2048L
            totalRamMb >= 5500 -> 1536L
            totalRamMb >= 3500 -> 1024L
            else -> 768L
        }.coerceAtMost(maxSafe)

        val kvmExists = File("/dev/kvm").exists()
        val kvmCanRw = kvmExists && File("/dev/kvm").canRead() && File("/dev/kvm").canWrite()

        return DeviceCapabilities(
            arch = abis.firstOrNull() ?: "unknown",
            socHint = if (Build.HARDWARE.contains("mt6785", ignoreCase = true) ||
                Build.BOARD.contains("begonia", ignoreCase = true)
            ) "MediaTek Helio G90T (MT6785 / Begonia)" else "${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE})",
            cpuCores = cores,
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            freeStorageMb = freeStorageMb,
            kvmDeviceExists = kvmExists,
            kvmAccessible = kvmCanRw,
            kvmReason = if (!kvmExists) "/dev/kvm غير موجود في نواة النظام" else if (!kvmCanRw) "صلاحية الوصول إلى /dev/kvm مقيّدة" else "متاح",
            isArm64 = isArm64,
            recommendedRamMb = recRam.toInt(),
            maxSafeRamMb = maxSafe.toInt(),
            recommendedCpuCores = if (cores >= 8) 4 else if (cores >= 6) 3 else maxOf(1, cores / 2),
            recommendedTbSizeMb = if (totalRamMb >= 5500) 256 else 128
        )
    }

    fun checkQemuEngine(): EngineCheckResult {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val qemuBin = File(nativeDir, "libqemu_system_aarch64.so")
        val qemuImgBin = File(nativeDir, "libqemu_img.so")
        val fwInFiles = File(context.filesDir, "firmware/QEMU_EFI.fd")

        // Ensure firmware is extracted from assets if bundled
        if (!fwInFiles.exists()) {
            tryExtractAssetFirmware(fwInFiles)
        }

        if (!NativeVmBridge.isLoaded) {
            return EngineCheckResult(
                status = EngineStatus.NATIVE_LIB_MISSING,
                qemuPath = qemuBin.absolutePath,
                qemuImgPath = qemuImgBin.absolutePath,
                firmwarePath = fwInFiles.absolutePath,
                message = "مكتبة JNI الأصلية غير محملة: ${NativeVmBridge.loadError}"
            )
        }
        if (!qemuBin.exists() || !qemuBin.canExecute()) {
            return EngineCheckResult(
                status = EngineStatus.MISSING_QEMU_BINARY,
                qemuPath = qemuBin.absolutePath,
                qemuImgPath = qemuImgBin.absolutePath,
                firmwarePath = fwInFiles.absolutePath,
                message = "محرك QEMU الحقيقي (libqemu_system_aarch64.so) غير مضمّن في هذه الحزمة. ابنِه عبر GitHub Actions (build-qemu-android.yml) أو native/build-qemu-android.sh."
            )
        }
        if (!fwInFiles.exists() || fwInFiles.length() < 1024) {
            return EngineCheckResult(
                status = EngineStatus.MISSING_FIRMWARE,
                qemuPath = qemuBin.absolutePath,
                qemuImgPath = qemuImgBin.absolutePath,
                firmwarePath = fwInFiles.absolutePath,
                message = "ملف إقلاع UEFI ARM64 (QEMU_EFI.fd) مفقود."
            )
        }
        return EngineCheckResult(
            status = EngineStatus.READY,
            qemuPath = qemuBin.absolutePath,
            qemuImgPath = qemuImgBin.absolutePath,
            firmwarePath = fwInFiles.absolutePath,
            message = "محرك QEMU AArch64 جاهز للتشغيل"
        )
    }

    private fun tryExtractAssetFirmware(target: File) {
        try {
            val list = context.assets.list("firmware") ?: return
            if (!list.contains("QEMU_EFI.fd")) return
            target.parentFile?.mkdirs()
            context.assets.open("firmware/QEMU_EFI.fd").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } catch (_: Exception) {
        }
    }

    fun getQmpSocketFile(): File = File(context.cacheDir, "qmp.sock")
    fun getSerialLogFile(): File {
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "serial_console.log")
    }
    fun getSharedDir(): File {
        val dir = File(context.filesDir, "shared")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }
}
