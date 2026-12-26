package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.SlowListing
import io.bouckaert.kdav.changedStore
import io.bouckaert.kdav.lockRequest
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storeTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

class FileResourceReaderTest {
    @Test
    fun `members in parts are the same as all at once`() = storeTest {
        repeat(1100) { directory.resolve("$it").createFile() }
        directory.resolve("c").createDirectory()
        directory.resolve(".kdav-upload-1").createFile()
        directory.resolve("link").createSymbolicLinkPointingTo(directory.resolve("1"))
        store.lock(ResourcePath(emptyList()), lockRequest()) {}
        store.membersInParts(ResourcePath(emptyList())) { flow ->
            val parts = flow.toList()
            assertTrue(parts.size >= 3 && parts.all { it.size in 1..500 }, "${parts.map { it.size }}")
            val members = store.members(ResourcePath(emptyList()))
            assertEquals(members.map { it.name }, parts.flatten().map { it.name }.sorted())
            assertEquals(1101, members.size)
            assertTrue(parts.flatten().all { it.resource.locks.size == 1 }) // the one of the collection
        }
    }

    @Test
    fun `a directory does not stay open if nobody needs the rest of it`() = storeTest {
        repeat(600) { directory.resolve("$it").createFile() }
        val disk = SlowListing(count = 500)
        val store = changedStore(directory, disk)
        // On a slow computer, there are fewer in the first part.
        store.membersInParts(ResourcePath(emptyList())) { assertTrue(it.first().size in 1..500) }
        assertEquals(0, disk.open.get())
        assertFailsWith<IllegalStateException> {
            store.membersInParts(ResourcePath(emptyList())) { parts -> parts.collect { error("the client is gone") } }
        }
        assertEquals(0, disk.open.get())
    }

    @Test
    fun `only a collection that is there has members`() = storeTest {
        put("x")
        val failure = assertFailsWith<StoreException> { store.membersInParts(path("missing")) { fail("it began") } }
        assertEquals(Reason.NotFound, failure.reason)
        assertFailsWith<StoreException> { store.membersInParts(file) { fail("it began") } }
    }
}
