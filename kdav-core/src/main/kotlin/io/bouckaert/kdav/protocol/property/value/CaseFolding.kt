package io.bouckaert.kdav.protocol.property.value

/** Makes two strings the same if they differ only by case, as section 5.18 of the Unicode Standard describes. */
internal fun String.foldCase(): String {
    if (all { it.code < 0x80 }) return lowercase()
    return buildString {
        this@foldCase.codePoints().forEach { character ->
            when (character) {
                // These belong together only in Turkic languages.
                0x130 -> append("i\u0307")
                0x131 -> appendCodePoint(character)
                0x1E9E -> append("ss") // Java has no upper case for this one
                // One at a time, because the lower case of a sigma depends on what is next to it.
                else -> Character.toString(character).uppercase().codePoints()
                    .forEach { appendCodePoint(Character.toLowerCase(it)) }
            }
        }
    }
}
