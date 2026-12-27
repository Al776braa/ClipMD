package com.example

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory snapshot store holding clipboard text captured at the exact moment
 * the user taps the floating button.
 *
 * Passing a small UUID token via Intent instead of the raw clipboard string:
 * 1. Prevents `TransactionTooLargeException` on large copied documents (>500 KB).
 * 2. Guarantees the saved text matches what was on the clipboard at tap time,
 *    even if the clipboard changes while the user browses the SAF picker.
 * 3. Preserves the snapshot safely across configuration changes (e.g. screen rotation).
 */
object PendingClipStore {

    private const val MAX_ENTRIES = 16
    private val clips = ConcurrentHashMap<String, String>()

    /** Stores [text] and returns a unique token referencing it. */
    fun put(text: String): String {
        if (clips.size >= MAX_ENTRIES) {
            clips.keys.firstOrNull()?.let { clips.remove(it) }
        }
        val token = UUID.randomUUID().toString()
        clips[token] = text
        return token
    }

    /** Reads the snapshot for [token] without removing it (safe across retries/rotation). */
    fun get(token: String?): String? {
        if (token.isNullOrEmpty()) return null
        return clips[token]
    }

    /** Removes the snapshot once the save flow finishes or is cancelled. */
    fun remove(token: String?) {
        if (!token.isNullOrEmpty()) {
            clips.remove(token)
        }
    }

    /** Clears all cached snapshots (intended for cleanup and unit tests). */
    fun clear() {
        clips.clear()
    }
}
