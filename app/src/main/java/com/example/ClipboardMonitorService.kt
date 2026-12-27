package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runtime state emitted by [ClipboardMonitorService] for reactive UI rendering.
 */
enum class MonitorStatus {
    STOPPED,
    RUNNING,
    PAUSED_NO_OVERLAY
}

/**
 * Event-driven foreground service monitoring `ClipboardManager.OnPrimaryClipChangedListener`.
 *
 * Resource discipline:
 * - Zero WakeLocks, zero polling loops, zero idle threads.
 * - Silent `IMPORTANCE_MIN` persistent notification (no sound, no vibration, no LED).
 * - Checks `SYSTEM_ALERT_WINDOW` at startup and on every clipboard event; pauses cleanly
 *   if permission is revoked mid-service.
 * - Uses `START_NOT_STICKY` so user-initiated stops never auto-restart behind the user's back.
 */
class ClipboardMonitorService : Service() {

    private val saveClipUseCase = SaveClipUseCase()
    private var clipboardManager: ClipboardManager? = null
    private var floatingButtonController: FloatingButtonController? = null

    private var lastClipHash: String? = null
    private var latestClipText: String? = null
    private var isListenerRegistered = false

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        onPrimaryClipChanged()
    }

    override fun onCreate() {
        super.onCreate()
        ensureSilentNotificationChannel(this)
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        floatingButtonController = FloatingButtonController(this) {
            handleFloatingButtonTap()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setServiceEnabled(this, false)
            Prefs.setPausedForPermission(this, false)
            stopSelfAndCleanup(MonitorStatus.STOPPED)
            return START_NOT_STICKY
        }

        // Must enter foreground quickly on Android 8+ even if we immediately bail out.
        startForegroundCompat(buildSilentNotification())

        if (!Settings.canDrawOverlays(this)) {
            Prefs.setPausedForPermission(this, true)
            stopSelfAndCleanup(MonitorStatus.PAUSED_NO_OVERLAY)
            return START_NOT_STICKY
        }

        Prefs.setServiceEnabled(this, true)
        Prefs.setPausedForPermission(this, false)
        registerClipboardListener()
        _status.value = MonitorStatus.RUNNING
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        unregisterClipboardListener()
        floatingButtonController?.removeImmediately()
        floatingButtonController = null
        lastClipHash = null
        latestClipText = null
        if (_status.value == MonitorStatus.RUNNING) {
            _status.value = if (Prefs.isPausedForPermission(this)) {
                MonitorStatus.PAUSED_NO_OVERLAY
            } else {
                MonitorStatus.STOPPED
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Processes a single clipboard change event (also invoked directly in unit tests). */
    internal fun onPrimaryClipChanged() {
        if (!Settings.canDrawOverlays(this)) {
            Prefs.setPausedForPermission(this, true)
            stopSelfAndCleanup(MonitorStatus.PAUSED_NO_OVERLAY)
            return
        }

        val clip = try {
            clipboardManager?.primaryClip
        } catch (_: SecurityException) {
            null
        }
        val text = saveClipUseCase.extractClipText(this, clip) ?: return

        val hash = saveClipUseCase.hashContent(text)
        if (hash == lastClipHash) {
            // Ignore identical consecutive clips silently.
            return
        }

        lastClipHash = hash
        latestClipText = text
        val shown = floatingButtonController?.show() ?: false
        if (!shown && !Settings.canDrawOverlays(this)) {
            Prefs.setPausedForPermission(this, true)
            stopSelfAndCleanup(MonitorStatus.PAUSED_NO_OVERLAY)
        }
    }

    private fun handleFloatingButtonTap() {
        // Capture text at tap time so later clipboard edits never overwrite what gets saved.
        val capturedText = latestClipText
            ?: runCatching {
                saveClipUseCase.extractClipText(this, clipboardManager?.primaryClip)
            }.getOrNull()
            ?: return

        val timestampMs = System.currentTimeMillis()
        val token = PendingClipStore.put(capturedText)
        val launchIntent = SaveClipActivity.createIntent(this, token, timestampMs)
        try {
            startActivity(launchIntent)
        } catch (_: Exception) {
            PendingClipStore.remove(token)
        }
    }

    private fun registerClipboardListener() {
        if (isListenerRegistered) return
        val manager = clipboardManager ?: return
        try {
            manager.addPrimaryClipChangedListener(clipChangedListener)
            isListenerRegistered = true
        } catch (_: SecurityException) {
            isListenerRegistered = false
        }
    }

    private fun unregisterClipboardListener() {
        if (!isListenerRegistered) return
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
            // Safe cleanup even if system service was torn down.
        } finally {
            isListenerRegistered = false
        }
    }

    private fun stopSelfAndCleanup(targetStatus: MonitorStatus) {
        unregisterClipboardListener()
        floatingButtonController?.removeImmediately()
        _status.value = targetStatus
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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

    private fun buildSilentNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_clip)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(contentPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "clipmd_monitor_silent"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.example.action.START_CLIP_MONITOR"
        const val ACTION_STOP = "com.example.action.STOP_CLIP_MONITOR"

        private val _status = MutableStateFlow(MonitorStatus.STOPPED)
        val status: StateFlow<MonitorStatus> = _status.asStateFlow()

        /** Creates the silent `IMPORTANCE_MIN` notification channel if it does not exist. */
        fun ensureSilentNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = context.getString(R.string.notif_channel_description)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            manager.createNotificationChannel(channel)
        }

        /** Starts the foreground monitor service if overlay permission is granted. */
        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) {
                Prefs.setPausedForPermission(context, true)
                _status.value = MonitorStatus.PAUSED_NO_OVERLAY
                return false
            }
            val intent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ACTION_START
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: Exception) {
                false
            }
        }

        /** Stops the foreground monitor service cleanly without auto-restart. */
        fun stop(context: Context) {
            Prefs.setServiceEnabled(context, false)
            Prefs.setPausedForPermission(context, false)
            _status.value = MonitorStatus.STOPPED
            val intent = Intent(context, ClipboardMonitorService::class.java)
            context.stopService(intent)
        }

        /** Synchronizes [status] when the UI resumes after returning from system settings. */
        fun syncStatus(context: Context) {
            if (_status.value == MonitorStatus.RUNNING && !Settings.canDrawOverlays(context)) {
                Prefs.setPausedForPermission(context, true)
                context.stopService(Intent(context, ClipboardMonitorService::class.java))
                _status.value = MonitorStatus.PAUSED_NO_OVERLAY
            } else if (_status.value != MonitorStatus.RUNNING) {
                _status.value = if (Prefs.isPausedForPermission(context)) {
                    MonitorStatus.PAUSED_NO_OVERLAY
                } else {
                    MonitorStatus.STOPPED
                }
            }
        }
    }
}
