package com.tanisman.tracker.data.search

import com.tanisman.tracker.data.db.entity.ItemEntity

/**
 * Turkish-aware folding for search (ÜR-02, docs/URETIM_SIRASI.md).
 *
 * SQLite folds case for ASCII letters only. Everything outside that range is
 * compared byte for byte, so `LIKE` makes "ÇALIŞMA" and "çalışma" two different
 * words, and "İstanbul" never matches "istanbul". In Turkish that is not an
 * edge case, it is most of the language.
 *
 * Folding also removes the difference the dotted and dotless i make, so
 * "calisma" finds "çalışma". Typing a Turkish keyboard layout is not a
 * precondition for finding your own note.
 *
 * Every rule maps **one character to one character**, on purpose. A folded
 * string has the same length as the original, so an offset found in the folded
 * text points at the same place in the text the user wrote — which is what lets
 * a snippet be highlighted later without keeping a second copy of the text.
 * This is why the diacritics are not stripped through Unicode normalisation:
 * NFD would decompose "ş" into two characters and move every offset after it.
 */
object TurkishFold {

    fun fold(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) out.append(foldChar(ch))
        return out.toString()
    }

    private fun foldChar(ch: Char): Char = when (ch) {
        // The four i's of Turkish collapse into one. Kotlin's own lowercase()
        // would turn 'İ' into two characters (i + combining dot), which is
        // exactly the length change this function exists to avoid.
        'I', 'İ', 'ı', 'i' -> 'i'
        'Ş', 'ş' -> 's'
        'Ç', 'ç' -> 'c'
        'Ğ', 'ğ' -> 'g'
        'Ö', 'ö' -> 'o'
        'Ü', 'ü' -> 'u'
        // Circumflexes are spelling, not meaning: "kâr" and "kar" are typed
        // interchangeably and nobody remembers which one they wrote.
        'Â', 'â' -> 'a'
        'Î', 'î' -> 'i'
        'Û', 'û' -> 'u'
        else -> ch.lowercaseChar()
    }
}

/**
 * The folded columns stored on every item so the keyword pass can match them.
 *
 * Three columns rather than one, because where a match landed decides where the
 * row is ranked: a hit in the title is the item you meant, a hit in a fetched
 * summary is a coincidence. [all] is what the query matches against, the other
 * two only order the result.
 *
 * The note body is part of [all]. Leaving it out — which is what the app did
 * until now — means the one field written by hand, at length, on purpose, was
 * the one field search could not see.
 */
object ItemSearchText {

    fun title(item: ItemEntity): String = TurkishFold.fold(item.why)

    /**
     * Folder, sub-folder and who it came from.
     *
     * `from` is in here rather than only in the body because it is both a
     * filter (`kimden:`) and a ranking signal: a message from the person you
     * searched for is more likely the one you meant than a stranger's page
     * that happens to name them.
     */
    fun tags(item: ItemEntity): String =
        TurkishFold.fold(listOfNotNull(item.topic, item.subtopic, item.from).joinToString(" "))

    fun all(item: ItemEntity): String = TurkishFold.fold(
        listOfNotNull(item.why, item.note, item.summary, item.topic, item.subtopic, item.url)
            .filter { it.isNotBlank() }
            .joinToString("\n"),
    )

    /** The same row with its three search columns recomputed from its fields. */
    fun indexed(item: ItemEntity): ItemEntity = item.copy(
        searchTitle = title(item),
        searchTags = tags(item),
        searchText = all(item),
    )
}
