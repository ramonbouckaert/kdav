package io.bouckaert.kdav.fuse.client

/** One way to log in that a server offers in `WWW-Authenticate` (RFC 9110 section 11.6.1). */
internal class Challenge(private val scheme: String, private val parameters: Map<String, String>) {
    /** The parameter with this [name], which is in lower case. */
    operator fun get(name: String): String? = parameters[name]

    fun isFor(name: String): Boolean = scheme.equals(name, ignoreCase = true)

    companion object {
        private const val TOKEN = """[\w!#$%&'*+.^`|~-]+"""
        private val item = Regex("""($TOKEN)(?:\s*=\s*(?:"((?:[^"\\]|\\.)*)"|($TOKEN)))?""")
        private val escaped = Regex("""\\(.)""")

        /** All that these [headers] offer. One of them can have several. */
        fun parse(headers: List<String>): List<Challenge> = headers.flatMap { header ->
            val challenges = mutableListOf<Pair<String, MutableMap<String, String>>>()
            for (match in item.findAll(header)) {
                val (name, quoted, plain) = match.destructured
                // What has no value is the name of the next scheme.
                if ('=' !in match.value) challenges += name to mutableMapOf()
                else challenges.lastOrNull()?.second?.put(name.lowercase(), plain + quoted.replace(escaped, "$1"))
            }
            challenges.map { (scheme, parameters) -> Challenge(scheme, parameters) }
        }
    }
}
