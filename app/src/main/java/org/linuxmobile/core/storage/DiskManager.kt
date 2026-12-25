package org.linuxmobile.core.storage

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.linuxmobile.core.model.InstalledDistro
import org.linuxmobile.core.util.AppLogger
import org.linuxmobile.core.vm.NativeVmBridge
import org.linuxmobile.core.vm.VmPreferences
import java.io.File
import java.io.RandomAccessFile

/**
 * Manages persistent virtual disks and the registry of installed Linux distributions.
 * Strict policy: NEVER automatically deletes user disk images or distributions.
 */
class DiskManager(private val context: Context) {

    val disksDir: File
        get() = File(context.filesDir, "disks").also { if (!it.exists()) it.mkdirs() }

    private val registryFile: File
        get() = File(context.filesDir, "distros_registry.json")

    fun detectFormat(file: File): String {
        NativeVmBridge.inspectDiskSafe(file.absolutePath)?.let {
            if (it.exists) return it.format
        }
        if (!file.exists() || file.length() < 4) return "unknown"
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                if (magic[0] == 'Q'.code.toByte() &&
                    magic[1] == 'F'.code.toByte() &&
                    magic[2] == 'I'.code.toByte() &&
                    magic[3] == 0xFB.toByte()
                ) "qcow2" else "raw"
            }
        } catch (_: Exception) {
            "unknown"
        }
    }

    /**
     * Resizes or creates a disk image. Prefers real `qemu-img` when bundled.
     */
    fun createBlankDisk(file: File, sizeGb: Int, preferQcow2: Boolean = true): Pair<Boolean, String> {
        file.parentFile?.mkdirs()
        if (file.exists()) {
            return false to "القرص الافتراضي موجود مسبقاً ولن يُستبدل تلقائياً"
        }

        val prefs = VmPreferences(context)
        val engine = prefs.checkQemuEngine()
        val qemuImg = File(engine.qemuImgPath)

        if (preferQcow2 && NativeVmBridge.isLoaded && qemuImg.exists() && qemuImg.canExecute()) {
            val code = NativeVmBridge.nativeRunQemuImg(
                qemuImg.absolutePath,
                context.applicationInfo.nativeLibraryDir,
                arrayOf("create", "-f", "qcow2", file.absolutePath, "${sizeGb}G")
            )
            if (code == 0 && file.exists()) {
                AppLogger.info("DiskManager", "Created qcow2 disk ${file.name} (${sizeGb}G)")
                return true to "تم إنشاء قرص QCOW2 بحجم ${sizeGb} GB"
            }
            AppLogger.warn("DiskManager", "qemu-img create returned $code, falling back to sparse raw")
        }

        return try {
            val rawTarget = if (file.name.endsWith(".qcow2")) {
                File(file.parentFile, file.name.removeSuffix(".qcow2") + ".raw")
            } else file
            RandomAccessFile(rawTarget, "rw").use { raf ->
                raf.setLength(sizeGb.toLong() * 1024L * 1024L * 1024L)
            }
            true to "تم إنشاء قرص RAW متناثر (sparse) بحجم ${sizeGb} GB"
        } catch (e: Exception) {
            false to "فشل إنشاء القرص: ${e.message}"
        }
    }

    fun resizeDisk(file: File, newSizeGb: Int): Pair<Boolean, String> {
        if (!file.exists()) return false to "ملف القرص غير موجود"
        val prefs = VmPreferences(context)
        val engine = prefs.checkQemuEngine()
        val qemuImg = File(engine.qemuImgPath)
        val fmt = detectFormat(file)

        if (NativeVmBridge.isLoaded && qemuImg.exists() && qemuImg.canExecute()) {
            val code = NativeVmBridge.nativeRunQemuImg(
                qemuImg.absolutePath,
                context.applicationInfo.nativeLibraryDir,
                arrayOf("resize", file.absolutePath, "${newSizeGb}G")
            )
            return if (code == 0) {
                true to "تم توسيع القرص إلى ${newSizeGb} GB بنجاح"
            } else {
                false to "فشل qemu-img resize (رمز الخروج $code)"
            }
        }

        if (fmt == "raw") {
            return try {
                val targetBytes = newSizeGb.toLong() * 1024L * 1024L * 1024L
                if (targetBytes <= file.length()) {
                    false to "تقليص القرص غير مسموح تلقائياً حمايةً للبيانات"
                } else {
                    RandomAccessFile(file, "rw").use { it.setLength(targetBytes) }
                    true to "تم توسيع القرص RAW إلى ${newSizeGb} GB"
                }
            } catch (e: Exception) {
                false to "فشل التوسيع: ${e.message}"
            }
        }

        return false to "توسيع أقراص QCOW2 يتطلب وجود qemu-img ضمن المحرك"
    }

    fun listInstalledDistros(): List<InstalledDistro> {
        if (!registryFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(registryFile.readText())
            val result = mutableListOf<InstalledDistro>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val diskPath = o.optString("diskPath")
                val diskFile = File(diskPath)
                var allocMb = o.optLong("allocatedSizeMb", 0)
                var virtMb = o.optLong("virtualSizeMb", 0)
                if (diskFile.exists()) {
                    val info = NativeVmBridge.inspectDiskSafe(diskPath)
                    if (info != null && info.exists) {
                        allocMb = info.fileSizeBytes / (1024L * 1024L)
                        virtMb = info.virtualSizeBytes / (1024L * 1024L)
                    } else {
                        allocMb = diskFile.length() / (1024L * 1024L)
                        if (virtMb == 0L) virtMb = allocMb
                    }
                }
                result.add(
                    InstalledDistro(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        version = o.optString("version"),
                        diskPath = diskPath,
                        diskFormat = o.optString("diskFormat", "qcow2"),
                        seedIsoPath = o.optString("seedIsoPath", ""),
                        virtualSizeMb = virtMb,
                        allocatedSizeMb = allocMb,
                        installedAtMs = o.optLong("installedAtMs", 0L),
                        defaultUser = o.optString("defaultUser", "linux"),
                        sha256Verified = o.optBoolean("sha256Verified", false),
                        source = o.optString("source", "official")
                    )
                )
            }
            result
        } catch (e: Exception) {
            AppLogger.error("DiskManager", "Failed reading registry: ${e.message}")
            emptyList()
        }
    }

    fun registerDistro(distro: InstalledDistro) {
        val current = listInstalledDistros().filterNot { it.id == distro.id }.toMutableList()
        current.add(distro)
        saveRegistry(current)
    }

    /**
     * Explicit user-triggered deletion ONLY.
     */
    fun deleteDistroExplicitly(distroId: String, deleteDiskFile: Boolean): Boolean {
        val all = listInstalledDistros()
        val target = all.firstOrNull { it.id == distroId } ?: return false
        if (deleteDiskFile) {
            val df = File(target.diskPath)
            if (df.exists()) df.delete()
            if (target.seedIsoPath.isNotEmpty()) {
                val sf = File(target.seedIsoPath)
                if (sf.exists()) sf.delete()
            }
        }
        saveRegistry(all.filterNot { it.id == distroId })
        return true
    }

    private fun saveRegistry(list: List<InstalledDistro>) {
        val arr = JSONArray()
        for (d in list) {
            val o = JSONObject()
            o.put("id", d.id)
            o.put("name", d.name)
            o.put("version", d.version)
            o.put("diskPath", d.diskPath)
            o.put("diskFormat", d.diskFormat)
            o.put("seedIsoPath", d.seedIsoPath)
            o.put("virtualSizeMb", d.virtualSizeMb)
            o.put("allocatedSizeMb", d.allocatedSizeMb)
            o.put("installedAtMs", d.installedAtMs)
            o.put("defaultUser", d.defaultUser)
            o.put("sha256Verified", d.sha256Verified)
            o.put("source", d.source)
            arr.put(o)
        }
        registryFile.writeText(arr.toString(2))
    }
}
