package io.bouckaert.kdav.protocol.search.condition

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.property.value.foldCase

/** Text with wildcards: `_` for any character, and `%` for any number of them (RFC 5323 section 5.15.1). */
internal class Pattern(text: String, private val isCaseless: Boolean) {
    /** Characters, or one of the constants. */
    private val parts: IntArray = parse(text)

    private fun parse(text: String): IntArray {
        val found = mutableListOf<Int>()
        val literal = StringBuilder()
        fun endLiteral() {
            found += characters(literal.toString()).toList()
            literal.clear()
        }
        var isEscaped = false
        for (char in text) when {
            isEscaped -> {
                if (char !in "\\%_") badRequest()
                literal.append(char)
                isEscaped = false
            }
            char == '\\' -> isEscaped = true
            char == '%' || char == '_' -> {
                endLiteral()
                found += if (char == '%') ANY_NUMBER else ANY
            }
            else -> literal.append(char)
        }
        if (isEscaped) badRequest()
        endLiteral()
        return found.toIntArray()
    }

    private fun characters(text: String): IntArray =
        (if (isCaseless) text.foldCase() else text).codePoints().toArray()

    fun matches(value: String): Boolean {
        val characters = characters(value)
        var part = 0
        var index = 0
        // Where to go on if this does not work out: with the last % standing for one character more.
        var retryPart = -1
        var retryIndex = 0
        while (index < characters.size) {
            if (part < parts.size && parts[part] == ANY_NUMBER) {
                retryPart = ++part
                retryIndex = index
            } else if (part < parts.size && (parts[part] == ANY || parts[part] == characters[index])) {
                part++
                index++
            } else if (retryPart >= 0) {
                part = retryPart
                index = ++retryIndex
            } else {
                return false
            }
        }
        while (part < parts.size && parts[part] == ANY_NUMBER) part++
        return part == parts.size
    }

    private companion object {
        const val ANY = -1
        const val ANY_NUMBER = -2
    }
}
