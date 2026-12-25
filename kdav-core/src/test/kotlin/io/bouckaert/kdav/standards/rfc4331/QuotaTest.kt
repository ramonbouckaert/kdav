package io.bouckaert.kdav.standards.rfc4331

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.TransferResult
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import java.nio.channels.WritableByteChannel
import java.time.Instant
import javax.xml.namespace.QName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val AVAILABLE = davName("quota-available-bytes")
private val USED = davName("quota-used-bytes")

/** The precondition code for each limit. */
private val conditions = mapOf(
    Reason.QuotaExceeded to "quota-not-exceeded",
    Reason.DiskFull to "sufficient-disk-space",
)

/** A store that can be read, but has no space for anything new. */
private class FullStore(private val store: ResourceStore, private val reason: Reason) : ResourceStore by store {
    override suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        position: Position?,
        modified: Instant?,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ) = throw StoreException(reason)

    override suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        position: Position?,
        modified: Instant?,
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ) = throw StoreException(reason)

    override suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String>,
        modified: Instant?,
        update: (Resource) -> Map<QName, Element>,
    ) = throw StoreException(reason)

    override suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        orderingType: String?,
        position: Position?,
    ) = throw StoreException(reason)

    /** Reports that a member did not fit. */
    override suspend fun copy(
        from: ResourcePath,
        to: ResourcePath,
        recurse: Boolean,
        lockTokens: Set<String>,
        position: Position?,
        version: String?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ) = TransferResult(true, listOf(ResourceFailure(to / "member", false, StoreException(reason))))

    override suspend fun move(
        from: ResourcePath,
        to: ResourcePath,
        lockTokens: Set<String>,
        position: Position?,
        check: (source: Resource, destination: Resource?) -> Unit,
    ) = throw StoreException(reason)

    override suspend fun lock(
        path: ResourcePath,
        request: LockRequest,
        lockTokens: Set<String>,
        position: Position?,
        check: (Resource?) -> Unit,
    ) = throw StoreException(reason)
}

class QuotaTest {
    private suspend fun WebDavTestScope.quota(path: String, content: String) =
        propfind(path, body = "<propfind xmlns='DAV:'>$content</propfind>")

    @Test
    fun `3 and 4 every collection has both properties in octets`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/", "/c/")) {
            val properties = quota(path, "<prop><quota-available-bytes/><quota-used-bytes/></prop>").properties(path)
            assertEquals(setOf(AVAILABLE, USED), properties.keys)
            for ((name, value) in properties) assertTrue(value.textContent.matches(Regex("[0-9]+")), "$name")
            assertTrue(properties[AVAILABLE]!!.textContent.toLong() > 0)
        }
    }

    @Test
    fun `2 allprop leaves the properties out unless they are included`() = webDavTest {
        for (names in listOf(quota("/", "<allprop/>"), propfind("/")).map { it.properties("/").keys }) {
            assertTrue(AVAILABLE !in names && USED !in names)
        }
        val included = quota("/", "<allprop/><include><quota-used-bytes/></include>").properties("/").keys
        assertTrue(USED in included && AVAILABLE !in included)
    }

    @Test
    fun `2 propname lists the properties`() = webDavTest {
        val properties = quota("/", "<propname/>").properties("/")
        for (name in listOf(AVAILABLE, USED)) assertEquals("", properties[name]?.textContent, "$name")
    }

    @Test
    fun `3 and 4 the properties are protected`() = webDavTest {
        send("MKCOL", "/c")
        for (name in listOf(AVAILABLE, USED)) {
            val prop = "<prop><${name.localPart}>1</${name.localPart}></prop>"
            for (instruction in listOf("set", "remove")) {
                val body = "<propertyupdate xmlns='DAV:'><$instruction>$prop</$instruction></propertyupdate>"
                val result = proppatch("/c/", body)
                assertEquals(setOf(name), result.properties("/c/", 403).keys)
                assertEquals(davName("cannot-modify-protected-property"), result.condition("/c/", 403))
            }
        }
    }

    @Test
    fun `6 a request that does not fit gets 507 with the limit that was reached`() {
        for ((reason, condition) in conditions) webDavTest(wrap = { FullStore(it, reason) }) {
            for (method in listOf("PUT", "POST", "MKCOL", "LOCK", "MOVE")) {
                val response = when (method) {
                    "PUT" -> send("PUT", "/a", "x")
                    "POST" -> send("POST", "/", "x")
                    "LOCK" -> lock("/a")
                    "MOVE" -> transfer("MOVE", "/", "/b")
                    else -> send(method, "/a")
                }
                assertEquals(HttpStatusCode.InsufficientStorage, response.status, method)
                assertEquals(condition to emptyList(), error(response), method)
            }
        }
    }

    @Test
    fun `6 the limit is reported in multistatus responses too`() {
        for ((reason, condition) in conditions) webDavTest(wrap = { FullStore(it, reason) }) {
            val copy = multiStatus(transfer("COPY", "/", "/b"))
            assertEquals("HTTP/1.1 507 Insufficient Storage", copy.status("/b/member"))
            assertEquals(davName(condition), copy.error("/b/member"))

            val body = "<propertyupdate xmlns='DAV:'><set><prop><p/></prop></set></propertyupdate>"
            assertEquals(davName(condition), proppatch("/", body).condition("/", 507))
        }
    }
}
