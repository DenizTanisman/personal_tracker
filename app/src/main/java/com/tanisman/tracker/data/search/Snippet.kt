package com.tanisman.tracker.data.search

/**
 * The line of context under a result, with the match in it marked (ÜR-06).
 *
 * The offsets are into the **original** text, not the folded copy, which is the
 * one thing that makes this possible at all: folding maps one character to one
 * character, so a position found in "calisma" is the same position in
 * "ÇALIŞMA". A snippet built from the folded text would show the user a
 * lower-cased, de-accented version of their own note; a second stored copy of
 * every note would cost as much space as the note itself.
 */
data class Snippet(
    val text: String,
    /** Ranges inside [text], for the UI to mark. */
    val highlights: List<IntRange>,
    val startsMidText: Boolean,
    val endsMidText: Boolean,
) {
    /** A plain-text rendering, for logs and tests. */
    fun marked(open: String = "[", close: String = "]"): String {
        val out = StringBuilder()
        var cursor = 0
        for (range in highlights) {
            out.append(text, cursor, range.first)
            out.append(open).append(text, range.first, range.last + 1).append(close)
            cursor = range.last + 1
        }
        out.append(text, cursor, text.length)
        return out.toString()
    }
}

object SnippetBuilder {

    private const val WINDOW = 120
    private const val LEAD = 40

    /**
     * @param original the text as the user wrote it.
     * @param terms folded search terms.
     * @return null when nothing matched, so the caller can try the next field
     *   rather than show an arbitrary opening line.
     */
    fun of(original: String, terms: List<String>, window: Int = WINDOW): Snippet? {
        if (original.isEmpty() || terms.isEmpty()) return null
        val folded = TurkishFold.fold(original)

        val first = terms.asSequence()
            .filter { it.isNotEmpty() }
            .mapNotNull { term -> folded.indexOf(term).takeIf { it >= 0 } }
            .minOrNull() ?: return null

        var start = (first - LEAD).coerceAtLeast(0)
        var end = (start + window).coerceAtMost(original.length)
        // Pull back to a space so the snippet starts on a word rather than in
        // the middle of one; only a little, or a long word would swallow the
        // window.
        if (start > 0) {
            val space = original.lastIndexOf(' ', start)
            if (space >= 0 && start - space < 15) start = space + 1
        }
        if (end < original.length) {
            val space = original.indexOf(' ', end)
            if (space in 0..(end + 15)) end = space
        }

        val text = original.substring(start, end)
        val highlights = mutableListOf<IntRange>()
        for (term in terms.filter { it.isNotEmpty() }) {
            var index = folded.indexOf(term, start)
            while (index >= 0 && index < end) {
                val to = (index + term.length).coerceAtMost(end)
                highlights += (index - start)..(to - start - 1)
                index = folded.indexOf(term, index + term.length)
            }
        }

        return Snippet(
            text = text,
            highlights = merge(highlights),
            startsMidText = start > 0,
            endsMidText = end < original.length,
        )
    }

    /**
     * Overlapping marks become one.
     *
     * "kira" and "kiralık" both match the same run; drawing two overlapping
     * spans makes the renderer paint the overlap twice and it reads as a
     * different colour.
     */
    private fun merge(ranges: List<IntRange>): List<IntRange> {
        if (ranges.isEmpty()) return ranges
        val sorted = ranges.sortedBy { it.first }
        val merged = mutableListOf(sorted.first())
        for (range in sorted.drop(1)) {
            val last = merged.last()
            if (range.first <= last.last + 1) {
                merged[merged.size - 1] = last.first..maxOf(last.last, range.last)
            } else {
                merged += range
            }
        }
        return merged
    }
}
