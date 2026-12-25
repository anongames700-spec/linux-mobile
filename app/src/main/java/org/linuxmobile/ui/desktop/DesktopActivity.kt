package org.linuxmobile.ui.desktop

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.linuxmobile.core.vnc.KeysymMap
import org.linuxmobile.core.vnc.RfbClient
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.databinding.ActivityDesktopBinding

/**
 * Fullscreen Linux desktop viewer using the built-in RFB 3.8 client.
 * No external VNC app required.
 */
class DesktopActivity : AppCompatActivity(), RfbClient.Listener {

    private lateinit var binding: ActivityDesktopBinding
    private lateinit var vmManager: VmManager
    private var rfbClient: RfbClient? = null

    private var ctrlLatched = false
    private var altLatched = false
    private var superLatched = false
    private var isLandscape = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDesktopBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vmManager = VmManager.getInstance(this)
        hideSystemBars()
        setupToolbar()
        setupExtraKeys()
        connectVnc()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupToolbar() {
        binding.btnDeskBack.setOnClickListener { finish() }

        binding.btnHideToolbar.setOnClickListener {
            binding.toolbarContainer.visibility = View.GONE
            binding.btnToggleToolbar.visibility = View.VISIBLE
        }
        binding.btnToggleToolbar.setOnClickListener {
            val showing = binding.toolbarContainer.visibility == View.VISIBLE
            binding.toolbarContainer.visibility = if (showing) View.GONE else View.VISIBLE
        }

        binding.btnToggleKeyboard.setOnClickListener {
            binding.desktopView.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(binding.desktopView, InputMethodManager.SHOW_FORCED)
        }

        binding.btnToggleTrackpad.setOnClickListener {
            val next = !binding.desktopView.trackpadMode
            binding.desktopView.trackpadMode = next
            binding.btnToggleTrackpad.text = if (next) "فأرة: لوحة لمس" else "فأرة: لمس"
            binding.desktopView.invalidate()
        }

        binding.btnClipboardSend.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.isNotEmpty()) {
                rfbClient?.sendClientCutText(text)
                // Also type short ASCII text directly if user prefers paste
                Toast.makeText(this, "تم إرسال الحافظة إلى Linux", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnRotate.setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }

        binding.btnResetZoom.setOnClickListener {
            binding.desktopView.resetZoom()
        }

        binding.btnReconnect.setOnClickListener {
            connectVnc()
        }
    }

    private fun setupExtraKeys() {
        val keys: List<Pair<String, () -> Unit>> = listOf(
            "Esc" to { rfbClient?.sendKeyPress(KeysymMap.XK_ESCAPE) },
            "Tab" to { rfbClient?.sendKeyPress(KeysymMap.XK_TAB) },
            "Ctrl" to {
                ctrlLatched = !ctrlLatched
                rfbClient?.sendKeyEvent(KeysymMap.XK_CONTROL_L, ctrlLatched)
                Toast.makeText(this, if (ctrlLatched) "Ctrl ON" else "Ctrl OFF", Toast.LENGTH_SHORT).show()
            },
            "Alt" to {
                altLatched = !altLatched
                rfbClient?.sendKeyEvent(KeysymMap.XK_ALT_L, altLatched)
                Toast.makeText(this, if (altLatched) "Alt ON" else "Alt OFF", Toast.LENGTH_SHORT).show()
            },
            "Super" to {
                superLatched = !superLatched
                rfbClient?.sendKeyEvent(KeysymMap.XK_SUPER_L, superLatched)
                Toast.makeText(this, if (superLatched) "Super ON" else "Super OFF", Toast.LENGTH_SHORT).show()
            },
            "Ctrl+C" to { sendCombo(KeysymMap.XK_CONTROL_L, 'c'.code) },
            "Ctrl+V" to { sendCombo(KeysymMap.XK_CONTROL_L, 'v'.code) },
            "Ctrl+Alt+T" to { sendTriple(KeysymMap.XK_CONTROL_L, KeysymMap.XK_ALT_L, 't'.code) },
            "↑" to { rfbClient?.sendKeyPress(KeysymMap.XK_UP) },
            "↓" to { rfbClient?.sendKeyPress(KeysymMap.XK_DOWN) },
            "←" to { rfbClient?.sendKeyPress(KeysymMap.XK_LEFT) },
            "→" to { rfbClient?.sendKeyPress(KeysymMap.XK_RIGHT) },
            "F1" to { rfbClient?.sendKeyPress(KeysymMap.XK_F1) },
            "F2" to { rfbClient?.sendKeyPress(KeysymMap.XK_F2) },
            "F4" to { rfbClient?.sendKeyPress(KeysymMap.XK_F4) },
            "F5" to { rfbClient?.sendKeyPress(KeysymMap.XK_F5) },
            "F11" to { rfbClient?.sendKeyPress(KeysymMap.XK_F11) }
        )

        for ((label, action) in keys) {
            val btn = Button(this).apply {
                text = label
                textSize = 11f
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                setPadding(20, 4, 20, 4)
                setOnClickListener { action() }
            }
            binding.extraKeysContainer.addView(btn)
        }
    }

    private fun sendCombo(mod: Int, key: Int) {
        val c = rfbClient ?: return
        c.sendKeyEvent(mod, true)
        c.sendKeyPress(key)
        c.sendKeyEvent(mod, false)
    }

    private fun sendTriple(mod1: Int, mod2: Int, key: Int) {
        val c = rfbClient ?: return
        c.sendKeyEvent(mod1, true)
        c.sendKeyEvent(mod2, true)
        c.sendKeyPress(key)
        c.sendKeyEvent(mod2, false)
        c.sendKeyEvent(mod1, false)
    }

    private fun connectVnc() {
        rfbClient?.disconnect()
        val caps = vmManager.preferences.probeDeviceCapabilities()
        val cfg = vmManager.preferences.loadVmConfig(caps)
        binding.tvConnectionStatus.visibility = View.VISIBLE
        binding.tvConnectionStatus.text = "جاري الاتصال بـ 127.0.0.1:${cfg.vncPort} …"

        val client = RfbClient("127.0.0.1", cfg.vncPort, this)
        rfbClient = client
        binding.desktopView.rfbClient = client
        client.connect()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        val keysym = KeysymMap.fromAndroidKeyEvent(event)
        if (keysym != 0 && rfbClient != null) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                rfbClient?.sendKeyEvent(keysym, true)
                return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                rfbClient?.sendKeyEvent(keysym, false)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onConnected(width: Int, height: Int, desktopName: String) {
        runOnUiThread {
            binding.tvConnectionStatus.visibility = View.GONE
            Toast.makeText(this, "متصل: $desktopName (${width}×${height})", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDesktopResized(width: Int, height: Int) {
        runOnUiThread {
            Toast.makeText(this, "تم تغيير الدقة إلى ${width}×${height}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onFramebufferUpdated(pixels: IntArray, width: Int, height: Int) {
        binding.desktopView.updateFramebuffer(pixels, width, height)
    }

    override fun onServerCutText(text: String) {
        runOnUiThread {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Linux Mobile", text))
        }
    }

    override fun onDisconnected(reason: String) {
        runOnUiThread {
            binding.tvConnectionStatus.visibility = View.VISIBLE
            binding.tvConnectionStatus.text = "انقطع الاتصال بسطح المكتب: $reason\nاضغط «إعادة اتصال» بعد اكتمال إقلاع Linux."
        }
    }

    override fun onDestroy() {
        rfbClient?.disconnect()
        binding.desktopView.clearDisplay()
        super.onDestroy()
    }
}
