package com.tanisman.tracker.data.contracts

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Parses a WhatsApp chat export into candidate items (C7).
 *
 * This is how the existing backlog gets in: years of links sent to a personal
 * chat, each usually with a line of context around it. The parser's whole job is
 * to keep that context attached, because the context is the `why` — and an item
 * without one is what the capture rule exists to prevent.
 *
 * WhatsApp exports in several shapes depending on platform and locale:
 *
 * ```
 * [12.10.2025 14:23:45] Ad: mesaj
 * 12.10.2025, 14:23 - Ad: mesaj
 * 12/10/2025, 2:23 PM - Name: message
 * ```
 *
 * All three are recognised. A line that matches none is treated as a
 * continuation of the message above it, which is how multi-line messages arrive.
 */
object WhatsAppImport {

    data class Candidate(
        val at: LocalDateTime?,
        val sender: String?,
        val url: String?,
        /** The message text with the URL removed. Empty when the message was a bare link. */
        val text: String,
        /** True when nothing in the export explains why this was saved. */
        val needsReason: Boolean,
    )

    data class Result(
        val candidates: List<Candidate>,
        val totalMessages: Int,
        val skippedSystem: Int,
    )

    private val BRACKETED = Regex(
        """^\[(\d{1,2})[./](\d{1,2})[./](\d{2,4})[,\s]+(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([AP]M)?]\s*([^:]{1,60}):\s?(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val DASHED = Regex(
        """^(\d{1,2})[./](\d{1,2})[./](\d{2,4}),?\s+(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([AP]M)?\s+-\s+([^:]{1,60}):\s?(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val URL = Regex("""https?://[^\s<>"']+""")

    /**
     * Lines WhatsApp writes itself. They carry no user intent and would fill
     * the triage queue with noise.
     */
    private val SYSTEM_MARKERS = listOf(
        "<Media omitted>", "<Medya dahil edilmedi>", "medya dahil edilmedi",
        "Messages and calls are end-to-end encrypted",
        "Mesajlar ve aramalar uçtan uca şifrelidir",
        "This message was deleted", "Bu mesaj silindi",
        "You deleted this message", "Bu mesajı sildiniz",
        "null", "image omitted", "video omitted", "sticker omitted",
        "görüntü dahil edilmedi", "video dahil edilmedi",
    )

    fun parse(export: String): Result {
        val messages = mutableListOf<Message>()
        var skippedSystem = 0

        for (rawLine in export.lines()) {
            // WhatsApp exports carry a U+200E before the timestamp on iOS.
            val line = rawLine.replace("‎", "").replace("‏", "").trimEnd()
            if (line.isBlank()) continue

            val parsed = parseLine(line)
            if (parsed == null) {
                // A continuation of the previous message, not a new one.
                messages.lastOrNull()?.let { it.text = (it.text + "\n" + line).trim() }
                continue
            }
            if (SYSTEM_MARKERS.any { parsed.text.contains(it, ignoreCase = true) }) {
                skippedSystem++
                continue
            }
            messages += parsed
        }

        val candidates = mutableListOf<Candidate>()
        messages.forEachIndexed { index, message ->
            val match = URL.find(message.text)
            val url = match?.value?.trimEnd('.', ',', ')', ']', '>')
            val without = if (match != null) {
                message.text.removeRange(match.range).trim()
            } else {
                message.text.trim()
            }

            // A bare link is common: the link goes in one message and the reason
            // in the next. Borrowing an adjacent message from the same sender
            // recovers the pairing without inventing anything.
            val context = if (url != null && without.isBlank()) {
                neighbourText(messages, index)
            } else {
                without
            }

            // A message with neither a link nor text is nothing at all.
            if (url == null && context.isBlank()) return@forEachIndexed

            candidates += Candidate(
                at = message.at,
                sender = message.sender,
                url = url,
                text = context.take(500),
                needsReason = context.isBlank(),
            )
        }

        return Result(candidates, messages.size, skippedSystem)
    }

    /** The nearest message from the same sender within a couple of minutes. */
    private fun neighbourText(messages: List<Message>, index: Int): String {
        val current = messages[index]
        for (offset in listOf(1, -1)) {
            val neighbour = messages.getOrNull(index + offset) ?: continue
            if (neighbour.sender != current.sender) continue
            if (URL.containsMatchIn(neighbour.text)) continue
            val gapOk = current.at == null || neighbour.at == null ||
                kotlin.math.abs(
                    java.time.Duration.between(current.at, neighbour.at).toMinutes(),
                ) <= NEIGHBOUR_WINDOW_MINUTES
            if (gapOk && neighbour.text.isNotBlank()) return neighbour.text.trim()
        }
        return ""
    }

    private class Message(val at: LocalDateTime?, val sender: String?, var text: String)

    private fun parseLine(line: String): Message? {
        val match = BRACKETED.find(line) ?: DASHED.find(line) ?: return null
        val g = match.groupValues
        val at = buildTimestamp(
            day = g[1].toIntOrNull(),
            month = g[2].toIntOrNull(),
            year = g[3].toIntOrNull(),
            hour = g[4].toIntOrNull(),
            minute = g[5].toIntOrNull(),
            second = g[6].toIntOrNull() ?: 0,
            meridiem = g[7].takeIf { it.isNotBlank() },
        )
        return Message(at = at, sender = g[8].trim().ifBlank { null }, text = g[9])
    }

    private fun buildTimestamp(
        day: Int?,
        month: Int?,
        year: Int?,
        hour: Int?,
        minute: Int?,
        second: Int,
        meridiem: String?,
    ): LocalDateTime? {
        if (day == null || month == null || year == null || hour == null || minute == null) return null
        val fullYear = when {
            year > 1000 -> year
            // A two-digit year is this century; these exports do not predate it.
            else -> 2000 + year
        }
        val adjustedHour = when {
            meridiem == null -> hour
            meridiem.equals("PM", true) && hour < 12 -> hour + 12
            meridiem.equals("AM", true) && hour == 12 -> 0
            else -> hour
        }
        return runCatching {
            LocalDateTime.of(
                LocalDate.of(fullYear, month, day),
                LocalTime.of(adjustedHour, minute, second),
            )
        }.getOrNull()
    }

    private const val NEIGHBOUR_WINDOW_MINUTES = 3L
}
