package com.example

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Result of persisting a clipboard snapshot to a user-selected SAF Markdown document.
 */
sealed class SaveResult {
    data object Success : SaveResult()
    data class Failure(val reason: FailureReason) : SaveResult()
}

/**
 * Categorized failure causes mapped to concise user-facing error toasts.
 */
enum class FailureReason {
    EMPTY_CLIP,
    PERMISSION_DENIED,
    STORAGE_FULL,
    IO_ERROR
}

/**
 * Pure business logic for extracting clipboard text, deduplicating consecutive clips,
 * formatting Markdown output with optional YAML front-matter, and writing safely via SAF.
 */
class SaveClipUseCase {

    /**
     * Extracts readable text from [clipData]. Returns `null` if the clip is absent,
     * empty, or contains only whitespace.
     */
    fun extractClipText(context: Context, clipData: ClipData?): String? {
        if (clipData == null || clipData.itemCount <= 0) return null
        val builder = StringBuilder()
        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i) ?: continue
            val text = try {
                item.coerceToText(context)?.toString()
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            }
            if (!text.isNullOrEmpty()) {
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(text)
            }
        }
        val result = builder.toString()
        return if (result.isBlank()) null else result
    }

    /**
     * Computes a stable SHA-256 hex digest of [text] for deduplicating identical
     * consecutive clipboard updates without retaining the full clip text in memory.
     */
    fun hashContent(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                append(HEX_CHARS[value ushr 4])
                append(HEX_CHARS[value and 0x0F])
            }
        }
    }

    /**
     * Generates the default SAF filename matching `clip_<yyyy-MM-dd_HH-mm-ss>.md`.
     */
    fun buildDefaultFileName(timestampMillis: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
        return "clip_${formatter.format(Date(timestampMillis))}.md"
    }

    /**
     * Formats [rawText] as Markdown, optionally prepending a minimal 2-line YAML
     * front-matter header containing the capture timestamp.
     */
    fun formatMarkdown(
        rawText: String,
        prependYaml: Boolean,
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        if (!prependYaml) return rawText
        val isoFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val isoTimestamp = isoFormatter.format(Date(timestampMillis))
        return buildString {
            append("---\n")
            append("created: ")
            append(isoTimestamp)
            append("\n---\n\n")
            append(rawText)
        }
    }

    /**
     * Writes formatted Markdown text to the user-selected SAF [uri] on [Dispatchers.IO].
     * Always closes the underlying stream via Kotlin `.use {}` to prevent leaks.
     */
    suspend fun saveToUri(
        contentResolver: ContentResolver,
        uri: Uri,
        rawText: String,
        prependYaml: Boolean,
        timestampMillis: Long = System.currentTimeMillis()
    ): SaveResult = withContext(Dispatchers.IO) {
        if (rawText.isBlank()) {
            return@withContext SaveResult.Failure(FailureReason.EMPTY_CLIP)
        }
        val payload = formatMarkdown(rawText, prependYaml, timestampMillis)
            .toByteArray(Charsets.UTF_8)
        try {
            val outputStream = contentResolver.openOutputStream(uri, "wt")
                ?: return@withContext SaveResult.Failure(FailureReason.IO_ERROR)
            outputStream.use { stream ->
                stream.write(payload)
                stream.flush()
            }
            SaveResult.Success
        } catch (_: SecurityException) {
            SaveResult.Failure(FailureReason.PERMISSION_DENIED)
        } catch (_: FileNotFoundException) {
            SaveResult.Failure(FailureReason.IO_ERROR)
        } catch (e: IOException) {
            if (isStorageFull(e)) {
                SaveResult.Failure(FailureReason.STORAGE_FULL)
            } else {
                SaveResult.Failure(FailureReason.IO_ERROR)
            }
        } catch (_: IllegalArgumentException) {
            SaveResult.Failure(FailureReason.IO_ERROR)
        }
    }

    private fun isStorageFull(error: IOException): Boolean {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is ErrnoException && cause.errno == OsConstants.ENOSPC) {
                return true
            }
            val msg = cause.message?.lowercase(Locale.US).orEmpty()
            if (msg.contains("enospc") || msg.contains("no space left")) {
                return true
            }
            cause = cause.cause
        }
        return false
    }

    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
