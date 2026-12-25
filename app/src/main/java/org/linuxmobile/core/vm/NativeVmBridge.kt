package org.linuxmobile.core.vm

import org.json.JSONObject
import org.linuxmobile.core.model.DeviceCapabilities
import org.linuxmobile.core.model.DiskInspection

/**
 * JNI bridge to liblinuxmobile_native.so.
 * Handles library loading safely so missing native binaries produce clear
 * error diagnostics instead of crashing the app.
 */
object NativeVmBridge {

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String = ""
        private set

    init {
        try {
            System.loadLibrary("linuxmobile_native")
            isLoaded = true
        } catch (t: UnsatisfiedLinkError) {
            isLoaded = false
            loadError = t.message ?: "Failed to load liblinuxmobile_native.so"
        }
    }

    external fun nativeDetectCapabilities(storagePath: String): String

    external fun nativeStartVm(
        qemuBin: String,
        nativeLibDir: String,
        firmwarePath: String,
        diskPath: String,
        diskFormat: String,
        seedIsoPath: String,
        sharedDirPath: String,
        qmpSocketPath: String,
        serialLogPath: String,
        ramMb: Int,
        cpuCores: Int,
        tbSizeMb: Int,
        vncPort: Int,
        sshHostPort: Int,
        width: Int,
        height: Int,
        accelMode: Int,
        use9p: Boolean,
        enableNetwork: Boolean
    ): Int

    external fun nativeStopVm(forceKill: Boolean): Boolean
    external fun nativeSendQmpCommand(socketPath: String, command: String): String
    external fun nativeGetVmStats(pidOverride: Int, diskPath: String): String
    external fun nativeInspectDiskImage(diskPath: String): String
    external fun nativeRunQemuImg(qemuImgBin: String, nativeLibDir: String, args: Array<String>): Int
    external fun nativeIsPidAlive(pid: Int): Boolean
    external fun nativeGetLastError(): String
    external fun nativeDrainLogs(): String
    external fun nativeAttachPid(pid: Int, qmpSocketPath: String, diskPath: String)

    fun detectCapabilitiesSafe(storagePath: String): DeviceCapabilities? {
        if (!isLoaded) return null
        return try {
            val obj = JSONObject(nativeDetectCapabilities(storagePath))
            DeviceCapabilities(
                arch = obj.optString("arch", "unknown"),
                socHint = obj.optString("socHint", "Unknown"),
                cpuCores = obj.optInt("cpuCores", 1),
                totalRamMb = obj.optLong("totalRamMb", 0),
                availableRamMb = obj.optLong("availableRamMb", 0),
                freeStorageMb = obj.optLong("freeStorageMb", 0),
                pageSizeBytes = obj.optInt("pageSizeBytes", 4096),
                kvmDeviceExists = obj.optBoolean("kvmDeviceExists", false),
                kvmAccessible = obj.optBoolean("kvmAccessible", false),
                kvmApiVersion = obj.optInt("kvmApiVersion", 0),
                kvmReason = obj.optString("kvmReason", ""),
                isArm64 = obj.optBoolean("isArm64", false),
                recommendedRamMb = obj.optInt("recommendedRamMb", 1024),
                maxSafeRamMb = obj.optInt("maxSafeRamMb", 1536),
                recommendedCpuCores = obj.optInt("recommendedCpuCores", 2),
                recommendedTbSizeMb = obj.optInt("recommendedTbSizeMb", 128)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun inspectDiskSafe(path: String): DiskInspection? {
        if (!isLoaded) return null
        return try {
            val obj = JSONObject(nativeInspectDiskImage(path))
            DiskInspection(
                exists = obj.optBoolean("exists", false),
                format = obj.optString("format", "unknown"),
                fileSizeBytes = obj.optLong("fileSizeBytes", 0),
                virtualSizeBytes = obj.optLong("virtualSizeBytes", 0),
                qcow2Version = obj.optInt("qcow2Version", 0),
                valid = obj.optBoolean("valid", false)
            )
        } catch (_: Exception) {
            null
        }
    }
}
