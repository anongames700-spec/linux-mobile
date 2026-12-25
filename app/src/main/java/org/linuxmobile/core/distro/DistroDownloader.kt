package org.linuxmobile.core.distro

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real resumable downloader with official SHA-256 / SHA-512 checksum verification
 * and SAF document importer for existing disk images.
 */
object DistroDownloader {

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val phase: String
    )

    data class VerifyResult(
        val verified: Boolean,
        val algorithm: String,
        val expected: String,
        val actual: String,
        val message: String
    )

    fun downloadWithResume(
        urlStr: String,
        destination: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Progress) -> Unit
    ) {
        destination.parentFile?.mkdirs()
        val partFile = File(destination.parentFile, "${destination.name}.part")
        var existing = if (partFile.exists()) partFile.length() else 0L

        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 30000
            if (existing > 0) {
                setRequestProperty("Range", "bytes=$existing-")
            }
        }

        val responseCode = conn.responseCode
        val append = responseCode == HttpURLConnection.HTTP_PARTIAL
        if (responseCode != HttpURLConnection.HTTP_OK && !append) {
            conn.disconnect()
            throw RuntimeException("فشل التنزيل (HTTP $responseCode): $urlStr")
        }
        if (!append) existing = 0L

        val contentLen = conn.contentLengthLong
        val totalBytes = if (contentLen > 0) existing + contentLen else -1L

        val startTime = System.currentTimeMillis()
        var sessionBytes = 0L
        var lastEmit = 0L

        conn.inputStream.use { input ->
            RandomAccessFile(partFile, "rw").use { raf ->
                if (append) raf.seek(existing) else raf.setLength(0)
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelFlag.get()) {
                        conn.disconnect()
                        throw InterruptedException("تم إلغاء التنزيل")
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    raf.write(buf, 0, n)
                    sessionBytes += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 250) {
                        val elapsedSec = ((now - startTime) / 1000.0).coerceAtLeast(0.1)
                        onProgress(
                            Progress(
                                downloadedBytes = existing + sessionBytes,
                                totalBytes = totalBytes,
                                speedBytesPerSec = (sessionBytes / elapsedSec).toLong(),
                                phase = "downloading"
                            )
                        )
                        lastEmit = now
                    }
                }
            }
        }
        conn.disconnect()

        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
        onProgress(Progress(destination.length(), destination.length(), 0, "downloaded"))
    }

    fun fetchExpectedChecksum(checksumUrl: String, targetFilename: String): Pair<String, String>? {
        val conn = (URL(checksumUrl).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 15000
            readTimeout = 20000
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val algo = if (checksumUrl.contains("SHA512", ignoreCase = true)) "SHA-512" else "SHA-256"
            BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                reader.lineSequence().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.contains(targetFilename)) {
                        val parts = trimmed.split(Regex("\\s+"))
                        if (parts.size >= 2) {
                            val hash = parts[0].lowercase()
                            val expectedLen = if (algo == "SHA-512") 128 else 64
                            if (hash.length == expectedLen && hash.all { it in '0'..'9' || it in 'a'..'f' }) {
                                return algo to hash
                            }
                        }
                    }
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    fun computeDigest(file: File, algorithm: String = "SHA-256", cancelFlag: AtomicBoolean? = null): String {
        val md = MessageDigest.getInstance(algorithm)
        FileInputStream(file).use { fis ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                if (cancelFlag?.get() == true) {
                    throw InterruptedException("تم إلغاء التحقق من البصمة")
                }
                val n = fis.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifyFileChecksum(
        file: File,
        checksumUrl: String,
        targetFilename: String,
        cancelFlag: AtomicBoolean? = null
    ): VerifyResult {
        val expectedPair = fetchExpectedChecksum(checksumUrl, targetFilename)
            ?: return VerifyResult(
                verified = false,
                algorithm = "SHA-256",
                expected = "",
                actual = "",
                message = "تعذر جلب ملف التحقق الرسمي ($checksumUrl)"
            )
        val (algo, expected) = expectedPair
        val actual = computeDigest(file, algo, cancelFlag)
        val ok = actual.equals(expected, ignoreCase = true)
        return VerifyResult(
            verified = ok,
            algorithm = algo,
            expected = expected,
            actual = actual,
            message = if (ok) "تم التحقق من سلامة الصورة بنجاح ($algo)" else "فشل التحقق! بصمة $algo غير مطابقة"
        )
    }

    fun importFromUri(
        context: Context,
        uri: Uri,
        destination: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Long) -> Unit
    ) {
        destination.parentFile?.mkdirs()
        val tempFile = File(destination.parentFile, "${destination.name}.importing")
        var copied = 0L
        var lastEmit = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    if (cancelFlag.get()) {
                        tempFile.delete()
                        throw InterruptedException("تم إلغاء الاستيراد")
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    copied += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 250) {
                        onProgress(copied)
                        lastEmit = now
                    }
                }
            }
        } ?: throw RuntimeException("تعذر فتح الملف المحدد للاستيراد")

        if (destination.exists()) {
            // Never silently overwrite an existing user image
            throw IllegalStateException("يوجد ملف صورة بنفس الاسم مسبقاً: ${destination.name}")
        }
        if (!tempFile.renameTo(destination)) {
            tempFile.copyTo(destination, overwrite = false)
            tempFile.delete()
        }
        onProgress(copied)
    }
}
