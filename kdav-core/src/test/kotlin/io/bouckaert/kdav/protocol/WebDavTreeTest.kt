package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.namespace.QName
import kotlin.io.path.createDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class WebDavTreeTest {
    @Test
    fun `paths cannot leave the root`() = webDavTest {
        directory.resolve("inner").createDirectory()
        for (path in listOf("/%2e%2e/x", "/inner/%2E%2E/%2e%2e/x", "/a%00b")) {
            assertEquals(HttpStatusCode.BadRequest, send("PUT", path, "x").status, path)
        }
    }

    /** RFC 9110 section 15.5.6 demands `Allow` with every 405, which [send] checks too. */
    @Test
    fun `the client hears what works if somebody else has just created the same`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                override suspend fun createCollection(
                    path: ResourcePath,
                    properties: Map<QName, Element>,
                    lockTokens: Set<String>,
                    orderingType: String?,
                    position: Position?,
                ): Resource {
                    store.createCollection(path)
                    return store.createCollection(path, properties, lockTokens, orderingType, position)
                }
            }
        }
        webDavTest(wrap = wrap) {
            val response = send("MKCOL", "/c")
            assertEquals(HttpStatusCode.MethodNotAllowed, response.status)
            assertEquals(send("OPTIONS", "/c/").headers["Allow"], response.headers["Allow"])
        }
    }

    @Test
    fun `the client hears why it cannot find out what works`() {
        val wrap = { store: ResourceStore ->
            object : ResourceStore by store {
                private var isTaken = false

                override suspend fun find(path: ResourcePath): Resource? =
                    if (isTaken) throw StoreException(Reason.NotPermitted) else store.find(path)

                override suspend fun createCollection(
                    path: ResourcePath,
                    properties: Map<QName, Element>,
                    lockTokens: Set<String>,
                    orderingType: String?,
                    position: Position?,
                ): Resource {
                    isTaken = true // by somebody who lets nobody see it
                    throw StoreException(Reason.AlreadyExists)
                }
            }
        }
        webDavTest(wrap = wrap) { assertEquals(HttpStatusCode.Forbidden, send("MKCOL", "/c").status) }
    }
}
