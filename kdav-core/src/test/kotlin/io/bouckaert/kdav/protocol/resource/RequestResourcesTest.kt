package io.bouckaert.kdav.protocol.resource

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.webDavTest
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.moveTo
import kotlin.test.Test
import kotlin.test.assertEquals

/** What happens to the collection `b` while a request goes through everything in the root. */
class RequestResourcesTest {
    /** This is done when `b` has been found, but nobody has looked into it yet. */
    private var change = {}

    private fun changing(store: ResourceStore) = object : ResourceStore by store {
        override suspend fun members(path: ResourcePath): List<Member> {
            if (path.segments == listOf("b")) change()
            return store.members(path)
        }
    }

    private fun test(test: suspend WebDavTestScope.() -> Unit) = webDavTest(wrap = ::changing) {
        for (name in listOf("a", "b", "c")) directory.resolve(name).createDirectory().resolve("file").createFile()
        test()
    }

    private suspend fun WebDavTestScope.listed() = propfind("/", "infinity").hrefs.toSet()

    /** Whoever keeps a copy would otherwise delete all that is in there. */
    @Test
    fun `a collection that has just been moved or deleted does not look empty`() = test {
        val folder = directory.resolve("b")
        val others = setOf("/", "/a/", "/a/file", "/c/", "/c/file")
        assertEquals(others + "/b/" + "/b/file", listed())
        change = { folder.moveTo(directory.resolve("d")) }
        assertEquals(others, listed())
        directory.resolve("d").moveTo(folder)
        change = { folder.toFile().deleteRecursively() }
        assertEquals(others, listed())
    }

    @Test
    fun `a collection that the user may not read anymore has no members`() = test {
        change = { throw StoreException(Reason.NotPermitted) }
        assertEquals(setOf("/", "/a/", "/a/file", "/b/", "/c/", "/c/file"), listed())
    }

    @Test
    fun `there is no answer if the disk fails`() = test {
        change = { throw StoreException(Reason.Forbidden) }
        assertEquals(403, status("PROPFIND", "/", "Depth" to "infinity"))
    }
}
