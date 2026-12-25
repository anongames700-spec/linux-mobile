package org.linuxmobile.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.linuxmobile.core.util.AppLogger
import org.linuxmobile.core.util.LogEntry
import org.linuxmobile.core.util.LogLevel
import org.linuxmobile.databinding.ActivityLogsBinding

class LogsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogsBinding
    private var filter: LogLevel? = null

    private val listener: (LogEntry) -> Unit = {
        runOnUiThread { renderLogs() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLogsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnFilterAll.setOnClickListener { filter = null; renderLogs() }
        binding.btnFilterWarn.setOnClickListener { filter = LogLevel.WARN; renderLogs() }
        binding.btnFilterError.setOnClickListener { filter = LogLevel.ERROR; renderLogs() }

        binding.btnCopyLogs.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Linux Mobile Logs", binding.tvLogs.text))
            Toast.makeText(this, "تم نسخ السجلات", Toast.LENGTH_SHORT).show()
        }

        binding.btnShareLogs.setOnClickListener {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Linux Mobile Logs")
                putExtra(Intent.EXTRA_TEXT, binding.tvLogs.text.toString())
            }
            startActivity(Intent.createChooser(shareIntent, "مشاركة السجلات"))
        }

        binding.btnClearLogs.setOnClickListener {
            AppLogger.clear()
            renderLogs()
        }

        binding.btnLogsBack.setOnClickListener { finish() }
        renderLogs()
    }

    override fun onResume() {
        super.onResume()
        AppLogger.addListener(listener)
    }

    override fun onPause() {
        AppLogger.removeListener(listener)
        super.onPause()
    }

    private fun renderLogs() {
        val entries = AppLogger.getEntries(filter)
        binding.tvLogs.text = if (entries.isEmpty()) {
            "لا توجد سجلات مطابقة بعد."
        } else {
            entries.joinToString("\n") { it.format() }
        }
        binding.scrollLogs.post {
            binding.scrollLogs.fullScroll(android.view.View.FOCUS_DOWN)
        }
    }
}
