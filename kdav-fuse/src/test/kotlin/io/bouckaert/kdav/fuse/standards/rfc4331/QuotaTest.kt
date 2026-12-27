package io.bouckaert.kdav.fuse.standards.rfc4331

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.Quota
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import io.bouckaert.kdav.fuse.file.RemoteFiles
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How much room there is on the server (RFC 4331), which programs like `df` show. */
class QuotaTest {
    /** What programs hear if the server has these [properties]. */
    private fun quota(properties: String): Quota =
        FakeServer.always(FakeServer.found("/", properties)).use { RemoteFiles(WebDavClient(it.url)).quota() }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4331.html#section-3) and [section
     * 4](https://www.rfc-editor.org/rfc/rfc4331.html#section-4):
     *
     * > The DAV:quota-available-bytes property value is the value in octets representing the amount of additional disk
     * > space beyond the current allocation that can be allocated to this resource before further allocations will be
     * > refused.
     *
     * > The DAV:quota-used-bytes value is the value in octets representing the amount of space used by this resource
     *
     * Both can be more than 32 bits have room for.
     */
    @Test
    fun `3 and 4 the room is what the server says`() {
        val available = "<quota-available-bytes>5000000000000</quota-available-bytes>"
        val quota = quota("$available<quota-used-bytes>7000000000</quota-used-bytes>")
        assertEquals(5_000_000_000_000, quota.available)
        assertEquals(7_000_000_000, quota.used)
    }

    /**
     * [Section 3](https://www.rfc-editor.org/rfc/rfc4331.html#section-3):
     *
     * > A client cannot entirely assume that there is no quota enforced on a resource that does not have this property,
     * > but might as well act as if there is no quota.
     *
     * Many programs look how much room there is before they copy something, and Linux has no way to tell them that
     * nobody knows. A 0 would keep them from trying. So it has to be more than anybody needs, here a terabyte.
     */
    @Test
    fun `3 a server that does not say has room for everything`() {
        assertTrue(quota("").available > 1L shl 40)
        assertTrue(quota("<quota-used-bytes>5</quota-used-bytes>").available > 1L shl 40)
    }

    /**
     * [Section 6](https://www.rfc-editor.org/rfc/rfc4331.html#section-6):
     *
     * > Implementation note: some clients may be able to take advantage of the different precondition codes when
     * > mapping to operating system status codes, such as E_NOSPC and E_DQUOT in NFS
     *
     * The answer is the example of the RFC. The program would have to hear "Disk quota exceeded" instead of "No space
     * left on device".
     */
    @Ignore(
        "This is only a hint for clients. kdav-fuse says \"No space left on device\" for both, which is what " +
            "programs expect when they cannot write more. The difference would only be in the message that the user " +
            "sees. For that, kdav-fuse would have to read the XML of failed requests, which it needs for nothing " +
            "else.",
    )
    @Test
    fun `6 a program hears whether it is the quota or the disk`() {
        val body = "<?xml version=\"1.0\"?><error xmlns=\"DAV:\"><quota-not-exceeded/></error>"
        val head = "HTTP/1.1 507 Insufficient Storage\nContent-Length: ${body.length}\nContent-Type: text/xml"
        FakeServer.always("$head\n\n$body").use {
            assertFails(Failure.valueOf("QuotaExceeded")) { WebDavClient(it.url).createFolder("/a") }
        }
    }
}
