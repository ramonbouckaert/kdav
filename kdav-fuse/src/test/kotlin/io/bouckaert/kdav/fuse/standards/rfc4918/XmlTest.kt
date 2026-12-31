package io.bouckaert.kdav.fuse.standards.rfc4918

import io.bouckaert.kdav.fuse.FakeServer
import io.bouckaert.kdav.fuse.assertFails
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.Failure
import org.w3c.dom.Element
import java.time.Instant
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The XML that is sent and that is understood, whatever it is about (RFC 4918 sections 4.3, 8.2, 17 and 20.6). */
class XmlTest {
    private fun find(answer: String) = FakeServer.always(FakeServer.xml(answer)).use { WebDavClient(it.url).find("/a") }

    /** An answer about `/a` whose parts have these things [inside] them, by the name of the part. */
    private fun answer(inside: Map<String, String>): String {
        fun element(name: String, content: String) = "<$name>${inside[name].orEmpty()}$content</$name>"
        val prop = element("prop", element("getcontentlength", "5") + element("resourcetype", ""))
        val propstat = element("propstat", prop + element("status", "HTTP/1.1 200 OK"))
        val responses = inside["multistatus"].orEmpty() + element("response", "<href>/a</href>$propstat")
        return "<multistatus xmlns=\"DAV:\">$responses</multistatus>"
    }

    /** Every request of the client that has XML in it. */
    private fun requestBodies(isVanilla: Boolean = false): List<Element> = FakeServer.agreeing().use { server ->
        val client = WebDavClient(server.url, isVanilla = isVanilla)
        client.find("/a")
        client.list("/") { _, _ -> }
        client.quota()
        if (!isVanilla) {
            client.setModified("/a", Instant.EPOCH)
            client.setExecutable("/a", true)
        }
        client.createLink("/a", "../a&b<c>\"d\"")
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        server.requests.map { factory.newDocumentBuilder().parse(it.body.byteInputStream()).documentElement }
    }

    /** This and all elements in it. */
    private fun Element.all(): List<Element> =
        listOf(this) + (0..<childNodes.length).mapNotNull { childNodes.item(it) as? Element }.flatMap { it.all() }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3) about the value of a property, and
     * [section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17) about all XML:
     *
     * > Clients will not break when they encounter extensions because they will still have the data specified in the
     * > original schema and MUST ignore elements they do not understand.
     *
     * > For XML processing, this means that clients and servers MUST process received XML documents as if unexpected
     * > elements and attributes (and all children of unrecognized elements) were not there. An unexpected element or
     * > attribute includes one that may be used in another context but is not expected here.
     *
     * The same answer is sent with something unexpected in each of its elements: one element that is unknown, and one
     * that belongs elsewhere. Both contain what would change the meaning if it counted: another URL, a failure, and
     * another size.
     */
    @Test
    fun `4_3 and 17 unexpected elements are as if they were not there`() {
        val misleading = "<href>/b</href><status>HTTP/1.1 404 Not Found</status><collection/>" +
            "<propstat><prop><getcontentlength>7</getcontentlength></prop><status>HTTP/1.1 200 OK</status></propstat>"
        val unknown = "<x:new xmlns:x=\"urn:x\" a=\"b\">$misleading</x:new>"
        val elsewhere = "<lockdiscovery a=\"b\">$misleading</lockdiscovery>"
        val expected = find(answer(emptyMap()))
        assertEquals(5, expected.size)
        for (part in listOf(
            "multistatus", "response", "propstat", "prop", "getcontentlength", "resourcetype", "status",
        )) {
            for (unexpected in listOf(unknown, elsewhere)) {
                assertEquals(expected, find(answer(mapOf(part to unexpected))), "$unexpected in $part")
            }
        }
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > All XML used in either requests or responses MUST be, at minimum, well formed and use namespaces correctly.
     *
     * Every request with XML is read with another parser, which must find no fault. The two elements that are not of
     * WebDAV itself are the property for executable files, which comes from Apache, and nothing else. The link has all
     * characters in it that XML would not take as they are.
     */
    @Test
    fun `8_2 requests are well formed`() {
        val bodies = requestBodies()
        assertEquals(
            listOf("propfind", "propfind", "propfind", "propertyupdate", "propertyupdate", "mkredirectref"),
            bodies.map { it.localName },
        )
        val others = bodies.flatMap { it.all() }.filter { it.namespaceURI != "DAV:" }
        assertEquals(setOf("http://apache.org/dav/props/"), others.map { it.namespaceURI }.toSet())
        assertEquals(setOf("executable"), others.map { it.localName }.toSet())
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > All DAV-compliant clients and resources MUST use XML parsers that are compliant with \[REC-XML\] and
     * > \[REC-XML-NAMES\].
     *
     * So a name means something only with its namespace, and never because of its prefix. The server uses `x` for
     * WebDAV here, and `D`, which most servers use for that, for something else. The answer is also sent in UTF-16,
     * which every parser has to know.
     */
    @Test
    fun `8_2 names count only with their namespace`() {
        val answer = """<?xml version="1.0" encoding="UTF-16"?>
            <x:multistatus xmlns:x="DAV:" xmlns:D="urn:D"><x:response><x:href>/a</x:href><x:propstat><x:prop>
            <x:getcontentlength>5</x:getcontentlength><D:getcontentlength>7</D:getcontentlength>
            <D:getetag>"d"</D:getetag><executable>T</executable></x:prop>
            <x:status>HTTP/1.1 200 OK</x:status><D:status>HTTP/1.1 404 Not Found</D:status></x:propstat>
            </x:response></x:multistatus>"""
        val body = answer.toByteArray(Charsets.UTF_16)
        val head = "HTTP/1.1 207 Multi-Status\nContent-Type: application/xml\nContent-Length: ${body.size}\n\n"
        FakeServer { _, output ->
            output.write(FakeServer.text(head) + body)
            true
        }.use {
            val attributes = WebDavClient(it.url).find("/a")
            assertEquals(5, attributes.size)
            assertNull(attributes.etag)
            assertFalse(attributes.isExecutable)
        }
        assertFails(Failure.InputOutput) { find("<multistatus>${FakeServer.resource("/a")}</multistatus>") }
    }

    /**
     * [Section 8.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.2):
     *
     * > If a client receives XML that is not well-formed in a response, then the client MUST NOT assume anything about
     * > the outcome of the executed method and SHOULD treat the server as malfunctioning.
     *
     * Each of these answers says that everything has worked, before or after something that is not XML. All of them
     * have to be an error, for a request that only looks as for one that changes something.
     */
    @Test
    fun `8_2 an answer that is not well formed says nothing`() {
        val success = "<response><href>/a</href><status>HTTP/1.1 200 OK</status></response>"
        for (rest in listOf(
            success, "$success</multistatus><", "$success<x:a/></multistatus>", "&$success</multistatus>",
            "$success<x a=b/></multistatus>",
        )) {
            FakeServer.always(FakeServer.xml("<multistatus xmlns=\"DAV:\">$rest")).use {
                val client = WebDavClient(it.url)
                assertFails(Failure.InputOutput) { client.find("/a") }
                assertFails(Failure.InputOutput) { client.list("/a") { _, _ -> } }
                assertFails(Failure.InputOutput) { client.delete("/a") }
            }
        }
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > an XML element in the "DAV:" namespace SHOULD NOT be used in the request or response body unless that XML
     * > element is explicitly defined in an IETF RFC reviewed by a WebDAV working group.
     *
     * All names that the client uses in that namespace have to be ones of RFC 4918, 4331 and 4437.
     */
    @Ignore(
        "There is no property in any RFC by which a client can say when a file was modified: DAV:getlastmodified is " +
            "protected. Programs like cp -p and rsync need that. kdav-fuse uses DAV:lastmodified, as clients of " +
            "ownCloud and Nextcloud do, and rclone. kdav also takes Microsoft's Win32LastModifiedTime, which has a " +
            "namespace of its own, but it has to keep that one as a dead property too, so it would write to each " +
            "file twice. Every other element that is sent is one of an RFC. With --vanilla, they all are.",
    )
    @Test
    fun `17 only elements of an RFC are in the namespace of WebDAV`() {
        val used = requestBodies().flatMap { it.all() }.filter { it.namespaceURI == "DAV:" }
        assertEquals(emptySet(), used.map { it.localName }.toSet() - ELEMENTS)
    }

    /** The same, but with `--vanilla`, and then there are no other namespaces either. */
    @Test
    fun `17 a vanilla client uses only elements of an RFC`() {
        val used = requestBodies(isVanilla = true).flatMap { it.all() }
        assertEquals(setOf("DAV:"), used.map { it.namespaceURI }.toSet())
        assertEquals(emptySet(), used.map { it.localName }.toSet() - ELEMENTS)
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > Processing instructions in XML SHOULD be ignored by recipients.
     *
     * They are everywhere here, even in the middle of a number, together with comments.
     */
    @Test
    fun `17 processing instructions are ignored`() {
        val parts = listOf("multistatus", "response", "prop", "status")
        val answer = answer(parts.associateWith { NOTHING }).replace(">5<", ">1${NOTHING}2<")
        assertEquals(12, find("<?xml version=\"1.0\"?>$NOTHING$answer$NOTHING").size)
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > A recipient of a WebDAV message with an XML body MUST NOT validate the XML document according to any hard-coded
     * > or dynamically-declared DTD.
     *
     * This answer says itself that a `multistatus` has to be empty, but it is not.
     */
    @Test
    fun `17 nothing is checked against a DTD`() = assertEquals(
        5, find("<!DOCTYPE multistatus [<!ELEMENT multistatus EMPTY>]>${answer(emptyMap())}").size,
    )

    /**
     * [Section 20.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-20.6):
     *
     * > XML supports a facility known as "external entities", defined in Section 4.2.2 of \[REC-XML\], which instructs
     * > an XML processor to retrieve and include additional XML. ... Therefore, implementers must be aware that
     * > external XML entities should be treated as untrustworthy.
     *
     * A server could make this computer ask others for something, or send what is in its files. The entities here lead
     * to a second server, which must not get any request. The answer is an error, because its text is not complete.
     */
    @Test
    fun `20_6 external entities are not loaded`() = FakeServer.agreeing().use { other ->
        val entity = "<!DOCTYPE a SYSTEM \"${other.url}/dtd\" [<!ENTITY x SYSTEM \"${other.url}/x\">]>"
        assertFails(Failure.InputOutput) { find(entity + answer(emptyMap()).replace(">5<", ">&x;<")) }
        assertEquals(emptyList(), other.requests)
    }

    private companion object {
        const val NOTHING = "<?a b?><!-- c -->"

        /** Of RFC 4918, 4331 and 4437. */
        val ELEMENTS = setOf(
            "propfind", "prop", "propertyupdate", "set", "resourcetype", "getcontentlength", "getlastmodified",
            "getetag", "quota-available-bytes", "quota-used-bytes", "mkredirectref", "reftarget", "href",
        )
    }
}
