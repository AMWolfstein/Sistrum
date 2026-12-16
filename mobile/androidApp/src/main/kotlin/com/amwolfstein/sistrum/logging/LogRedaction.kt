package com.amwolfstein.sistrum.logging

/**
 * Last line of defence for the file log (D-DB-34): known secret-bearing keys
 * and whole payload/body values are replaced before anything is written. Log
 * call sites must still avoid passing secrets in the first place.
 */
internal object LogRedaction {
    private const val MaxMessageChars = 8 * 1024

    private val KeyedSecret = Regex(
        """(?i)\b(session[_-]?key|private[_-]?key|api[_-]?key|access[_-]?token|refresh[_-]?token|password|passphrase|secret|token|authorization|credentials?)\b(\s*[=:]\s*)("[^"]*"|'[^']*'|[^\s,;}]+)""",
    )
    private val JsonSecret = Regex(
        """(?i)"((?:session|private|api|access|refresh)[_-]?(?:key|token)|password|passphrase|secret|authorization|credentials?)"\s*:\s*"[^"]*"""",
    )
    private val PayloadValue = Regex(
        """(?i)\b(payload|body|request[_ ]?body|response[_ ]?body)\s*[=:]\s*(\{.*\}|\[.*\]|[^\s]+)""",
    )

    /** Operation names are tokens, never free-form exception or provider text. */
    fun safeEvent(event: String): String {
        // A caller must pass an operation token. Anything after a URL/query or
        // key-value marker is untrusted even if it slipped past an audit.
        val operation = event.substringBefore('=').substringBefore(':').substringBefore('/').substringBefore('?').substringBefore('#')
        val token = operation
            .replace(Regex("[^A-Za-z0-9._ -]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(120)
        return if (token.isBlank()) "event" else token
    }

    fun redact(message: String): String {
        var value = message
        value = JsonSecret.replace(value, "\"$1\":\"[redacted]\"")
        value = KeyedSecret.replace(value, "$1$2[redacted]")
        value = PayloadValue.replace(value, "$1=[redacted]")
        return if (value.length <= MaxMessageChars) value else value.take(MaxMessageChars) + "…"
    }
}
