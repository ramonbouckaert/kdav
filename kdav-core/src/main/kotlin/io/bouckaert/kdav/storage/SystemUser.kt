package io.bouckaert.kdav.storage

/** A Linux user. [group] is the group of files that they create, and [groups] are all that they are in. */
public class SystemUser(
    public val id: Int,
    public val name: String,
    public val group: Int,
    public val groups: List<SystemGroup>,
) {
    public companion object {
        /** The user that runs this process. */
        internal val process: SystemUser by lazy { lookUp() }

        /** Looks up a user by name. Later changes to their groups are not noticed. */
        public fun find(name: String): SystemUser = lookUp("--", name)

        private fun lookUp(vararg user: String): SystemUser {
            fun ids(option: String): List<Int> {
                val (output, isDone) = id(option, *user)
                require(isDone) { "There is no Linux user called ${user.last()}" }
                return output.trim().split(' ').map { it.toUInt().toInt() }
            }

            val id = ids("-u").single()
            // For a user or group without a name, this reports an error but still prints the number.
            val name = id("-un", *user).first.trim().ifEmpty { id.toUInt().toString() }
            val groups = ids("-G")
            val names = id("-Gnz", *user).first.split('\u0000')
            return SystemUser(id, name, ids("-g").single(), groups.mapIndexed { i, group ->
                SystemGroup(group, names.getOrNull(i)?.ifEmpty { null } ?: group.toUInt().toString())
            })
        }

        /** Asks `id`, because users can come from other places than `/etc/passwd`. */
        private fun id(vararg arguments: String): Pair<String, Boolean> {
            val process = ProcessBuilder("id", *arguments).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            return output to (process.waitFor() == 0)
        }
    }
}

public class SystemGroup(public val id: Int, public val name: String)
