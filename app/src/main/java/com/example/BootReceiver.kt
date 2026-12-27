package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Starts [ClipboardMonitorService] automatically after device boot or Direct Boot unlock
 * when both the user's service toggle and the auto-start preference are enabled and
 * `SYSTEM_ALERT_WINDOW` is granted.
 *
 * Designed for zero boot overhead: performs only device-protected boolean reads and returns
 * immediately without prompting the user.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) {
            return
        }

        if (!Prefs.isAutoStartOnBoot(context) || !Prefs.isServiceEnabled(context)) {
            return
        }

        if (!Settings.canDrawOverlays(context)) {
            // Silently skip and mark paused until the user re-grants permission in the UI.
            Prefs.setPausedForPermission(context, true)
            return
        }

        Prefs.setPausedForPermission(context, false)
        val serviceIntent = Intent(context, ClipboardMonitorService::class.java).apply {
            this.action = ClipboardMonitorService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Exception) {
            // Android 12+ may restrict FGS start from certain locked-boot states;
            // standard BOOT_COMPLETED after unlock will retry safely.
        }
    }
}
