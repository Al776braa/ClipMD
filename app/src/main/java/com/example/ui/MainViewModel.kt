package com.example.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ClipboardMonitorService
import com.example.MonitorStatus
import com.example.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single immutable UI state driving [MainActivity].
 */
data class MainUiState(
    val monitorStatus: MonitorStatus = MonitorStatus.STOPPED,
    val hasOverlayPermission: Boolean = false,
    val needsNotificationPermission: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val prependYaml: Boolean = true,
    val yamlPreviewTimestamp: String = ""
) {
    val isServiceRunning: Boolean
        get() = monitorStatus == MonitorStatus.RUNNING
}

/**
 * Coordinates permission checks, persisted preferences, and service start/stop actions.
 */
class MainViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState(yamlPreviewTimestamp = currentIsoTimestamp()))
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            ClipboardMonitorService.status.collect { status ->
                _uiState.update { it.copy(monitorStatus = status) }
            }
        }
    }

    /** Re-reads overlay permission, notification permission, preferences, and service status. */
    fun refresh(context: Context) {
        ClipboardMonitorService.syncStatus(context)
        val hasOverlay = Settings.canDrawOverlays(context)
        val needsNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        _uiState.update {
            it.copy(
                monitorStatus = ClipboardMonitorService.status.value,
                hasOverlayPermission = hasOverlay,
                needsNotificationPermission = needsNotifications,
                autoStartOnBoot = Prefs.isAutoStartOnBoot(context),
                prependYaml = Prefs.isPrependYaml(context),
                yamlPreviewTimestamp = currentIsoTimestamp()
            )
        }
    }

    /**
     * Attempts to start or stop [ClipboardMonitorService].
     * Returns `false` if starting was refused because overlay permission is missing.
     */
    fun onToggleService(context: Context, enable: Boolean): Boolean {
        return if (enable) {
            if (!Settings.canDrawOverlays(context)) {
                Prefs.setPausedForPermission(context, true)
                _uiState.update {
                    it.copy(
                        hasOverlayPermission = false,
                        monitorStatus = MonitorStatus.PAUSED_NO_OVERLAY
                    )
                }
                false
            } else {
                val started = ClipboardMonitorService.start(context)
                refresh(context)
                started
            }
        } else {
            ClipboardMonitorService.stop(context)
            refresh(context)
            true
        }
    }

    /** Updates the persisted auto-start on boot preference. */
    fun onToggleAutoStart(context: Context, enabled: Boolean) {
        Prefs.setAutoStartOnBoot(context, enabled)
        _uiState.update { it.copy(autoStartOnBoot = enabled) }
    }

    /** Updates the persisted YAML front-matter header preference. */
    fun onTogglePrependYaml(context: Context, enabled: Boolean) {
        Prefs.setPrependYaml(context, enabled)
        _uiState.update {
            it.copy(
                prependYaml = enabled,
                yamlPreviewTimestamp = currentIsoTimestamp()
            )
        }
    }

    private fun currentIsoTimestamp(): String {
        return SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date())
    }
}
