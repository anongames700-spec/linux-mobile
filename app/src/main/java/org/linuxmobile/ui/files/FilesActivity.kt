package org.linuxmobile.ui.files

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivityFilesBinding
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class FilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFilesBinding
    private lateinit var vmManager: VmManager
    private var pendingExportFile: File? = null

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importIntoShared(uri)
    }

    private val exportFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        val src = pendingExportFile ?: return@registerForActivityResult
        if (uri != null) exportFromShared(src, uri)
        pendingExportFile = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        val sharedDir = vmManager.preferences.getSharedDir()
        binding.tvSharedPath.text =
            "المجلد المشترك: ${sharedDir.absolutePath}\nيظهر داخل Linux عبر VirtIO-9p (mount -t 9p android_shared ~/Shared) أو VVFAT، كما يمكنك المزامنة الحية عبر SFTP إلى 127.0.0.1:2222."

        binding.btnImportFile.setOnClickListener { importFileLauncher.launch(arrayOf("*/*")) }
        binding.btnFilesBack.setOnClickListener { finish() }
        renderFiles()
    }

    private fun importIntoShared(uri: Uri) {
        val name = queryDisplayName(uri) ?: "file_${System.currentTimeMillis()}"
        val target = File(vmManager.preferences.getSharedDir(), name)
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
            Toast.makeText(this, "تم استيراد $name", Toast.LENGTH_SHORT).show()
            renderFiles()
        } catch (e: Exception) {
            Toast.makeText(this, "فشل الاستيراد: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportFromShared(src: File, dstUri: Uri) {
        try {
            FileInputStream(src).use { input ->
                contentResolver.openOutputStream(dstUri)?.use { output -> input.copyTo(output) }
            }
            Toast.makeText(this, "تم تصدير ${src.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "فشل التصدير: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }

    private fun renderFiles() {
        binding.containerFiles.removeAllViews()
        val files = vmManager.preferences.getSharedDir().listFiles()?.sortedBy { it.name } ?: emptyList()

        if (files.isEmpty()) {
            val tv = TextView(this).apply {
                text = "المجلد المشترك فارغ حالياً."
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(16, 32, 16, 32)
            }
            binding.containerFiles.addView(tv)
            return
        }

        for (f in files) {
            val card = MaterialCardView(this).apply {
                radius = 18f
                setCardBackgroundColor(Color.parseColor("#1E293B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 14 }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(24, 18, 18, 18)
            }
            val label = TextView(this).apply {
                text = "${f.name}\n${f.length() / 1024} KB"
                setTextColor(Color.WHITE)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnExport = Button(this).apply {
                text = "تصدير"
                setOnClickListener {
                    pendingExportFile = f
                    exportFileLauncher.launch(f.name)
                }
            }
            row.addView(label)
            row.addView(btnExport)
            card.addView(row)
            binding.containerFiles.addView(card)
        }
    }
}
