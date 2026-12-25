package org.linuxmobile.core.model

enum class VmState {
    STOPPED,
    STARTING,
    RUNNING,
    PAUSED,
    STOPPING,
    ERROR
}

enum class AccelMode(val code: Int) {
    AUTO(0),
    TCG(1),
    KVM(2);

    companion object {
        fun fromCode(code: Int): AccelMode = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class DisplayDevice(val code: Int) {
    VIRTIO_GPU_PCI(0),
    RAMFB(1)
}

enum class EngineStatus {
    READY,
    NATIVE_LIB_MISSING,
    MISSING_QEMU_BINARY,
    MISSING_FIRMWARE
}

data class EngineCheckResult(
    val status: EngineStatus,
    val qemuPath: String,
    val qemuImgPath: String,
    val firmwarePath: String,
    val message: String
)

data class DeviceCapabilities(
    val arch: String = "unknown",
    val socHint: String = "Unknown",
    val cpuCores: Int = 1,
    val totalRamMb: Long = 0,
    val availableRamMb: Long = 0,
    val freeStorageMb: Long = 0,
    val pageSizeBytes: Int = 4096,
    val kvmDeviceExists: Boolean = false,
    val kvmAccessible: Boolean = false,
    val kvmApiVersion: Int = 0,
    val kvmReason: String = "",
    val isArm64: Boolean = false,
    val recommendedRamMb: Int = 1024,
    val maxSafeRamMb: Int = 1536,
    val recommendedCpuCores: Int = 2,
    val recommendedTbSizeMb: Int = 128
)

data class VmConfig(
    val ramMb: Int = 1536,
    val cpuCores: Int = 4,
    val tbSizeMb: Int = 256,
    val vncPort: Int = 5901,
    val sshHostPort: Int = 2222,
    val displayWidth: Int = 1024,
    val displayHeight: Int = 768,
    val accelMode: AccelMode = AccelMode.AUTO,
    val displayDevice: DisplayDevice = DisplayDevice.VIRTIO_GPU_PCI,
    val use9pSharing: Boolean = false,
    val enableNetwork: Boolean = true,
    val autoPauseLowMemory: Boolean = true,
    val autoPauseThermal: Boolean = true,
    val activeDistroId: String = ""
)

data class DistroProfile(
    val id: String,
    val name: String,
    val version: String,
    val desktop: String,
    val descriptionAr: String,
    val imageUrl: String,
    val checksumUrl: String,
    val checksumFilename: String,
    val expectedFormat: String, // "qcow2" or "img"
    val defaultDiskGb: Int,
    val estimatedDownloadMb: Int,
    val cloudInitPackages: List<String>
)

data class InstalledDistro(
    val id: String,
    val name: String,
    val version: String,
    val diskPath: String,
    val diskFormat: String,
    val seedIsoPath: String,
    val virtualSizeMb: Long,
    val allocatedSizeMb: Long,
    val installedAtMs: Long,
    val defaultUser: String = "linux",
    val sha256Verified: Boolean = false,
    val source: String = "official" // "official" or "imported"
)

data class VmTelemetry(
    val state: VmState = VmState.STOPPED,
    val pid: Int = -1,
    val vmRssMb: Long = 0,
    val vmCpuPercent: Float = 0f,
    val hostTotalRamMb: Long = 0,
    val hostAvailRamMb: Long = 0,
    val hostFreeStorageMb: Long = 0,
    val diskAllocatedMb: Long = 0,
    val diskVirtualMb: Long = 0,
    val thermalCelsius: Float = -1f,
    val effectiveAccel: String = "tcg",
    val lastError: String = ""
)

data class DiskInspection(
    val exists: Boolean,
    val format: String,
    val fileSizeBytes: Long,
    val virtualSizeBytes: Long,
    val qcow2Version: Int,
    val valid: Boolean
)
