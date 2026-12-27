package io.bouckaert.kdav.fuse.client

/** Which bytes of a file a response has (RFC 9110 section 14.4). The file has [size] bytes, if the server knows. */
internal class ContentRange private constructor(val first: Long, private val last: Long, private val size: Long?) {
    val length: Long get() = last - first + 1

    /** Whether there is nothing after this. */
    val isEnd: Boolean get() = last + 1 == size

    companion object {
        private val syntax = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        /** Null if this [header] is not valid. */
        fun parse(header: String): ContentRange? {
            val (first, last, size) = syntax.matchEntire(header.trim())?.destructured ?: return null
            val range = ContentRange(
                first.toLongOrNull() ?: return null,
                last.toLongOrNull() ?: return null,
                if (size == "*") null else size.toLongOrNull() ?: return null,
            )
            return range.takeIf { it.first <= it.last && (it.size == null || it.last < it.size) }
        }
    }
}
