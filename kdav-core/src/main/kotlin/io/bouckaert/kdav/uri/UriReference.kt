package io.bouckaert.kdav.uri

/** A URI, or a reference that is relative to one (RFC 3986 section 4.1). */
internal class UriReference private constructor(
    private val text: String,
    private val scheme: String?,
    private val authority: String?,
    private val path: String,
) {
    override fun toString(): String = text

    /** Whether this is a URI and not relative to one. */
    val isAbsolute: Boolean get() = scheme != null

    /** The URI that this means at [base], which must be the URL of a path on a server (RFC 3986 section 5.2.2). */
    fun resolve(base: UriReference): String {
        val server = "${base.scheme}://${base.authority}"
        // What follows the path in this reference.
        val rest = text.drop(text.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) text.length else it })
        return when {
            scheme != null -> text
            authority != null -> "${base.scheme}://$authority${withoutDots(path)}$rest"
            path.startsWith('/') -> server + withoutDots(path) + rest
            path.isNotEmpty() -> server + withoutDots(base.path.substringBeforeLast('/') + "/" + path) + rest
            else -> server + base.path + rest
        }
    }

    companion object {
        private const val COMMON = """\w.~!$&'()*+,;=%-"""
        private const val AUTHORITY = "(?:[$COMMON:]*+@)?+(?:\\[([$COMMON:]++)]|[$COMMON]*+)(?::\\d*+)?+"

        // Possessive, so that a long reference takes no longer to refuse than to accept.
        private val syntax = Regex(
            "(?:([A-Za-z][A-Za-z0-9+.-]*+):)?+(?://($AUTHORITY))?+([$COMMON:@/]*+)" +
                "(?:\\?[$COMMON:@/?]*+)?+(?:#[$COMMON:@/?]*+)?+",
        )
        private val badEscape = Regex("%(?![0-9A-Fa-f]{2})")

        /** Null if [text] is not legal. */
        fun parse(text: String): UriReference? {
            if (badEscape.containsMatchIn(text)) return null
            val groups = syntax.matchEntire(text)?.groups ?: return null
            val (scheme, authority) = (1..2).map { groups[it]?.value }
            if (groups[3]?.let { isIpLiteral(it.value) } == false) return null
            val path = groups[4]?.value.orEmpty()
            val isLegalPath = when {
                authority != null -> path.isEmpty() || path.startsWith('/')
                path.startsWith("//") -> false
                else -> scheme != null || ':' !in path.substringBefore('/')
            }
            return if (isLegalPath) UriReference(text, scheme, authority, path) else null
        }

        /** Applies the `.` and `..` segments of a path that is empty or starts with a slash (section 5.2.4). */
        private fun withoutDots(path: String): String {
            if (path.isEmpty()) return path
            val result = mutableListOf<String>()
            for (segment in path.split('/').drop(1)) when (segment) {
                "." -> {}
                ".." -> result.removeLastOrNull()
                else -> result += segment
            }
            val last = path.substringAfterLast('/')
            if (last == "." || last == "..") result += ""
            return "/" + result.joinToString("/")
        }
    }
}
