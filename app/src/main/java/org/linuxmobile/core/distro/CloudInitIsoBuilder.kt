package org.linuxmobile.core.distro

import org.linuxmobile.core.model.DistroProfile
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin ISO-9660 generator that produces a valid cloud-init NoCloud
 * seed image labeled "cidata" containing meta-data and user-data directly
 * on Android with zero external tools (no genisoimage / mkisofs needed).
 */
object CloudInitIsoBuilder {

    private const val SECTOR_SIZE = 2048
    private const val PVD_SECTOR = 16
    private const val TERMINATOR_SECTOR = 17
    private const val L_PATH_TABLE_SECTOR = 18
    private const val M_PATH_TABLE_SECTOR = 19
    private const val ROOT_DIR_SECTOR = 20
    private const val META_DATA_SECTOR = 21

    fun buildUserDataYaml(
        hostname: String,
        username: String,
        password: String,
        profile: DistroProfile
    ): String {
        val pkgLines = profile.cloudInitPackages.joinToString("\n") { "  - $it" }
        return buildString {
            appendLine("#cloud-config")
            appendLine("hostname: $hostname")
            appendLine("manage_etc_hosts: true")
            appendLine("users:")
            appendLine("  - name: $username")
            appendLine("    groups: sudo,adm,dialout,cdrom,audio,video,plugdev")
            appendLine("    shell: /bin/bash")
            appendLine("    sudo: ALL=(ALL) NOPASSWD:ALL")
            appendLine("    lock_passwd: false")
            appendLine("    plain_text_passwd: '$password'")
            appendLine("ssh_pwauth: true")
            appendLine("chpasswd:")
            appendLine("  expire: false")
            appendLine("  list: |")
            appendLine("    $username:$password")
            appendLine("package_update: true")
            appendLine("package_upgrade: false")
            appendLine("packages:")
            appendLine(pkgLines)
            appendLine("write_files:")
            appendLine("  - path: /etc/lightdm/lightdm.conf.d/50-autologin.conf")
            appendLine("    permissions: '0644'")
            appendLine("    content: |")
            appendLine("      [Seat:*]")
            appendLine("      autologin-user=$username")
            appendLine("      autologin-user-timeout=0")
            appendLine("      user-session=xfce")
            appendLine("  - path: /home/$username/.xsession")
            appendLine("    permissions: '0644'")
            appendLine("    content: |")
            appendLine("      exec startxfce4")
            appendLine("runcmd:")
            appendLine("  - chown $username:$username /home/$username/.xsession")
            appendLine("  - mkdir -p /home/$username/Shared")
            appendLine("  - chown $username:$username /home/$username/Shared")
            appendLine("  - systemctl set-default graphical.target")
            appendLine("  - systemctl enable lightdm")
            appendLine("  - systemctl restart lightdm || true")
            appendLine("final_message: 'Linux Mobile XFCE setup completed.'")
        }
    }

    fun buildMetaDataYaml(instanceId: String, hostname: String): String {
        return "instance-id: $instanceId\nlocal-hostname: $hostname\n"
    }

    /**
     * Generates a standards-compliant ISO-9660 volume labeled "cidata" containing
     * `meta-data` and `user-data` (and uppercase ISO-9660 identifiers compatible with cloud-init).
     */
    fun generateNoCloudIso(
        outputFile: File,
        metaDataContent: String,
        userDataContent: String,
        volumeId: String = "cidata"
    ) {
        val metaBytes = metaDataContent.toByteArray(StandardCharsets.UTF_8)
        val userBytes = userDataContent.toByteArray(StandardCharsets.UTF_8)

        val metaSectors = sectorsFor(metaBytes.size)
        val userDataSector = META_DATA_SECTOR + metaSectors
        val userSectors = sectorsFor(userBytes.size)
        val totalSectors = userDataSector + userSectors

        val rootDirBytes = buildRootDirectory(
            metaSector = META_DATA_SECTOR,
            metaSize = metaBytes.size,
            userSector = userDataSector,
            userSize = userBytes.size
        )

        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            val zeroSector = ByteArray(SECTOR_SIZE)
            // Sectors 0..15: System Area (zeros)
            repeat(PVD_SECTOR) { fos.write(zeroSector) }

            // Sector 16: Primary Volume Descriptor
            fos.write(buildPvd(volumeId, totalSectors, rootDirBytes.size))

            // Sector 17: Volume Descriptor Set Terminator
            val term = ByteArray(SECTOR_SIZE)
            term[0] = 255.toByte()
            "CD001".toByteArray(StandardCharsets.US_ASCII).copyInto(term, 1)
            term[6] = 1
            fos.write(term)

            // Sector 18: Type-L Path Table (little-endian)
            fos.write(buildPathTable(littleEndian = true))

            // Sector 19: Type-M Path Table (big-endian)
            fos.write(buildPathTable(littleEndian = false))

            // Sector 20: Root Directory Record
            fos.write(rootDirBytes)

            // Sectors 21.. : meta-data
            writePadded(fos, metaBytes, metaSectors * SECTOR_SIZE)

            // user-data
            writePadded(fos, userBytes, userSectors * SECTOR_SIZE)
        }
    }

    private fun sectorsFor(size: Int): Int = ((size + SECTOR_SIZE - 1) / SECTOR_SIZE).coerceAtLeast(1)

    private fun writePadded(fos: FileOutputStream, data: ByteArray, paddedLen: Int) {
        fos.write(data)
        val rem = paddedLen - data.size
        if (rem > 0) {
            fos.write(ByteArray(rem))
        }
    }

    private fun buildPvd(volumeId: String, totalSectors: Int, rootDirSize: Int): ByteArray {
        val b = ByteArray(SECTOR_SIZE)
        b[0] = 1 // Primary Volume Descriptor
        "CD001".toByteArray(StandardCharsets.US_ASCII).copyInto(b, 1)
        b[6] = 1 // version

        putStrA(b, 8, 32, "LINUX")
        // Keep exact lowercase/case as passed for cloud-init cidata matching
        putStrPadded(b, 40, 32, volumeId)

        putBoth32(b, 80, totalSectors)
        putBoth16(b, 120, 1) // volume set size
        putBoth16(b, 124, 1) // volume sequence number
        putBoth16(b, 128, SECTOR_SIZE) // logical block size

        // Path table size (root entry is 10 bytes)
        putBoth32(b, 132, 10)
        putLe32(b, 140, L_PATH_TABLE_SECTOR)
        putBe32(b, 148, M_PATH_TABLE_SECTOR)

        // Root directory record (34 bytes at offset 156)
        val rootRec = buildDirRecord(byteArrayOf(0), ROOT_DIR_SECTOR, rootDirSize, isDir = true)
        rootRec.copyInto(b, 156)

        putStrPadded(b, 190, 128, "")
        putStrPadded(b, 318, 128, "LINUX MOBILE")
        putStrPadded(b, 446, 128, "CLOUD-INIT")
        putStrPadded(b, 574, 128, "LINUX MOBILE ISO BUILDER")

        // File structure version
        b[881] = 1
        return b
    }

    private fun buildPathTable(littleEndian: Boolean): ByteArray {
        val b = ByteArray(SECTOR_SIZE)
        val buf = ByteBuffer.wrap(b).order(if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        buf.put(1.toByte()) // length of dir identifier
        buf.put(0.toByte()) // ext attr length
        buf.putInt(ROOT_DIR_SECTOR)
        buf.putShort(1.toShort()) // parent dir number (self)
        buf.put(0.toByte()) // root id
        buf.put(0.toByte()) // padding
        return b
    }

    private fun buildRootDirectory(
        metaSector: Int,
        metaSize: Int,
        userSector: Int,
        userSize: Int
    ): ByteArray {
        val b = ByteArray(SECTOR_SIZE)
        var off = 0

        // "." entry
        val selfRec = buildDirRecord(byteArrayOf(0), ROOT_DIR_SECTOR, SECTOR_SIZE, isDir = true)
        selfRec.copyInto(b, off); off += selfRec.size

        // ".." entry
        val parentRec = buildDirRecord(byteArrayOf(1), ROOT_DIR_SECTOR, SECTOR_SIZE, isDir = true)
        parentRec.copyInto(b, off); off += parentRec.size

        // meta-data (lowercase works with cloud-init NoCloud)
        val metaRec = buildDirRecord("meta-data".toByteArray(StandardCharsets.US_ASCII), metaSector, metaSize, isDir = false)
        metaRec.copyInto(b, off); off += metaRec.size

        // user-data
        val userRec = buildDirRecord("user-data".toByteArray(StandardCharsets.US_ASCII), userSector, userSize, isDir = false)
        userRec.copyInto(b, off)

        return b
    }

    private fun buildDirRecord(id: ByteArray, extentLba: Int, dataLen: Int, isDir: Boolean): ByteArray {
        val pad = if (id.size % 2 == 0) 1 else 0
        val recLen = 33 + id.size + pad
        val r = ByteArray(recLen)
        r[0] = recLen.toByte()
        r[1] = 0 // ext attr length
        putBoth32(r, 2, extentLba)
        putBoth32(r, 10, dataLen)
        // Recording date/time: 2026-12-25 12:00:00 UTC
        r[18] = (2026 - 1900).toByte()
        r[19] = 12.toByte()
        r[20] = 25.toByte()
        r[21] = 12.toByte()
        r[22] = 0.toByte()
        r[23] = 0.toByte()
        r[24] = 0.toByte()
        r[25] = if (isDir) 2.toByte() else 0.toByte()
        r[26] = 0; r[27] = 0
        putBoth16(r, 28, 1) // volume sequence
        r[32] = id.size.toByte()
        id.copyInto(r, 33)
        return r
    }

    private fun putStrA(dst: ByteArray, off: Int, len: Int, text: String) {
        putStrPadded(dst, off, len, text)
    }

    private fun putStrPadded(dst: ByteArray, off: Int, len: Int, text: String) {
        for (i in 0 until len) dst[off + i] = ' '.code.toByte()
        val src = text.toByteArray(StandardCharsets.US_ASCII)
        src.copyInto(dst, off, 0, minOf(src.size, len))
    }

    private fun putLe32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun putBe32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = ((v ushr 24) and 0xFF).toByte()
        dst[off + 1] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 3] = (v and 0xFF).toByte()
    }

    private fun putBoth32(dst: ByteArray, off: Int, v: Int) {
        putLe32(dst, off, v)
        putBe32(dst, off + 4, v)
    }

    private fun putBoth16(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 3] = (v and 0xFF).toByte()
    }
}
