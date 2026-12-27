package com.example

import android.app.Application
import android.app.NotificationManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ui.MainUiState
import com.example.ui.theme.ClipMDTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Pinned to 36 per Robolectric 4.16.1 support.
class ClipMDRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private val useCase = SaveClipUseCase()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PendingClipStore.clear()
        Prefs.setServiceEnabled(context, false)
        Prefs.setAutoStartOnBoot(context, true)
        Prefs.setPrependYaml(context, true)
        Prefs.setPausedForPermission(context, false)
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    fun `default filename matches clip timestamp pattern`() {
        val name = useCase.buildDefaultFileName(1_700_000_000_000L)
        assertTrue(
            "Expected clip_YYYY-MM-DD_HH-mm-ss.md but got $name",
            Regex("^clip_\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}\\.md$").matches(name)
        )
    }

    @Test
    fun `formatMarkdown respects YAML front-matter toggle`() {
        val body = "# Hello\nCopied note"
        val withYaml = useCase.formatMarkdown(body, prependYaml = true, timestampMillis = 1_700_000_000_000L)
        assertTrue(withYaml.startsWith("---\ncreated: "))
        assertTrue(withYaml.endsWith("\n---\n\n# Hello\nCopied note"))

        val withoutYaml = useCase.formatMarkdown(body, prependYaml = false, timestampMillis = 1_700_000_000_000L)
        assertEquals(body, withoutYaml)
    }

    @Test
    fun `extractClipText ignores empty and blank clips`() {
        assertNull(useCase.extractClipText(context, null))
        assertNull(useCase.extractClipText(context, ClipData.newPlainText("empty", "")))
        assertNull(useCase.extractClipText(context, ClipData.newPlainText("spaces", "   \n\t  ")))

        val valid = ClipData.newPlainText("note", "Hello Markdown")
        assertEquals("Hello Markdown", useCase.extractClipText(context, valid))
    }

    @Test
    fun `hashContent is deterministic and distinguishes different text`() {
        val h1 = useCase.hashContent("alpha")
        val h2 = useCase.hashContent("alpha")
        val h3 = useCase.hashContent("beta")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
        assertEquals(64, h1.length)
    }

    @Test
    fun `pending clip store preserves snapshot across token lookups`() {
        val token = PendingClipStore.put("tap-time snapshot")
        assertEquals("tap-time snapshot", PendingClipStore.get(token))
        assertEquals("tap-time snapshot", PendingClipStore.get(token))
        PendingClipStore.remove(token)
        assertNull(PendingClipStore.get(token))
    }

    @Test
    fun `floating button translationX clamping keeps button within bounds`() {
        assertEquals(-14f, FloatingButtonController.clampTranslationX(-40f, 14f, 60f), 0.001f)
        assertEquals(60f, FloatingButtonController.clampTranslationX(120f, 14f, 60f), 0.001f)
        assertEquals(0f, FloatingButtonController.clampTranslationX(0f, 14f, 60f), 0.001f)
        assertEquals(-8.5f, FloatingButtonController.clampTranslationX(-8.5f, 14f, 60f), 0.001f)
    }

    @Test
    fun `silent notification channel uses IMPORTANCE_MIN without sound or vibration`() {
        ClipboardMonitorService.ensureSilentNotificationChannel(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = manager.getNotificationChannel(ClipboardMonitorService.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_MIN, channel.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertFalse(channel.shouldShowLights())
    }

    @Test
    fun `boot receiver skips silently when overlay permission revoked`() {
        Prefs.setServiceEnabled(context, true)
        Prefs.setAutoStartOnBoot(context, true)
        ShadowSettings.setCanDrawOverlays(false)

        val receiver = BootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertTrue(Prefs.isPausedForPermission(context))
        assertNull(shadowOf(context).nextStartedService)
    }

    @Test
    fun `boot receiver starts foreground service on boot and locked boot when permitted`() {
        Prefs.setServiceEnabled(context, true)
        Prefs.setAutoStartOnBoot(context, true)
        ShadowSettings.setCanDrawOverlays(true)

        val receiver = BootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val firstStart = shadowOf(context).nextStartedService
        assertNotNull(firstStart)
        assertEquals(ClipboardMonitorService::class.java.name, firstStart.component?.className)

        receiver.onReceive(context, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))
        val secondStart = shadowOf(context).nextStartedService
        assertNotNull(secondStart)
        assertEquals(ClipboardMonitorService::class.java.name, secondStart.component?.className)
    }

    @Test
    fun `boot receiver does not start service when user stopped it`() {
        Prefs.setServiceEnabled(context, false)
        Prefs.setAutoStartOnBoot(context, true)
        ShadowSettings.setCanDrawOverlays(true)

        BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(context).nextStartedService)
    }

    @Test
    fun `main screen renders controls and responds to toggles`() {
        var toggledEnable: Boolean? = null
        var overlayClicked = false
        composeRule.setContent {
            ClipMDTheme(dynamicColor = false) {
                ClipMDMainScreen(
                    uiState = MainUiState(
                        monitorStatus = MonitorStatus.STOPPED,
                        hasOverlayPermission = false,
                        needsNotificationPermission = false,
                        autoStartOnBoot = true,
                        prependYaml = true,
                        yamlPreviewTimestamp = "2026-12-27T10:55:00-08:00"
                    ),
                    onToggleService = { toggledEnable = it },
                    onOpenOverlaySettings = { overlayClicked = true },
                    onRequestNotificationPermission = {},
                    onToggleAutoStart = {},
                    onTogglePrependYaml = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Stopped").assertIsDisplayed()
        composeRule.onNodeWithTag("yaml_preview_box").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("service_toggle_switch").performScrollTo().performClick()
        assertEquals(true, toggledEnable)

        composeRule.onNodeWithTag("overlay_permission_button").performScrollTo().performClick()
        assertTrue(overlayClicked)
    }
}
