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

/** How much more can be stored, in bytes. */
private val AVAILABLE = davName("quota-available-bytes")
/** How much is in use, in bytes. */
private val USED = davName("quota-used-bytes")

/** The precondition code for each limit ([section 6](https://www.rfc-editor.org/rfc/rfc4331.html#section-6)). */
private val conditions = mapOf(
    Reason.QuotaExceeded to "quota-not-exceeded",
    Reason.DiskFull to "sufficient-disk-space",
)

/**
 * A store that can be read, but has no space for anything new.
 *
 * It fails for the given [reason] whenever something would be written. So the tests here don't need to fill up a real
 * disk, and can try both reasons. `storage/zfs` has tests with a real quota.
 */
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
        isExecutable: Boolean?,
        update: (Resource) -> Map<QName, Element>,
    ) = throw StoreException(reason)

    override suspend fun createCollection(
        path: ResourcePath,
        properties: Map<QName, Element>,
        lockTokens: Set<String>,
        orderingType: String?,
        position: Position?,
    ) = throw StoreException(reason)

    /** Reports that a member did not fit. The other methods fail as a whole. */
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

/**
 * Quota and size properties (RFC 4331): the two properties of collections, and what a client is told when there is no
 * space left.
 *
 * File managers show these values as the size of a drive and the free space on it. kdav takes them from the file
 * system, so they are the figures that `df` gives. That the figures are right is tested in `storage/zfs`, because it is
 * not a question of the protocol.
 */
class QuotaTest {
    /** Sends a PROPFIND for [path] alone, with this [content] in the `propfind` element. */
    private suspend fun WebDavTestScope.quota(path: String, content: String) =
        propfind(path, body = "<propfind xmlns='DAV:'>$content</propfind>")

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4331.html#section-3):
     *
     * > Support for this property is REQUIRED on collections, and OPTIONAL on other resources.
     *
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4331.html#section-3):
     *
     * > The DAV:quota-available-bytes property value is the value in octets representing the amount of additional disk
     * > space beyond the current allocation that can be allocated to this resource before further allocations will be
     * > refused.
     *
     * [section 4](https://www.rfc-editor.org/rfc/rfc4331.html#section-4) requires the other property in the same words.
     * The values must be plain numbers without a unit or a fraction. The test cannot know how much space there is, only
     * that there must be some.
     */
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

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc4331.html#section-2):
     *
     * > A `<DAV:allprop>` PROPFIND request SHOULD NOT return any of the properties defined by this document.
     *
     * The two forms of a request for all properties are tried: `allprop`, and no body at all. RFC 4918 has a way to ask
     * for more, the `include` element
     * ([RFC 4918 section 14.8](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.8)). With it only the property
     * that is named may be added.
     */
    @Test
    fun `2 allprop leaves the properties out unless they are included`() = webDavTest {
        for (names in listOf(quota("/", "<allprop/>"), propfind("/")).map { it.properties("/").keys }) {
            assertTrue(AVAILABLE !in names && USED !in names)
        }
        val included = quota("/", "<allprop/><include><quota-used-bytes/></include>").properties("/").keys
        assertTrue(USED in included && AVAILABLE !in included)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc4331.html#section-2):
     *
     * > these property names MUST be returned in a `<DAV:propname>` request for a resource that supports the properties
     *
     * This is how a client can find out that the server has them. There must be names but no values.
     */
    @Test
    fun `2 propname lists the properties`() = webDavTest {
        val properties = quota("/", "<propname/>").properties("/")
        for (name in listOf(AVAILABLE, USED)) assertEquals("", properties[name]?.textContent, "$name")
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4331.html#section-3):
     *
     * > A 403 Forbidden response is RECOMMENDED for attempts to write a protected property, and the server SHOULD
     * > include an XML error body as defined by DeltaV \[RFC3253\] with the `<DAV:cannot-modify-protected-property/>`
     * > precondition tag.
     *
     * A client can neither set nor remove them. A quota is set by the administrator on the dataset. If kdav stored such
     * a value as a dead property, the client would believe that it has more space than there is.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4331.html#section-6):
     *
     * > This status code SHOULD be used when a client request (e.g., a PUT, PROPFIND, MKCOL, MOVE, or COPY) fails
     * > because it would exceed their quota or physical storage limits. In order to differentiate the response from
     * > other storage problems, the server SHOULD include an XML error body
     *
     * There are two reasons why something does not fit, and they need different help: the user has reached their quota
     * (`quota-not-exceeded`), or the disk is full (`sufficient-disk-space`). Every method that can need space is tried
     * with both. A LOCK is among them because it creates a file at a URL where nothing exists.
     */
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

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4331.html#section-6):
     *
     * > (DAV:quota-not-exceeded): the request MUST NOT cause the allocated quota to be exceeded.
     * > (DAV:sufficient-disk-space): there is sufficient physical space to execute the request.
     *
     * Two methods can fail in part, and then the status of the whole answer is 207. A COPY of a collection has one file
     * that did not fit, and a PROPPATCH has a property that did not. The 507 and the condition must be in the part of
     * the answer that belongs to them.
     */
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
