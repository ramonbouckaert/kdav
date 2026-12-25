package io.bouckaert.kdav.server

import io.bouckaert.kdav.storage.zfs.ZfsStore
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.time.Duration
import java.time.InstantSource

/** A program that does what the server does every hour, but as it will be in two days. */
internal object HousekeepingAhead {
    @JvmStatic
    fun main(arguments: Array<String>) {
        val clock = InstantSource.offset(InstantSource.system(), Duration.ofDays(2))
        runBlocking { ZfsStore(Path.of(arguments.single()), clock = clock).removeExpired() }
    }
}
