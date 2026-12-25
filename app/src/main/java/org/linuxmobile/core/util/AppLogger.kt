package org.linuxmobile.core.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun format(): String = "[$timestamp] [${level.name}] [$tag] $message"
}

/**
 * Thread-safe application & QEMU diagnostic logger with ring buffer and file persistence.
 */
object AppLogger {

    private const val MAX_ENTRIES = 800
    private val dateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val entries = ArrayDeque<LogEntry>(MAX_ENTRIES)
    private val listeners = CopyOnWriteArrayList<(LogEntry) -> Unit>()
    private var logFile: File? = null

    fun init(context: Context) {
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        logFile = File(dir, "linuxmobile.log")
    }

    fun info(tag: String, msg: String) = log(LogLevel.INFO, tag, msg)
    fun warn(tag: String, msg: String) = log(LogLevel.WARN, tag, msg)
    fun error(tag: String, msg: String) = log(LogLevel.ERROR, tag, msg)

    @Synchronized
    fun log(level: LogLevel, tag: String, message: String) {
        val ts = dateFormat.format(Date())
        val entry = LogEntry(ts, level, tag, message)
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirst()
        }
        entries.addLast(entry)

        try {
            val f = logFile
            if (f != null) {
                if (f.exists() && f.length() > 2 * 1024 * 1024) {
                    f.writeText("")
                }
                f.appendText(entry.format() + "\n")
            }
        } catch (_: Exception) {
        }

        for (l in listeners) {
            l(entry)
        }
    }

    @Synchronized
    fun getEntries(filterLevel: LogLevel? = null): List<LogEntry> {
        return if (filterLevel == null) {
            entries.toList()
        } else {
            entries.filter { it.level == filterLevel }
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        try {
            logFile?.writeText("")
        } catch (_: Exception) {
        }
    }

    fun getLogFile(): File? = logFile

    fun addListener(listener: (LogEntry) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (LogEntry) -> Unit) {
        listeners.remove(listener)
    }
}
