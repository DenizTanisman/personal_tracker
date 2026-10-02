package com.tanisman.tracker.data.contracts

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

/**
 * Loads YAML into plain maps and lists.
 *
 * `LoadSettings` here is the safe, non-constructing configuration: no class is
 * instantiated from the document, so a contract file cannot name a type and
 * have it built. Contract files arrive from a chat transcript by way of the
 * file picker, which makes them untrusted input.
 */
object YamlLoader {
    private val settings: LoadSettings = LoadSettings.builder()
        .setLabel("contract")
        .setAllowDuplicateKeys(false)
        .setAllowRecursiveKeys(false)
        // A contract is a few kilobytes. The cap stops a hostile file from
        // exhausting memory during parsing.
        .setCodePointLimit(2 * 1024 * 1024)
        .build()

    /** @return the parsed root, or null when the document is not a mapping. */
    fun loadMap(text: String): Map<*, *>? {
        val loaded = Load(settings).loadFromString(text)
        return loaded as? Map<*, *>
    }
}

/** A collected parse or validation failure. Field-first so the UI can group them. */
data class ContractError(val field: String, val message: String) {
    override fun toString(): String = "$field: $message"
}

/**
 * Accumulates errors instead of throwing on the first.
 *
 * §2.2 is explicit: a file failing validation is rejected whole and **every**
 * failing rule is reported at once. Fixing one error at a time across four
 * round trips through a chat window is the failure mode this avoids.
 */
class ErrorBag {
    private val errors = mutableListOf<ContractError>()

    fun add(field: String, message: String) {
        errors += ContractError(field, message)
    }

    fun addIf(condition: Boolean, field: String, message: String) {
        if (condition) add(field, message)
    }

    val isEmpty: Boolean get() = errors.isEmpty()
    fun all(): List<ContractError> = errors.toList()
}

// ------------------------------------------------------------------ helpers

internal fun Map<*, *>.str(key: String): String? = (this[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }

internal fun Map<*, *>.int(key: String): Int? = when (val v = this[key]) {
    is Int -> v
    is Long -> v.toInt()
    is Number -> v.toInt()
    is String -> v.trim().toIntOrNull()
    else -> null
}

internal fun Map<*, *>.dbl(key: String): Double? = when (val v = this[key]) {
    is Number -> v.toDouble()
    is String -> v.trim().toDoubleOrNull()
    else -> null
}

internal fun Map<*, *>.list(key: String): List<*>? = this[key] as? List<*>

internal fun Map<*, *>.map(key: String): Map<*, *>? = this[key] as? Map<*, *>
