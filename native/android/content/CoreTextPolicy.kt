package dev.omniflow.omniflow.content

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Shared, side-effect-free text identity functions used by Core's Router
 * and Notes' file codecs. No Notes storage, schema, database or Flutter code.
 */
internal object CoreTextPolicy {
    const val MAX_SHARE_BYTES = 2 * 1024 * 1024
    private val uuidPattern = Regex(
        "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    )

    fun requireUnicode(value: String) {
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            if (Character.isHighSurrogate(c)) {
                if (i >= value.length || !Character.isLowSurrogate(value[i++]))
                    throw IllegalArgumentException("INVALID_UNICODE")
            } else if (Character.isLowSurrogate(c)) {
                throw IllegalArgumentException("INVALID_UNICODE")
            }
        }
    }

    fun sha256(value: String): String {
        requireUnicode(value)
        return MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
    }

    fun uuid(value: String): String {
        if (!uuidPattern.matches(value)) throw IllegalArgumentException("INVALID_ITEM_ID")
        return UUID.fromString(value).toString()
    }
}
