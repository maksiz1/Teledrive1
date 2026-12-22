package com.drdisagree.teledrive.data.remote.telegram

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Preserves a forwarded Telegram document's original caption inside the manifest's `extra` map
 * (key `"oc"`) so the first rename, move, or trash does not discard it — without requiring a
 * Room database migration.
 */
object OriginalCaption {

    const val KEY = "oc"

    /** Conservative cap so plain and encrypted (AES-GCM + Base64) manifests stay under Telegram's 1024-char limit. */
    const val MAX_LENGTH = 240

    fun read(manifestExtra: String?): String? =
        ExtraFields.fromText(manifestExtra)[KEY]
            ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?.takeIf { it.isNotBlank() }

    /**
     * Merges [caption] into [existingExtraText] if no original caption is already recorded.
     * Blank captions are ignored and existing values are kept intact.
     */
    fun attachIfMissing(existingExtraText: String?, caption: String): String? {
        val cleaned = caption.trim()
        if (cleaned.isEmpty()) return existingExtraText
        val existing = ExtraFields.fromText(existingExtraText)
        if (KEY in existing) return existingExtraText
        val bounded = if (cleaned.length > MAX_LENGTH) cleaned.take(MAX_LENGTH) else cleaned
        return ExtraFields.toText(existing + (KEY to JsonPrimitive(bounded)))
    }
}
