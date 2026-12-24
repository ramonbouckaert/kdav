package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.storage.SystemUser
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertContains

/** `LinuxUsersTest` in `kdav-server` tests the rest, because it takes root to act as another user. */
class ThreadUserTest {
    @Test
    fun `a virtual thread cannot act as another user`() {
        val failure = CompletableFuture<Throwable?>()
        Thread.startVirtualThread {
            failure.complete(runCatching { ThreadUser.run(SystemUser(1, 1, listOf(1))) { } }.exceptionOrNull())
        }
        assertContains(failure.get()?.message.orEmpty(), "platform threads")
    }
}
