package com.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Transparent trampoline activity responsible for launching the Storage Access Framework
 * (`ACTION_CREATE_DOCUMENT`) picker after the floating button is tapped.
 *
 * Uses [PendingClipStore] with a UUID token so the exact text captured at tap time is
 * preserved safely even if the clipboard changes, the text is large, or the device rotates.
 * Success is completely silent; a short Toast is shown only on error.
 */
class SaveClipActivity : ComponentActivity() {

    private val saveClipUseCase = SaveClipUseCase()
    private var clipToken: String? = null
    private var captureTimestampMs: Long = 0L
    private var pickerLaunched = false

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            PendingClipStore.remove(clipToken)
            finishSilently()
            return@registerForActivityResult
        }

        val uri = result.data?.data
        val rawText = PendingClipStore.get(clipToken)
        if (uri == null || rawText.isNullOrBlank()) {
            PendingClipStore.remove(clipToken)
            showErrorToast(R.string.error_empty_clip)
            finishSilently()
            return@registerForActivityResult
        }

        val prependYaml = Prefs.isPrependYaml(applicationContext)
        lifecycleScope.launch {
            val outcome = saveClipUseCase.saveToUri(
                contentResolver = contentResolver,
                uri = uri,
                rawText = rawText,
                prependYaml = prependYaml,
                timestampMillis = captureTimestampMs
            )
            PendingClipStore.remove(clipToken)
            if (outcome is SaveResult.Failure) {
                val messageRes = when (outcome.reason) {
                    FailureReason.EMPTY_CLIP -> R.string.error_empty_clip
                    FailureReason.PERMISSION_DENIED -> R.string.error_permission_denied
                    FailureReason.STORAGE_FULL -> R.string.error_storage_full
                    FailureReason.IO_ERROR -> R.string.error_save_failed
                }
                showErrorToast(messageRes)
            }
            finishSilently()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        clipToken = savedInstanceState?.getString(STATE_CLIP_TOKEN)
            ?: intent?.getStringExtra(EXTRA_CLIP_TOKEN)
        captureTimestampMs = savedInstanceState?.getLong(STATE_TIMESTAMP_MS)
            ?: intent?.getLongExtra(EXTRA_TIMESTAMP_MS, System.currentTimeMillis())
            ?: System.currentTimeMillis()
        pickerLaunched = savedInstanceState?.getBoolean(STATE_PICKER_LAUNCHED) ?: false

        if (PendingClipStore.get(clipToken) == null) {
            showErrorToast(R.string.error_empty_clip)
            finishSilently()
            return
        }

        if (!pickerLaunched) {
            launchDocumentPicker()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PendingClipStore.remove(clipToken)
        clipToken = intent.getStringExtra(EXTRA_CLIP_TOKEN)
        captureTimestampMs = intent.getLongExtra(EXTRA_TIMESTAMP_MS, System.currentTimeMillis())
        pickerLaunched = false
        if (PendingClipStore.get(clipToken) == null) {
            showErrorToast(R.string.error_empty_clip)
            finishSilently()
            return
        }
        launchDocumentPicker()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CLIP_TOKEN, clipToken)
        outState.putLong(STATE_TIMESTAMP_MS, captureTimestampMs)
        outState.putBoolean(STATE_PICKER_LAUNCHED, pickerLaunched)
    }

    private fun launchDocumentPicker() {
        val defaultName = saveClipUseCase.buildDefaultFileName(captureTimestampMs)
        val createIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = MARKDOWN_MIME_TYPE
            putExtra(Intent.EXTRA_TITLE, defaultName)
        }
        pickerLaunched = try {
            createDocumentLauncher.launch(createIntent)
            true
        } catch (_: ActivityNotFoundException) {
            PendingClipStore.remove(clipToken)
            showErrorToast(R.string.error_picker_unavailable)
            finishSilently()
            false
        }
    }

    private fun showErrorToast(messageRes: Int) {
        Toast.makeText(applicationContext, messageRes, Toast.LENGTH_SHORT).show()
    }

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val MARKDOWN_MIME_TYPE = "text/markdown"
        private const val EXTRA_CLIP_TOKEN = "extra_clip_token"
        private const val EXTRA_TIMESTAMP_MS = "extra_timestamp_ms"
        private const val STATE_CLIP_TOKEN = "state_clip_token"
        private const val STATE_TIMESTAMP_MS = "state_timestamp_ms"
        private const val STATE_PICKER_LAUNCHED = "state_picker_launched"

        /** Builds an Intent targeting [SaveClipActivity] for the captured [clipToken]. */
        fun createIntent(context: Context, clipToken: String, timestampMs: Long): Intent {
            return Intent(context, SaveClipActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_CLIP_TOKEN, clipToken)
                putExtra(EXTRA_TIMESTAMP_MS, timestampMs)
            }
        }
    }
}
