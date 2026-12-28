package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.protocol.http.RangeUnit
import io.bouckaert.kdav.protocol.http.rangeSyntax
import io.bouckaert.kdav.protocol.http.toPosition
import io.bouckaert.kdav.storage.Offset

/** The part of a file that a request changes. The [length] is null if the request does not say where the part ends. */
internal class UpdateRange(val offset: Offset, val length: Long? = null) {
    /** Whether the part can be replaced by content of which this many bytes were [received]. */
    fun fits(received: Long): Boolean = length == null || length > 0 && length == received
}

/**
 * What an `X-Update-Range` [header] says, or null if it is invalid. It is like `Range`, but without the last byte the
 * part is as long as the content, and `append` is for what comes after the end of the file.
 */
internal fun parseUpdateRange(header: String): UpdateRange? {
    if (header.trim().equals("append", ignoreCase = true)) return UpdateRange(Offset.FromEnd(0))
    if (RangeUnit.of(header) != RangeUnit.bytes) return null
    val (_, first, last) = rangeSyntax.matchEntire(header)?.destructured ?: return null
    if (first.isEmpty()) return if (last.isEmpty()) null else UpdateRange(Offset.FromEnd(last.toPosition()))
    val start = first.toPosition()
    return UpdateRange(Offset.FromStart(start), if (last.isEmpty()) null else last.toPosition() - start + 1)
}
