package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.webDavTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The `DAV` header in the answer to OPTIONS (RFC 4918
 * [section 10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.1) and
 * [section 18](https://www.rfc-editor.org/rfc/rfc4918.html#section-18)), which is how a client finds out that it is
 * talking to a WebDAV server, and what that server can do.
 *
 * Other RFCs add tokens of their own to the same header. Those are tested in the packages of these RFCs.
 */
class OptionsTest {
    /**
     * [Section 10.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-10.1):
     *
     * > All DAV-compliant resources MUST return the DAV header with compliance-class "1" on all OPTIONS responses.
     *
     * [Section 18.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-18.2):
     *
     * > Class 2 compliant resources MUST return, at minimum, the values "1" and "2" in the DAV header on all responses
     * > to the OPTIONS method.
     *
     * [Section 18.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-18.3):
     *
     * > Advertising class 3 support in addition to class 1 and 2 means that the server supports all the requirements in
     * > this specification.
     *
     * Class 1 is the base, class 2 adds locks, and class 3 says that the server follows RFC 4918 and not only RFC 2518,
     * which came before it. kdav has all three. Windows and macOS connect without permission to write if class 2 is
     * missing.
     *
     * The header has to be there for the root collection, for a file, and for a URL where nothing exists yet. A client
     * asks about the last kind before it creates something there.
     */
    @Test
    fun `10_1 and 18 the DAV header is on every OPTIONS response`() = webDavTest {
        send("PUT", "/a", "x")
        for (path in listOf("/", "/a", "/unmapped")) {
            val classes = send("OPTIONS", path).headers["DAV"]!!.split(", ")
            assertTrue(classes.containsAll(listOf("1", "2", "3")), "$path $classes")
        }
    }
}
