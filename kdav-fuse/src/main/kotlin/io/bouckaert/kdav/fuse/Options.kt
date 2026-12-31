package io.bouckaert.kdav.fuse

import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Path

/** What the command line says. */
internal class Options(
    /** The folder on the server. */
    val url: URI,
    /** Where to show it on this computer. */
    val folder: Path,
    val user: String?,
    /** Has the password in its first line. If this is null, there is a prompt for it. */
    val passwordFile: Path?,
    /** Whether to use only what is in a standard, and `PATCH` like SabreDAV, whatever else the server can do. */
    val isVanilla: Boolean,
    /** For libfuse. */
    val mountOptions: List<String>,
) {
    companion object {
        val usage = """
            Usage: kdav-fuse [options] <url> <folder>

            Shows a folder of a kdav server as a folder of this computer, until it is unmounted or kdav-fuse is stopped.

              --user <name>            log in as this user
              --password-file <file>   read the password from the first line of this file instead of asking for it
              --vanilla                use only WebDAV as in the RFCs and PATCH of SabreDAV, also for other servers
              -o <option>[,...]        an option of libfuse, such as ro, allow_other or uid=<number>
        """.trimIndent()

        /** Throws [IllegalArgumentException] with a message for the user if these [arguments] make no sense. */
        fun parse(arguments: List<String>): Options {
            val rest = ArrayDeque(arguments)
            val places = mutableListOf<String>()
            val mountOptions = mutableListOf<String>()
            var user: String? = null
            var passwordFile: Path? = null
            var isVanilla = false
            while (rest.isNotEmpty()) {
                val argument = rest.removeFirst()
                fun value() = requireNotNull(rest.removeFirstOrNull()) { "$argument needs a value" }
                when (argument) {
                    "--user" -> user = value()
                    "--password-file" -> passwordFile = Path.of(value())
                    "--vanilla" -> isVanilla = true
                    "-o" -> mountOptions += value()
                    else -> {
                        require(!argument.startsWith('-')) { "There is no option $argument" }
                        places += argument
                    }
                }
            }
            require(places.size == 2) { "kdav-fuse needs a URL and a folder" }
            require(passwordFile == null || user != null) { "--password-file needs --user" }
            return Options(parseUrl(places[0]), Path.of(places[1]), user, passwordFile, isVanilla, mountOptions)
        }

        private fun parseUrl(text: String): URI {
            val url = try {
                URI(text)
            } catch (_: URISyntaxException) {
                null
            }
            require(url?.host != null && url.scheme?.lowercase() in setOf("http", "https")) {
                "$text is not a URL of a server"
            }
            require(url.rawUserInfo == null) { "Use --user instead of a name in the URL" }
            require(url.rawQuery == null && url.rawFragment == null) { "$text is not the URL of a folder" }
            // Everything else compares it.
            return URI(url.scheme.lowercase() + text.substring(url.scheme.length))
        }
    }
}
