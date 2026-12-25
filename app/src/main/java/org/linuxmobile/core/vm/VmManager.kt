package org.linuxmobile.core.vm

import android.app.ActivityManager
import android.content.Context
import android.os.StatFs
import org.json.JSONObject
import org.linuxmobile.core.model.EngineStatus
import org.linuxmobile.core.model.InstalledDistro
import org.linuxmobile.core.model.VmState
import org.linuxmobile.core.model.VmTelemetry
import org.linuxmobile.core.storage.DiskManager
import org.linuxmobile.core.util.AppLogger
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Singleton coordinator for the QEMU virtual machine lifecycle and real-time telemetry.
 * Strictly reads real OS / procfs / QMP data; never fakes VM status or metrics.
 */
class VmManager private constructor(private val appContext: Context) {

    val preferences = VmPreferences(appContext)
    val diskManager = DiskManager(appContext)

    @Volatile
    var telemetry: VmTelemetry = VmTelemetry()
        private set

    private val listeners = CopyOnWriteArrayList<(VmTelemetry) -> Unit>()
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "VmTelemetry").apply { isDaemon = true }
    }
    private var pollFuture: ScheduledFuture<*>? = null

    private var prevJiffies: Long = 0
    private var prevSampleTimeMs: Long = 0
    private var activeDiskPath: String = ""
    private var activePid: Int = -1
    private var activeVncPort: Int = 5901
    private var startTimestampMs: Long = 0

    init {
        recoverExistingProcess()
        startTelemetryPolling()
    }

    fun addListener(listener: (VmTelemetry) -> Unit) {
        listeners.add(listener)
        listener(telemetry)
    }

    fun removeListener(listener: (VmTelemetry) -> Unit) {
        listeners.remove(listener)
    }

    private fun emit(newTelemetry: VmTelemetry) {
        telemetry = newTelemetry
        for (l in listeners) {
            l(newTelemetry)
        }
    }

    private fun recoverExistingProcess() {
        val savedPid = preferences.lastPid
        if (savedPid > 0 && NativeVmBridge.isLoaded && NativeVmBridge.nativeIsPidAlive(savedPid)) {
            val caps = preferences.probeDeviceCapabilities()
            val cfg = preferences.loadVmConfig(caps)
            val distro = diskManager.listInstalledDistros().firstOrNull { it.id == cfg.activeDistroId }
            activePid = savedPid
            activeDiskPath = distro?.diskPath ?: ""
            activeVncPort = cfg.vncPort
            NativeVmBridge.nativeAttachPid(savedPid, preferences.getQmpSocketFile().absolutePath, activeDiskPath)
            AppLogger.info("VmManager", "Reattached to running QEMU PID $savedPid")
            emit(telemetry.copy(state = VmState.RUNNING, pid = savedPid))
        } else {
            preferences.lastPid = -1
        }
    }

    fun getActiveDistro(): InstalledDistro? {
        val caps = preferences.probeDeviceCapabilities()
        val cfg = preferences.loadVmConfig(caps)
        val distros = diskManager.listInstalledDistros()
        return distros.firstOrNull { it.id == cfg.activeDistroId } ?: distros.firstOrNull()
    }

    fun startVm(): Pair<Boolean, String> {
        if (telemetry.state == VmState.RUNNING || telemetry.state == VmState.STARTING) {
            return false to "النظام قيد التشغيل بالفعل"
        }

        val engine = preferences.checkQemuEngine()
        if (engine.status != EngineStatus.READY) {
            AppLogger.error("VmManager", engine.message)
            emit(telemetry.copy(state = VmState.ERROR, lastError = engine.message))
            return false to engine.message
        }

        val caps = preferences.probeDeviceCapabilities()
        val cfg = preferences.loadVmConfig(caps)
        val distro = getActiveDistro()
        if (distro == null) {
            val msg = "لا توجد توزيعة Linux مثبتة. أكمل الإعداد الأولي أو استورد صورة نظام."
            emit(telemetry.copy(state = VmState.ERROR, lastError = msg))
            return false to msg
        }

        val diskFile = File(distro.diskPath)
        if (!diskFile.exists()) {
            val msg = "ملف القرص الافتراضي غير موجود: ${distro.diskPath}"
            emit(telemetry.copy(state = VmState.ERROR, lastError = msg))
            return false to msg
        }

        if (cfg.ramMb > caps.maxSafeRamMb) {
            val msg = "الذاكرة المطلوبة (${cfg.ramMb} MB) تتجاوز الحد الآمن للجهاز (${caps.maxSafeRamMb} MB)"
            emit(telemetry.copy(state = VmState.ERROR, lastError = msg))
            return false to msg
        }

        val effectiveAccel = when {
            cfg.accelMode.code == 2 && caps.kvmAccessible -> "kvm"
            cfg.accelMode.code == 0 && caps.kvmAccessible -> "kvm"
            else -> "tcg"
        }

        emit(telemetry.copy(state = VmState.STARTING, effectiveAccel = effectiveAccel, lastError = ""))
        AppLogger.info(
            "VmManager",
            "Starting ${distro.name} | RAM=${cfg.ramMb}MB CPU=${cfg.cpuCores} Accel=$effectiveAccel VNC=127.0.0.1:${cfg.vncPort}"
        )

        val pid = NativeVmBridge.nativeStartVm(
            qemuBin = engine.qemuPath,
            nativeLibDir = appContext.applicationInfo.nativeLibraryDir,
            firmwarePath = engine.firmwarePath,
            diskPath = distro.diskPath,
            diskFormat = distro.diskFormat,
            seedIsoPath = distro.seedIsoPath.takeIf { it.isNotEmpty() && File(it).exists() } ?: "",
            sharedDirPath = preferences.getSharedDir().absolutePath,
            qmpSocketPath = preferences.getQmpSocketFile().absolutePath,
            serialLogPath = preferences.getSerialLogFile().absolutePath,
            ramMb = cfg.ramMb,
            cpuCores = cfg.cpuCores,
            tbSizeMb = cfg.tbSizeMb,
            vncPort = cfg.vncPort,
            sshHostPort = cfg.sshHostPort,
            width = cfg.displayWidth,
            height = cfg.displayHeight,
            accelMode = cfg.accelMode.code,
            use9p = cfg.use9pSharing,
            enableNetwork = cfg.enableNetwork
        )

        if (pid <= 0) {
            val err = NativeVmBridge.nativeGetLastError().ifEmpty { "فشل تشغيل QEMU (رمز $pid)" }
            AppLogger.error("VmManager", err)
            emit(telemetry.copy(state = VmState.ERROR, pid = -1, lastError = err))
            return false to err
        }

        activePid = pid
        activeDiskPath = distro.diskPath
        activeVncPort = cfg.vncPort
        startTimestampMs = System.currentTimeMillis()
        prevJiffies = 0
        prevSampleTimeMs = 0
        preferences.lastPid = pid

        emit(telemetry.copy(state = VmState.STARTING, pid = pid, effectiveAccel = effectiveAccel, lastError = ""))
        return true to "جاري إقلاع الآلة الافتراضية (PID $pid)"
    }

    fun stopVm(force: Boolean = false): Pair<Boolean, String> {
        if (activePid <= 0 && telemetry.state == VmState.STOPPED) {
            return true to "النظام متوقف بالفعل"
        }
        emit(telemetry.copy(state = VmState.STOPPING))
        AppLogger.info("VmManager", if (force) "Force stopping QEMU" else "Sending graceful ACPI powerdown via QMP")
        if (NativeVmBridge.isLoaded) {
            NativeVmBridge.nativeStopVm(force)
        }
        if (force) {
            activePid = -1
            preferences.lastPid = -1
            emit(telemetry.copy(state = VmState.STOPPED, pid = -1, vmRssMb = 0, vmCpuPercent = 0f))
        }
        return true to if (force) "تم الإيقاف القسري" else "تم إرسال أمر إيقاف التشغيل الآمن"
    }

    fun rebootVm(): Pair<Boolean, String> {
        if (activePid <= 0 || !NativeVmBridge.isLoaded) {
            return false to "النظام غير قيد التشغيل"
        }
        val resp = NativeVmBridge.nativeSendQmpCommand(preferences.getQmpSocketFile().absolutePath, "system_reset")
        AppLogger.info("VmManager", "QMP system_reset -> $resp")
        val ok = resp.contains("\"return\"") && !resp.contains("\"error\"")
        return ok to if (ok) "تمت إعادة تشغيل الآلة الافتراضية" else "فشل إرسال إعادة التشغيل: $resp"
    }

    fun pauseVm(): Pair<Boolean, String> {
        if (activePid <= 0 || !NativeVmBridge.isLoaded) return false to "النظام غير قيد التشغيل"
        val resp = NativeVmBridge.nativeSendQmpCommand(preferences.getQmpSocketFile().absolutePath, "stop")
        AppLogger.info("VmManager", "QMP stop (pause) -> $resp")
        val ok = resp.contains("\"return\"") && !resp.contains("\"error\"")
        if (ok) emit(telemetry.copy(state = VmState.PAUSED))
        return ok to if (ok) "تم إيقاف النظام مؤقتاً" else "تعذر الإيقاف المؤقت: $resp"
    }

    fun resumeVm(): Pair<Boolean, String> {
        if (activePid <= 0 || !NativeVmBridge.isLoaded) return false to "النظام غير قيد التشغيل"
        val resp = NativeVmBridge.nativeSendQmpCommand(preferences.getQmpSocketFile().absolutePath, "cont")
        AppLogger.info("VmManager", "QMP cont (resume) -> $resp")
        val ok = resp.contains("\"return\"") && !resp.contains("\"error\"")
        if (ok) emit(telemetry.copy(state = VmState.RUNNING))
        return ok to if (ok) "تم استئناف النظام" else "تعذر الاستئناف: $resp"
    }

    private fun startTelemetryPolling() {
        pollFuture?.cancel(false)
        pollFuture = scheduler.scheduleWithFixedDelay({
            try {
                sampleTelemetry()
            } catch (e: Exception) {
                AppLogger.warn("VmManager", "Telemetry poll error: ${e.message}")
            }
        }, 500, 1500, TimeUnit.MILLISECONDS)
    }

    private fun drainNativeLogs() {
        if (!NativeVmBridge.isLoaded) return
        val chunk = NativeVmBridge.nativeDrainLogs()
        if (chunk.isNotEmpty()) {
            chunk.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                when {
                    line.contains("[ERROR]") -> AppLogger.error("QEMU", line)
                    line.contains("warning", ignoreCase = true) -> AppLogger.warn("QEMU", line)
                    else -> AppLogger.info("QEMU", line)
                }
            }
        }
    }

    private fun isLocalPortOpen(port: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", port), 150)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun sampleTelemetry() {
        drainNativeLogs()

        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val hostTotalMb = mi.totalMem / (1024L * 1024L)
        val hostAvailMb = mi.availMem / (1024L * 1024L)

        val statFs = StatFs(appContext.filesDir.absolutePath)
        val freeStorageMb = statFs.availableBytes / (1024L * 1024L)

        val activeDistro = getActiveDistro()
        val diskPath = activeDiskPath.ifEmpty { activeDistro?.diskPath ?: "" }

        var alive = false
        var rssMb = 0L
        var cpuPercent = 0f
        var diskAllocMb = 0L
        var diskVirtMb = 0L
        var thermalC = -1f

        if (NativeVmBridge.isLoaded) {
            val raw = NativeVmBridge.nativeGetVmStats(activePid, diskPath)
            val obj = JSONObject(raw)
            alive = obj.optBoolean("alive", false)
            rssMb = obj.optLong("rssMb", 0L)
            val jiffies = obj.optLong("cpuJiffies", 0L)
            diskAllocMb = obj.optLong("diskAllocatedMb", 0L)
            diskVirtMb = obj.optLong("diskVirtualMb", 0L)
            val milliC = obj.optInt("thermalMilliC", -1)
            if (milliC > 0) thermalC = milliC / 1000f

            val now = System.currentTimeMillis()
            if (alive && prevSampleTimeMs > 0 && now > prevSampleTimeMs && jiffies >= prevJiffies) {
                val deltaJiffies = jiffies - prevJiffies
                val deltaSec = (now - prevSampleTimeMs) / 1000f
                val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                // Standard Linux USER_HZ = 100 jiffies/sec
                val rawPct = ((deltaJiffies / 100f) / deltaSec) * 100f
                cpuPercent = (rawPct / cores).coerceIn(0f, 100f)
            }
            prevJiffies = jiffies
            prevSampleTimeMs = now
        } else if (diskPath.isNotEmpty()) {
            val df = File(diskPath)
            if (df.exists()) {
                diskAllocMb = df.length() / (1024L * 1024L)
                diskVirtMb = diskAllocMb
            }
        }

        var nextState = telemetry.state
        var nextErr = telemetry.lastError

        if (activePid > 0) {
            if (!alive) {
                val wasStopping = telemetry.state == VmState.STOPPING
                activePid = -1
                preferences.lastPid = -1
                prevJiffies = 0
                prevSampleTimeMs = 0
                nextState = if (wasStopping) VmState.STOPPED else {
                    if (telemetry.state == VmState.STARTING) {
                        nextErr = "توقفت عملية QEMU مبكراً. راجع سجل أخطاء التشغيل."
                        VmState.ERROR
                    } else {
                        VmState.STOPPED
                    }
                }
            } else if (telemetry.state == VmState.STARTING) {
                if (isLocalPortOpen(activeVncPort)) {
                    nextState = VmState.RUNNING
                    AppLogger.info("VmManager", "VNC server ready on 127.0.0.1:$activeVncPort")
                } else if (System.currentTimeMillis() - startTimestampMs > 60_000) {
                    AppLogger.warn("VmManager", "VNC port still not listening after 60s")
                }
            }
        } else if (telemetry.state == VmState.STOPPING) {
            nextState = VmState.STOPPED
        }

        emit(
            telemetry.copy(
                state = nextState,
                pid = activePid,
                vmRssMb = rssMb,
                vmCpuPercent = cpuPercent,
                hostTotalRamMb = hostTotalMb,
                hostAvailRamMb = hostAvailMb,
                hostFreeStorageMb = freeStorageMb,
                diskAllocatedMb = diskAllocMb,
                diskVirtualMb = diskVirtMb,
                thermalCelsius = thermalC,
                lastError = nextErr
            )
        )
    }

    companion object {
        @Volatile
        private var INSTANCE: VmManager? = null

        fun getInstance(context: Context): VmManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: VmManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
