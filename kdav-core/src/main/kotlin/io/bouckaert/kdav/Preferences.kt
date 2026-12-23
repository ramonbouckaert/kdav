package io.bouckaert.kdav

import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header

internal const val PREFER = "Prefer"
internal const val MINIMAL = "return=minimal"
internal const val REPRESENTATION = "return=representation"
internal const val DEPTH_NOROOT = "depth-noroot"

/** What a client would like, but does not insist on: RFC 7240, with the preferences used by RFC 8144. */
internal class Preferences(header: String) {
    /** By lower case name. If a preference is repeated, only the first one counts. */
    private val values = header.splitUnquoted(',').asReversed().associate { preference ->
        val parts = preference.splitUnquoted(';').first().split('=', limit = 2).map { it.trim() }
        parts.first().lowercase() to parts.drop(1).joinToString("").removeSurrounding("\"")
    }

    val isMinimal: Boolean get() = values["return"] == "minimal"
    val wantsRepresentation: Boolean get() = values["return"] == "representation"
    val excludesRoot: Boolean get() = DEPTH_NOROOT in values
}

internal val ApplicationCall.preferences: Preferences
    get() = Preferences(request.headers.getAll(PREFER).orEmpty().joinToString(","))

/** Tells the client which of its preferences were followed. */
internal fun ApplicationCall.preferencesApplied(vararg applied: String?) {
    val value = applied.filterNotNull().joinToString()
    if (value.isNotEmpty()) response.header("Preference-Applied", value)
}

private fun String.splitUnquoted(separator: Char): List<String> {
    val parts = mutableListOf<String>()
    var start = 0
    var isQuoted = false
    var index = 0
    while (index < length) {
        when (this[index]) {
            '\\' -> if (isQuoted) index++ // skips the escaped character
            '"' -> isQuoted = !isQuoted
            separator -> if (!isQuoted) {
                parts += substring(start, index)
                start = index + 1
            }
        }
        index++
    }
    return parts + substring(start)
}
