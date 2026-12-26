package io.bouckaert.kdav.server

import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storage.zfs.ZfsStore
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

/**
 * A program that tries to add a file to the directory in its argument as Linux users that do not exist here. The first
 * could be given its groups but not its user, and the other neither. Prints why each of them fails.
 */
internal object UnknownUsers {
    private const val UNKNOWN = 5_000_000

    @JvmStatic
    fun main(arguments: Array<String>) {
        val store = ZfsStore(Path.of(arguments.single()))
        for (group in listOf(0, UNKNOWN)) {
            val user = User("unknown", SystemUser(UNKNOWN, "unknown", group, emptyList()))
            val failure = runCatching {
                runBlocking { store.actingAs(user).put(ResourcePath(listOf("by-$group")), Upload {}) {} }
            }.exceptionOrNull()
            println(failure?.message)
        }
    }
}
