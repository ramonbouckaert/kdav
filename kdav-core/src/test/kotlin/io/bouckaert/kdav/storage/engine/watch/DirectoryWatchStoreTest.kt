package io.bouckaert.kdav.storage.engine.watch

import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.testStore
import io.bouckaert.kdav.withTestDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createDirectory
import kotlin.io.path.moveTo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DirectoryWatchStoreTest {
    @Test
    fun `only a collection that the user can read is watched`() = storeTest {
        put("x")
        directory.resolve("c").createDirectory().toFile().setReadable(false)
        val reasons = mapOf("a" to Reason.NotFound, "missing" to Reason.NotFound, "c" to Reason.NotPermitted)
        for ((name, reason) in reasons) {
            val failure = assertFailsWith<StoreException>(name) { store.watch(path(name)) { error("It is watched") } }
            assertEquals(reason, failure.reason, name)
        }
    }

    @Test
    fun `it is noticed after a while that a collection was moved`() = withTestDirectory { directory ->
        val collection = directory.resolve("c").createDirectory()
        // Linux says nothing about that. With virtual time, this does not wait for the store to look again.
        runTest {
            testStore(directory).watch(ResourcePath(listOf("c"))) { changes ->
                val move = async(Dispatchers.IO) {
                    Thread.sleep(200)
                    collection.moveTo(directory.resolve("d"))
                }
                assertEquals(emptyList(), changes.toList())
                move.await()
            }
        }
    }
}
