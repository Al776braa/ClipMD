/**
 * Tech Stack Decision & Justification
 * -----------------------------------
 * Compared stacks against lightest APK, lowest memory/CPU footprint, fastest Clipboard API
 * access, Android 9 (API 28) stability, minimal runtime dependencies, and zero reflection hacks:
 *
 * - Kotlin (Native, Android SDK) [SELECTED]: Direct zero-overhead access to
 *   `ClipboardManager.OnPrimaryClipChangedListener`, `WindowManager` overlays, SAF
 *   (`ACTION_CREATE_DOCUMENT`), `BroadcastReceiver` Direct Boot, and `androidx.dynamicanimation`
 *   `SpringAnimation` (~18 KB). Produces the smallest practical APK with R8 shrinking enabled,
 *   official Google support, null safety, and rock-solid API 28+ stability.
 * - Java (Native): Comparable runtime footprint, but lacks concise coroutines (`Dispatchers.IO`)
 *   and null-safety guarantees, increasing boilerplate and risk of NPEs during edge-case flows.
 * - Rust via JNI: Adds cross-compilation toolchains, `.so` ABI packaging bloat, and JNI bridge
 *   overhead while every required API (Clipboard, WindowManager, SAF) still lives in Java/Kotlin.
 * - Flutter: Bundles the Dart runtime + Skia/Impeller engine (~15–20 MB base APK overhead) and
 *   requires platform channels for foreground services and system overlays.
 * - React Native: Bundles Hermes/JS runtime (~10–25 MB overhead), higher idle RAM usage, and
 *   bridge latency for background clipboard callbacks.
 *
 * Architecture note:
 * - The settings screen uses a single clean Material 3 Jetpack Compose screen.
 * - The floating overlay button uses a lightweight native XML view (`view_floating_button.xml`)
 *   attached directly to `WindowManager` so background memory/CPU overhead stays near zero.
 */
package com.example

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainUiState
import com.example.ui.MainViewModel
import com.example.ui.theme.ClipMDTheme
import com.example.ui.theme.StatusPausedColor
import com.example.ui.theme.StatusRunningColor
import com.example.ui.theme.StatusStoppedColor

/**
 * Single-screen Material 3 control panel for ClipMD.
 *
 * Allows toggling the silent foreground monitor, granting `SYSTEM_ALERT_WINDOW`
 * (auto-refreshed on `ON_RESUME`), and configuring boot auto-start and YAML front-matter.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ClipboardMonitorService.ensureSilentNotificationChannel(this)

        setContent {
            ClipMDTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                // Auto-refresh permission and service state whenever the user returns to the app.
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refresh(this@MainActivity)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) {
                    viewModel.refresh(this@MainActivity)
                }

                ClipMDMainScreen(
                    uiState = uiState,
                    onToggleService = { enable ->
                        val ok = viewModel.onToggleService(this@MainActivity, enable)
                        if (!ok && enable) {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.permission_overlay_required_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                            openOverlaySettings()
                        }
                    },
                    onOpenOverlaySettings = { openOverlaySettings() },
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        }
                    },
                    onToggleAutoStart = { viewModel.onToggleAutoStart(this@MainActivity, it) },
                    onTogglePrependYaml = { viewModel.onTogglePrependYaml(this@MainActivity, it) }
                )
            }
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                R.string.error_overlay_settings_unavailable,
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

@Composable
internal fun ClipMDMainScreen(
    uiState: MainUiState,
    onToggleService: (Boolean) -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onTogglePrependYaml: (Boolean) -> Unit
) {
    val backgroundBrush = Brush.verticalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.background,
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            MaterialTheme.colorScheme.background
        )
    )

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                HeaderSection()

                ServiceControlCard(
                    status = uiState.monitorStatus,
                    isRunning = uiState.isServiceRunning,
                    onToggleService = onToggleService
                )

                PermissionSectionCard(
                    hasOverlayPermission = uiState.hasOverlayPermission,
                    needsNotificationPermission = uiState.needsNotificationPermission,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onRequestNotificationPermission = onRequestNotificationPermission
                )

                PreferencesSectionCard(
                    autoStartOnBoot = uiState.autoStartOnBoot,
                    prependYaml = uiState.prependYaml,
                    yamlTimestamp = uiState.yamlPreviewTimestamp,
                    onToggleAutoStart = onToggleAutoStart,
                    onTogglePrependYaml = onTogglePrependYaml
                )

                HowItWorksCard()

                Text(
                    text = stringResource(R.string.footer_specs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 4.dp, bottom = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun HeaderSection() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            modifier = Modifier.size(48.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            tonalElevation = 2.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_save_markdown),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Column {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.app_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ServiceControlCard(
    status: MonitorStatus,
    isRunning: Boolean,
    onToggleService: (Boolean) -> Unit
) {
    val dotColor by animateColorAsState(
        targetValue = when (status) {
            MonitorStatus.RUNNING -> StatusRunningColor
            MonitorStatus.PAUSED_NO_OVERLAY -> StatusPausedColor
            MonitorStatus.STOPPED -> StatusStoppedColor
        },
        label = "status_dot_color"
    )

    val statusTextRes = when (status) {
        MonitorStatus.RUNNING -> R.string.status_running
        MonitorStatus.PAUSED_NO_OVERLAY -> R.string.status_paused_overlay
        MonitorStatus.STOPPED -> R.string.status_stopped
    }
    val statusDetailRes = when (status) {
        MonitorStatus.RUNNING -> R.string.status_running_detail
        MonitorStatus.PAUSED_NO_OVERLAY -> R.string.status_paused_detail
        MonitorStatus.STOPPED -> R.string.status_stopped_detail
    }

    val containerColor by animateColorAsState(
        targetValue = if (isRunning) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        label = "service_card_bg"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("service_status_card"),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        tonalElevation = if (isRunning) 2.dp else 1.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = if (isRunning) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = MaterialTheme.shapes.large
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Status badge row with animated color dot
            Surface(
                shape = RoundedCornerShape(50),
                color = dotColor.copy(alpha = 0.14f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = stringResource(statusTextRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("service_status_label")
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleService(!isRunning) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.toggle_service_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(statusDetailRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = isRunning,
                    onCheckedChange = onToggleService,
                    modifier = Modifier.testTag("service_toggle_switch")
                )
            }
        }
    }
}

@Composable
private fun PermissionSectionCard(
    hasOverlayPermission: Boolean,
    needsNotificationPermission: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("overlay_permission_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = if (hasOverlayPermission) {
                        MaterialTheme.colorScheme.outlineVariant
                    } else {
                        StatusPausedColor.copy(alpha = 0.55f)
                    },
                    shape = MaterialTheme.shapes.large
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.permission_section_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (hasOverlayPermission) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.Warning
                    },
                    contentDescription = null,
                    tint = if (hasOverlayPermission) StatusRunningColor else StatusPausedColor,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.permission_overlay_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(
                            if (hasOverlayPermission) {
                                R.string.permission_overlay_granted
                            } else {
                                R.string.permission_overlay_missing
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (hasOverlayPermission) {
                OutlinedButton(
                    onClick = onOpenOverlaySettings,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .align(Alignment.End)
                        .testTag("overlay_permission_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.permission_manage_action))
                }
            } else {
                Button(
                    onClick = onOpenOverlaySettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("overlay_permission_button")
                ) {
                    Text(stringResource(R.string.permission_grant_action))
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (needsNotificationPermission) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Notifications,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.permission_notifications_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.permission_notifications_missing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onRequestNotificationPermission,
                        modifier = Modifier.testTag("notification_permission_button")
                    ) {
                        Text(stringResource(R.string.permission_allow_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferencesSectionCard(
    autoStartOnBoot: Boolean,
    prependYaml: Boolean,
    yamlTimestamp: String,
    onToggleAutoStart: (Boolean) -> Unit,
    onTogglePrependYaml: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preferences_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = MaterialTheme.shapes.large
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.preferences_section_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            PreferenceSwitchRow(
                title = stringResource(R.string.pref_auto_start_title),
                subtitle = stringResource(R.string.pref_auto_start_subtitle),
                checked = autoStartOnBoot,
                onCheckedChange = onToggleAutoStart,
                switchTestTag = "pref_auto_start_switch"
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PreferenceSwitchRow(
                title = stringResource(R.string.pref_yaml_title),
                subtitle = stringResource(R.string.pref_yaml_subtitle),
                checked = prependYaml,
                onCheckedChange = onTogglePrependYaml,
                switchTestTag = "pref_yaml_switch"
            )

            AnimatedVisibility(
                visible = prependYaml,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("yaml_preview_box"),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.pref_yaml_preview_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "---\ncreated: $yamlTimestamp\n---",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PreferenceSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTestTag)
        )
    }
}

@Composable
private fun HowItWorksCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(R.string.how_it_works_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.how_it_works_step_1),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.how_it_works_step_2),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.how_it_works_step_3),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
