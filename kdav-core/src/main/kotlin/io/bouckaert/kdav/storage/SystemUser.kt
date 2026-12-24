package io.bouckaert.kdav.storage

/** A Linux user, and every group that they are in. */
public class SystemUser(public val id: Int, public val group: Int, public val groups: List<Int>) {
    public companion object {
        /** Looks up a user by name. Later changes to their groups are not noticed. */
        public fun find(name: String): SystemUser =
            SystemUser(id("-u", name).single(), id("-g", name).single(), id("-G", name))

        /** Asks `id`, because users can come from other places than `/etc/passwd`. */
        private fun id(option: String, name: String): List<Int> {
            val process = ProcessBuilder("id", option, "--", name)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            require(process.waitFor() == 0) { "There is no Linux user called $name" }
            return output.trim().split(' ').map { it.toUInt().toInt() }
        }
    }
}
