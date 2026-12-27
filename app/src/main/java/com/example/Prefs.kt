package com.example

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight SharedPreferences wrapper using device-protected storage on API 24+
 * so [BootReceiver] can safely read preferences during Direct Boot
 * (`ACTION_LOCKED_BOOT_COMPLETED`) before the user unlocks the device.
 */
object Prefs {

    private const val PREFS_NAME = "clipmd_prefs"

    private const val KEY_SERVICE_ENABLED = "service_enabled"
    private const val KEY_AUTO_START_ON_BOOT = "auto_start_on_boot"
    private const val KEY_PREPEND_YAML = "prepend_yaml"
    private const val KEY_PAUSED_FOR_PERMISSION = "paused_for_permission"

    private fun prefs(context: Context): SharedPreferences {
        val appContext = context.applicationContext ?: context
        val storageContext = runCatching {
            if (!appContext.isDeviceProtectedStorage) {
                appContext.createDeviceProtectedStorageContext().also { dpContext ->
                    // Migrate any legacy credential-encrypted preferences once unlocked.
                    dpContext.moveSharedPreferencesFrom(appContext, PREFS_NAME)
                }
            } else {
                appContext
            }
        }.getOrDefault(appContext)
        return storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** Returns whether the user has enabled the clipboard monitor service. */
    fun isServiceEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SERVICE_ENABLED, false)

    /** Persists whether the clipboard monitor service is enabled. */
    fun setServiceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SERVICE_ENABLED, enabled).apply()
    }

    /** Returns whether auto-start on boot is enabled (default: true). */
    fun isAutoStartOnBoot(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_START_ON_BOOT, true)

    /** Persists the auto-start on boot preference. */
    fun setAutoStartOnBoot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_START_ON_BOOT, enabled).apply()
    }

    /** Returns whether a minimal YAML front-matter header is prepended (default: true). */
    fun isPrependYaml(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PREPEND_YAML, true)

    /** Persists the YAML front-matter header preference. */
    fun setPrependYaml(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PREPEND_YAML, enabled).apply()
    }

    /**
     * Returns true when the service was paused automatically because
     * `SYSTEM_ALERT_WINDOW` was revoked.
     */
    fun isPausedForPermission(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PAUSED_FOR_PERMISSION, false)

    /** Persists whether the service is paused waiting for overlay permission. */
    fun setPausedForPermission(context: Context, paused: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAUSED_FOR_PERMISSION, paused).apply()
    }
}
