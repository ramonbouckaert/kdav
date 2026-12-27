package io.bouckaert.kdav.protocol.http

/** One range of bytes. Without the first number, the second says how many there are at the end of the file. */
internal val byteRange = Regex("""bytes=\s*(\d*)-(\d*)\s*""", RegexOption.IGNORE_CASE)

/**
 * The part that a `Range` [header] asks for, of a file with this [length] (RFC 9110 section 14). It is empty if the
 * file does not have that part, and null if the server may send the whole file instead. kdav does so if there are
 * several ranges, if they are invalid, and if the file is empty.
 */
internal fun parseRange(header: String, length: Long): LongRange? {
    val (first, last) = byteRange.matchEntire(header)?.groupValues?.drop(1) ?: return null
    if (length == 0L || first.isEmpty() && last.isEmpty()) return null
    if (first.isEmpty()) return (length - last.toPosition()).coerceAtLeast(0) until length
    val start = first.toPosition()
    val end = if (last.isEmpty()) Long.MAX_VALUE else last.toPosition()
    return when {
        end < start -> null
        start >= length -> LongRange.EMPTY
        else -> start..end.coerceAtMost(length - 1)
    }
}

/** No file is as long as the highest number, so it can stand for those that are higher. */
internal fun String.toPosition(): Long = toLongOrNull() ?: Long.MAX_VALUE
