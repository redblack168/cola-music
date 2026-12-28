package com.colamusic.core.database.search

/**
 * Builds a SQLite FTS4 MATCH expression from a normalized user query.
 *
 * Strategy:
 *   - Split the query on whitespace.
 *   - Each non-empty token becomes a prefix match (`token*`).
 *   - Tokens are AND-joined (SQLite FTS4 default).
 *   - Characters that conflict with the FTS query grammar (" - : " etc.) are
 *     stripped.
 */
object FtsQuery {
    private val WHITESPACE = Regex("""\s+""")
    private val STRIPPED = Regex("""["'()\-\*:\^+\[\]{}?~!\\/;\|<>=]""")
    private val FTS_OPERATORS = setOf("AND", "OR", "NOT", "NEAR")

    fun build(normalized: String): String {
        if (normalized.isBlank()) return ""
        return normalized.trim()
            .split(WHITESPACE)
            .asSequence()
            .map { rawTok ->
                val rawUpper = rawTok.uppercase()
                val cleaned = rawTok.replace(STRIPPED, "")
                if (cleaned.isBlank()) "" else {
                    val upper = cleaned.uppercase()
                    val isOp = upper in FTS_OPERATORS || rawUpper.startsWith("NEAR/")
                    val safe = if (isOp) cleaned.lowercase() else cleaned
                    "$safe*"
                }
            }
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    /**
     * Escapes SQLite LIKE pattern metacharacters (`\`, `%`, `_`) for use with `ESCAPE '\'`.
     */
    fun escapeLike(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 4)
        for (c in raw) {
            if (c == '\\' || c == '%' || c == '_') sb.append('\\')
            sb.append(c)
        }
        return sb.toString()
    }
}
