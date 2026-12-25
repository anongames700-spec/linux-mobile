package org.linuxmobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import org.linuxmobile.R
import org.linuxmobile.core.model.VmState
import org.linuxmobile.core.model.VmTelemetry
import org.linuxmobile.core.util.AppLogger
import org.linuxmobile.core.vm.VmManager
import org.linuxmobile.ui.desktop.DesktopActivity
import org.linuxmobile.ui.main.MainActivity

/**
 * Foreground service keeping the QEMU Linux VM alive reliably on Android 8–15,
 * managing WakeLock, thermal throttling warnings, and low-memory protection
 * to minimize the risk of qcow2 corruption by LMK.
 */
class VmForegroundService : Service() {

    private lateinit var vmManager: VmManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    private val telemetryListener: (VmTelemetry) -> Unit = { t ->
        updateNotification(t)
        when (t.state) {
            VmState.STARTING, VmState.RUNNING -> acquireWakeLock()
            VmState.PAUSED, VmState.STOPPED, VmState.ERROR -> releaseWakeLock()
            else -> Unit
        }
        if (t.state == VmState.STOPPED && t.pid <= 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        vmManager = VmManager.getInstance(this)
        createNotificationChannel()
        registerThermalMonitor()
        vmManager.addListener(telemetryListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_VM -> {
                startForegroundCompat(buildNotification(vmManager.telemetry))
                Thread {
                    val (ok, msg) = vmManager.startVm()
                    if (!ok) {
                        AppLogger.error("VmService", "Start failed: $msg")
                        updateNotification(vmManager.telemetry)
                    }
                }.start()
            }
            ACTION_STOP_VM -> {
                Thread { vmManager.stopVm(force = false) }.start()
            }
            ACTION_FORCE_STOP_VM -> {
                Thread { vmManager.stopVm(force = true) }.start()
            }
            ACTION_PAUSE_VM -> {
                Thread { vmManager.pauseVm() }.start()
            }
            ACTION_RESUME_VM -> {
                Thread { vmManager.resumeVm() }.start()
            }
            else -> {
                startForegroundCompat(buildNotification(vmManager.telemetry))
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LinuxMobile::VmWakeLock").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L) // Safety ceiling: 6 hours
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun registerThermalMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                if (status >= PowerManager.THERMAL_STATUS_SEVERE &&
                    vmManager.telemetry.state == VmState.RUNNING
                ) {
                    val caps = vmManager.preferences.probeDeviceCapabilities()
                    val cfg = vmManager.preferences.loadVmConfig(caps)
                    AppLogger.warn("VmService", "Thermal status SEVERE ($status) detected")
                    if (cfg.autoPauseThermal) {
                        AppLogger.warn("VmService", "Auto-pausing VM to protect device thermals")
                        Thread { vmManager.pauseVm() }.start()
                    }
                }
            }
            pm.addThermalStatusListener(listener)
            thermalListener = listener
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL &&
            vmManager.telemetry.state == VmState.RUNNING
        ) {
            val caps = vmManager.preferences.probeDeviceCapabilities()
            val cfg = vmManager.preferences.loadVmConfig(caps)
            AppLogger.warn("VmService", "Critical memory pressure (level=$level)")
            if (cfg.autoPauseLowMemory) {
                AppLogger.warn("VmService", "Auto-pausing VM to reduce LMK disk-corruption risk")
                Thread { vmManager.pauseVm() }.start()
            }
        }
    }

    override fun onDestroy() {
        vmManager.removeListener(telemetryListener)
        releaseWakeLock()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            thermalListener?.let {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.removeThermalStatusListener(it)
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(t: VmTelemetry): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openDesktop = PendingIntent.getActivity(
            this, 1,
            Intent(this, DesktopActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, VmForegroundService::class.java).apply { action = ACTION_STOP_VM },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stateText = when (t.state) {
            VmState.STARTING -> getString(R.string.state_starting)
            VmState.RUNNING -> "${getString(R.string.state_running)} • ${t.vmRssMb} MB • ${"%.0f".format(t.vmCpuPercent)}%"
            VmState.PAUSED -> getString(R.string.state_paused)
            VmState.STOPPING -> getString(R.string.state_stopping)
            VmState.ERROR -> t.lastError.ifEmpty { getString(R.string.state_error) }
            VmState.STOPPED -> getString(R.string.state_stopped)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(stateText)
            .setContentIntent(openApp)
            .setOngoing(t.state == VmState.STARTING || t.state == VmState.RUNNING || t.state == VmState.PAUSED)
            .setOnlyAlertOnce(true)

        if (t.state == VmState.RUNNING) {
            builder.addAction(0, getString(R.string.action_open_desktop), openDesktop)
        }
        if (t.state == VmState.STARTING || t.state == VmState.RUNNING || t.state == VmState.PAUSED) {
            builder.addAction(0, getString(R.string.action_stop), stopIntent)
        }
        return builder.build()
    }

    private fun updateNotification(t: VmTelemetry) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(t))
    }

    companion object {
        const val CHANNEL_ID = "linux_mobile_vm_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START_VM = "org.linuxmobile.action.START_VM"
        const val ACTION_STOP_VM = "org.linuxmobile.action.STOP_VM"
        const val ACTION_FORCE_STOP_VM = "org.linuxmobile.action.FORCE_STOP_VM"
        const val ACTION_PAUSE_VM = "org.linuxmobile.action.PAUSE_VM"
        const val ACTION_RESUME_VM = "org.linuxmobile.action.RESUME_VM"

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, VmForegroundService::class.java).apply { this.action = action }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && action == ACTION_START_VM) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
