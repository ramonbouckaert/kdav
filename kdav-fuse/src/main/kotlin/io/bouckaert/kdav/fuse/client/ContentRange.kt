package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding

/**
 * Which bytes of a file a response has (RFC 9110 section 14.4). The file has [size] bytes, if the server knows. If
 * there is a [coding], they are compressed with it, but the numbers are those of the file.
 */
internal class ContentRange private constructor(
    val coding: Coding?,
    val first: Long,
    private val last: Long,
    private val size: Long?,
) {
    val length: Long get() = last - first + 1

    /** Whether there is nothing after this. */
    val isEnd: Boolean get() = last + 1 == size

    companion object {
        private val syntax = Regex("""([\w-]+) (\d+)-(\d+)/(\d+|\*)""")
        private const val BYTES = "bytes"

        /** The unit of a `Range` header if the part should come compressed with this [coding], or as it is. */
        fun unit(coding: Coding?): String = coding?.rangeUnit ?: BYTES

        /** Null if this [header] is not valid, or not something that can be [accepted] apart from the usual unit. */
        fun parse(header: String, accepted: Coding? = null): ContentRange? {
            val (unit, first, last, size) = syntax.matchEntire(header.trim())?.destructured ?: return null
            val coding = accepted.takeUnless { unit.equals(BYTES, ignoreCase = true) }
            if (!unit.equals(unit(coding), ignoreCase = true)) return null
            val range = ContentRange(
                coding,
                first.toLongOrNull() ?: return null,
                last.toLongOrNull() ?: return null,
                if (size == "*") null else size.toLongOrNull() ?: return null,
            )
            return range.takeIf { it.first <= it.last && (it.size == null || it.last < it.size) }
        }
    }
}
