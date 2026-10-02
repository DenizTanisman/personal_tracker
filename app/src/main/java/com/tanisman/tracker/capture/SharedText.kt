package com.tanisman.tracker.capture

/**
 * Pulls a URL and a reason out of whatever a share sheet delivered.
 *
 * Separate from the Activity so it can be tested: share payloads differ wildly
 * between apps, and the parsing is where the mistakes are — not the plumbing.
 */
object SharedText {

    private val URL_PATTERN = Regex("""https?://[^\s<>"']+""")
    private val TRAILING_PUNCTUATION = setOf('.', ',', ')', ']', '!', '?', ';', ':', '"', '\'')

    /**
     * @param text the shared body.
     * @param subject the shared subject, if the sender supplied one.
     */
    fun parse(text: String, subject: String = ""): SharedPayload {
        val match = URL_PATTERN.find(text)
        val url = match?.value?.trim()?.let(::trimTrailingPunctuation)?.takeIf { it.isNotEmpty() }
        val rest = if (match != null) text.removeRange(match.range).trim() else text.trim()

        val why = listOf(rest, subject.trim())
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" — ")
            .take(500)

        return SharedPayload(url, why)
    }

    /**
     * Strip punctuation that ended the sentence rather than the URL.
     *
     * A closing bracket is only trailing punctuation when the URL has no
     * matching opening one. `https://tr.wikipedia.org/wiki/Rust_(programlama_dili)`
     * ends in a bracket that belongs to the address, and cutting it yields a
     * 404 — and disambiguation brackets are ordinary on Turkish Wikipedia, so
     * this is the common case rather than an exotic one.
     */
    internal fun trimTrailingPunctuation(raw: String): String {
        var url = raw
        while (url.isNotEmpty()) {
            val last = url.last()
            if (last !in TRAILING_PUNCTUATION) break
            val keepsBalance = when (last) {
                ')' -> url.count { it == '(' } >= url.count { it == ')' }
                ']' -> url.count { it == '[' } >= url.count { it == ']' }
                else -> false
            }
            if (keepsBalance) break
            url = url.dropLast(1)
        }
        return url
    }
}
