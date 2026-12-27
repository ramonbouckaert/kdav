package io.bouckaert.kdav.standards.rfc7240

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Asks for one property that everything has, and for one that nothing has. */
private const val PROPFIND = "<propfind xmlns='DAV:'><prop><resourcetype/><foobar xmlns='urn:x'/></prop></propfind>"

/**
 * How the `Prefer` header is read (RFC 7240). What the preferences mean for WebDAV is in RFC 8144, and tested there.
 *
 * Most of these tests use `return=minimal` with PROPFIND: then a property that is not there is left out of the answer.
 * The other one that kdav knows there is `depth-noroot`, which leaves out the folder itself.
 */
class PreferTest {
    /** A PROPFIND of the root, with a `Prefer` header for each of these [values]. */
    private suspend fun WebDavTestScope.list(vararg values: String): HttpResponse = send("PROPFIND", "/", PROPFIND) {
        headers["Depth"] = "1"
        for (value in values) headers.append("Prefer", value)
    }

    /** The preferences that the server says it has followed. */
    private val HttpResponse.applied: String? get() = headers["Preference-Applied"]

    /** Whether the answer has nothing about the property that is missing. */
    private suspend fun HttpResponse.isMinimal(): Boolean = "foobar" !in bodyAsText()

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > preference = token \[ BWS "=" BWS word \] \*( OWS ";" \[ OWS parameter \] )
     *
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > For both preference token names and parameter names, comparison is case insensitive while values are case
     * > sensitive regardless of whether token or quoted-string values are used.
     *
     * The first values mean `return=minimal`: in capitals, quoted, with spaces, with parameters, one of which has a
     * comma in it, and among others that kdav does not know. The second group does not mean it. The value has another
     * case, or is missing; or the text is inside a quoted string, once with a quotation mark that does not end it.
     */
    @Test
    fun `2 how a preference is written`() = webDavTest {
        val minimal = listOf(
            "return=minimal", "RETURN=minimal", "return = \"minimal\"", "return=minimal; foo=\"some, parameter\";;bar",
            "x, y=1;z, , return=minimal", "x=\"\\\"\", return=minimal",
        )
        for (value in minimal) {
            val response = list(value)
            assertEquals("return=minimal", response.applied, value)
            assertEquals(true, response.isMinimal(), value)
        }
        for (value in listOf("return=Minimal", "return", "x=\"a, return=minimal\"", "x=\"a\\\", return=minimal\"")) {
            val response = list(value)
            assertNull(response.applied, value)
            assertEquals(false, response.isMinimal(), value)
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > A server that does not recognize or is unable to comply with particular preference tokens in the Prefer header
     * > field of a request MUST ignore those tokens and continue processing instead of signaling an error.
     *
     * The first two are other preferences from the RFC. `return=representation` does nothing for PROPFIND. The last two
     * are no preferences at all. A client only says what it would like, so none of this may be an error.
     */
    @Test
    fun `2 what the server does not know is ignored`() = webDavTest {
        for (value in listOf("respond-async, wait=100", "handling=strict", "return=representation", "=;,\"", "")) {
            val response = list(value)
            assertEquals(207, response.status.value, value)
            assertNull(response.applied, value)
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > Empty or zero-length values on both the preference token and within parameters are equivalent to no value being
     * > specified at all.
     */
    @Test
    fun `2 an empty value is like none`() = webDavTest {
        for (value in listOf("depth-noroot", "depth-noroot=\"\"", "Depth-Noroot=; x=\"\"")) {
            assertEquals("depth-noroot", list(value).applied, value)
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > If multiple Prefer header fields are used, it is equivalent to a single Prefer header field with the
     * > comma-separated concatenation of all of the tokens.
     *
     * Both preferences must be followed, in one header and in two. The folder is empty, so nothing is left to say.
     */
    @Test
    fun `2 preferences can be in several headers`() = webDavTest {
        for (values in listOf(arrayOf("return=minimal, depth-noroot"), arrayOf("return=minimal", "depth-noroot"))) {
            val response = list(*values)
            assertEquals("return=minimal, depth-noroot", response.applied)
            assertEquals(emptyList(), multiStatus(response).hrefs)
        }
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > If any preference is specified more than once, only the first instance is to be considered. All subsequent
     * > occurrences SHOULD be ignored without signaling an error
     *
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc7240.html#section-4.2) says about the two values of `return`:
     *
     * > a request containing both preferences can be treated as though neither were specified.
     *
     * That is only allowed, so for them too the first counts. The file has to be in the answer to PUT only if the
     * client has asked for that first.
     */
    @Test
    fun `2 and 4_2 the first of several counts`() = webDavTest {
        suspend fun put(value: String) = send("PUT", "/a", "x") { headers["Prefer"] = value }.bodyAsText()
        assertEquals("x", put("return=representation, return=minimal"))
        assertEquals("", put("return=minimal, return=representation"))
        assertEquals("return=minimal", list("return=minimal, return=representation").applied)
        assertNull(list("return=representation, return=minimal").applied)
    }

    /**
     * [Section 2](https://www.rfc-editor.org/rfc/rfc7240.html#section-2):
     *
     * > If a server supports the optional application of a preference that might result in a variance to a cache's
     * > handling of a response entity, a Vary header field MUST be included in the response listing the Prefer header
     * > field regardless of whether the client actually used Prefer in the request.
     *
     * Without it, a cache could give the short answer to a client that wants the full one.
     */
    @Test
    fun `2 the answer varies by Prefer whether or not it is used`() = webDavTest {
        for (values in listOf(emptyArray(), arrayOf("return=minimal"))) {
            assertEquals("Prefer", list(*values).headers["Vary"])
        }
    }

    /**
     * [Section 4.2](https://www.rfc-editor.org/rfc/rfc7240.html#section-4.2):
     *
     * > When honoring the "return=representation" preference, the returned representation might not be a representation
     * > of the effective request URI when the request is affecting another resource. In such cases, the
     * > Content-Location header can be used to identify the URI of the returned representation.
     *
     * A COPY returns the new file, which is at the destination. The client could otherwise take it for the old one.
     */
    @Test
    fun `4_2 the answer says which file is in it`() = webDavTest {
        send("PUT", "/a", "x")
        val response = transfer("COPY", "/a", "/b", "Prefer" to "return=representation")
        assertEquals("x", response.bodyAsText())
        assertEquals("/b", response.headers["Content-Location"])
    }
}
