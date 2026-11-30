package com.safestitch.app.domain

import java.util.Locale

/**
 * QR label format. SafeStitch prints labels as `SAFESTITCH:CP:<CODE>`, but plain codes
 * (for example existing asset tags such as `FE-0012`) are accepted too.
 */
object QrPayload {
    const val PREFIX = "SAFESTITCH:CP:"
    const val MAX_CODE_LENGTH = 64

    /** Shown when a scanned code is something else (a web link, Wi-Fi login, contact card...). */
    const val NOT_A_LABEL = "That code isn't a SafeStitch equipment label. Scan the QR sticker on the equipment, or type its code."

    /** QR "data formats" that are never an equipment label. */
    private val FOREIGN_PREFIXES = listOf("WIFI:", "MAILTO:", "TEL:", "SMSTO:", "SMS:", "GEO:", "BEGIN:", "MATMSG:", "MECARD:", "BIZCARD:")

    fun forCheckpoint(code: String): String = PREFIX + code

    /** The message shown for a scanned code that is not an equipment label, saying what it is instead. */
    fun notALabelMessage(raw: String): String {
        val t = raw.trim().uppercase(Locale.ROOT)
        val kind = when {
            t.startsWith("WIFI:") -> "a Wi-Fi network login"
            "://" in t -> "a web link"
            t.startsWith("MAILTO:") || t.startsWith("MATMSG:") -> "an email address"
            t.startsWith("TEL:") -> "a phone number"
            t.startsWith("SMS:") || t.startsWith("SMSTO:") -> "a text message"
            t.startsWith("GEO:") -> "a map location"
            t.startsWith("BEGIN:") || t.startsWith("MECARD:") || t.startsWith("BIZCARD:") -> "a contact card"
            else -> return NOT_A_LABEL
        }
        return "This QR code is $kind, not a SafeStitch equipment label. Scan the QR sticker on the equipment, or type its code."
    }

    /** True for links and other QR data formats that cannot be an equipment code. */
    fun isForeignPayload(raw: String): Boolean {
        val trimmed = raw.trim()
        return "://" in trimmed || FOREIGN_PREFIXES.any { trimmed.startsWith(it, ignoreCase = true) }
    }

    /** Returns the normalised (upper-case, trimmed) checkpoint code, or null if unusable. */
    fun parseCheckpointCode(raw: String): String? {
        if (isForeignPayload(raw)) return null
        val trimmed = raw.trim()
        val body = if (trimmed.startsWith(PREFIX, ignoreCase = true)) {
            trimmed.substring(PREFIX.length).trim()
        } else {
            trimmed
        }
        if (body.isEmpty() || body.length > MAX_CODE_LENGTH) return null
        if (body.any { it.isISOControl() }) return null
        return body.uppercase(Locale.ROOT)
    }
}
