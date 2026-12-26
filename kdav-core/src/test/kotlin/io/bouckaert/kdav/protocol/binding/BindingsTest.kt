package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.davName
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** kdav's own choices in bindings. RFC conformance is tested in `standards`. */
class BindingsTest {
    @Test
    fun `parent-set is not supported`() = webDavTest {
        send("PUT", "/a", "x")
        val result = propfind("/a", body = "<propfind xmlns='DAV:'><prop><parent-set/></prop></propfind>")
        assertEquals(setOf(davName("parent-set")), result.properties("/a", 404).keys)
    }

    @Test
    fun `REBIND does not replace the collection that the source is in`() = webDavTest {
        send("MKCOL", "/c")
        send("PUT", "/c/a", "x")
        assertEquals(HttpStatusCode.Forbidden, changeBinding("REBIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c/a"))
        // BIND can, because the file is not in only one place.
        assertEquals(HttpStatusCode.NoContent, changeBinding("BIND", "/", "c", "/c/a").status)
        assertEquals("x", text("/c"))
    }

    @Test
    fun `every reason that a binding is impossible has a condition`() {
        lateinit var reason: Reason
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun bind(
                    from: ResourcePath,
                    to: ResourcePath,
                    lockTokens: Set<String>,
                    position: Position?,
                    check: (source: Resource, destination: Resource?) -> Unit,
                ): Boolean = throw StoreException(reason)
            }
        }
        val expected = mapOf(
            Reason.NotFound to (409 to "bind-source-exists"),
            Reason.IsCollection to (403 to "binding-allowed"),
            Reason.DifferentDataset to (403 to "cross-server-binding"),
            Reason.NameNotAllowed to (403 to "name-allowed"),
            Reason.NameTooLong to (403 to "name-allowed"),
            Reason.AlreadyExists to (403 to "name-allowed"),
            Reason.QuotaExceeded to (507 to "quota-not-exceeded"),
        )
        webDavTest(wrap = wrap) {
            send("PUT", "/a", "x")
            for ((failure, answer) in expected) {
                reason = failure
                val response = changeBinding("BIND", "/", "b", "/a")
                assertEquals(answer, response.status.value to error(response).first, "$failure")
            }
        }
    }
}
