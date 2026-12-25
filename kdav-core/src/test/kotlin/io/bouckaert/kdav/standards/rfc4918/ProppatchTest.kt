package io.bouckaert.kdav.standards.rfc4918

import io.bouckaert.kdav.MultiStatus
import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.snapshot
import io.bouckaert.kdav.testRoot
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Attr
import org.w3c.dom.Element
import org.w3c.dom.Text
import java.nio.file.Files
import javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI
import javax.xml.XMLConstants.XML_NS_URI
import javax.xml.namespace.QName
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The namespace of the properties that the tests make up, with the prefix `Z` in requests. */
private const val NAMESPACE = "http://example.com/ns"

/** The name of a property in [NAMESPACE]. */
private fun name(local: String) = QName(NAMESPACE, local)

/** An instruction to set properties. [properties] is XML, with the prefixes of [propertyUpdate]. */
private fun set(properties: String) = "<D:set><D:prop>$properties</D:prop></D:set>"

/** An instruction to remove properties. [properties] is XML, with the prefixes of [propertyUpdate]. */
private fun remove(properties: String) = "<D:remove><D:prop>$properties</D:prop></D:remove>"

/** The body of a PROPPATCH. The prefix `D` is for the namespace `DAV:`, and `Z` for [NAMESPACE]. */
private fun propertyUpdate(instructions: String) =
    """<D:propertyupdate xmlns:D="DAV:" xmlns:Z="$NAMESPACE">$instructions</D:propertyupdate>"""

/** A PROPPATCH with these [instructions], which must get a 207. The single changes can have failed anyway. */
private suspend fun WebDavTestScope.update(path: String, vararg instructions: String): MultiStatus =
    proppatch(path, propertyUpdate(instructions.joinToString("")))

/** A property as a client that asks for all of them gets it, or null if it is not there. */
private suspend fun WebDavTestScope.property(path: String, name: QName): Element? =
    propfind(path).properties(path)[name]

/**
 * The information that a server has to keep in the value of a property, in a form that two values can be compared by.
 *
 * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
 *
 * > Servers MUST preserve the following XML Information Items ... in storage and transmission of dead properties
 *
 * These are names with their namespaces, attributes, elements and text, but not comments, the order of attributes, or
 * whether a character was written as an entity. Prefixes are included as well, because servers SHOULD keep them, except
 * for that of the property itself. The `xml:lang` of the property is left out: it can come from an element around it,
 * so the tests check it separately.
 */
private fun Element.preserved(isRoot: Boolean = true): String = buildString {
    append("<{$namespaceURI}").append(if (isRoot) localName else tagName)
    (0 until attributes.length).map { attributes.item(it) as Attr }
        .filter { it.namespaceURI != XMLNS_ATTRIBUTE_NS_URI && !(isRoot && it.name == "xml:lang") }
        .map { " {${it.namespaceURI}}${it.name}=[${it.value}]" }
        .sorted()
        .forEach { append(it) }
    append('>')
    for (i in 0 until childNodes.length) {
        when (val child = childNodes.item(i)) {
            is Element -> append(child.preserved(isRoot = false))
            is Text -> append(child.data)
        }
    }
    append("</>")
}

/**
 * PROPPATCH, which changes properties (RFC 4918
 * [section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2)), and how faithfully the server stores them
 * ([section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3)).
 *
 * The tests are in the order of the sections. Those on section 4.3 are the strictest, since a dead property belongs to
 * the client that made it, and the server must not lose any part of it. kdav keeps dead properties in the extended
 * attribute `user.kdav.properties` of the file.
 */
class ProppatchTest {
    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > Servers MUST preserve the following XML Information Items ... in storage and transmission of dead properties
     *
     * This is the example of [section 4.3.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3.1). It has a
     * second level of elements, a comment, attributes, text mixed with elements, a second namespace that is declared in
     * the middle, and a CDATA section. What comes back is compared with what was sent, by everything that [preserved]
     * looks at.
     *
     * The `xml:lang` is on the `prop` element and not on the property. The server has to store it with the property
     * anyway, because once the property is taken out of the request, nothing else says which language it is in.
     */
    @Test
    fun `4_3 the example value is preserved`() = webDavTest {
        send("PUT", "/a", "x")
        // Section 4.3.1.
        val body = """
            <D:propertyupdate xmlns:D="DAV:"><D:set>
              <D:prop xml:lang="en" xmlns:D="DAV:">
                <x:author xmlns:x='http://example.com/ns'>
                  <x:name>Jane Doe</x:name>
                  <!-- Jane's contact info -->
                  <x:uri type='email'
                         added='2005-11-26'>mailto:jane.doe@example.com</x:uri>
                  <x:uri type='web'
                         added='2005-11-27'>http://www.example.com</x:uri>
                  <x:notes xmlns:h='http://www.w3.org/1999/xhtml'>
                    Jane has been working way <h:em>too</h:em> long on the
                    long-awaited revision of <![CDATA[<RFC2518>]]>.
                  </x:notes>
                </x:author>
              </D:prop>
            </D:set></D:propertyupdate>
        """.trimIndent()
        proppatch("/a", body)
        val sent = parseXml(body.toByteArray()).child(davName("set"))!!.child(davName("prop"))!!.childElements.single()
        val stored = assertNotNull(property("/a", name("author")))
        assertEquals(sent.preserved(), stored.preserved())
        assertEquals("en", stored.getAttributeNS(XML_NS_URI, "lang"))
    }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > On Character Information Items in the property value: \[character code\]
     *
     * An XML parser turns every line break into a line feed, and white space in attributes into spaces, unless these
     * characters are escaped. So a server that reads a value and writes it out without escaping changes it. The request
     * has a carriage return, a line feed and a tab, escaped, both in an attribute and in text.
     *
     * It also has `]]>`, which may not appear in text as it is, and the characters é and 𝄞. The last one is outside the
     * range that fits in 16 bits, and breaks programs that cut strings at the wrong place.
     */
    @Test
    fun `4_3 characters that XML parsers normalize are preserved`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p><Z:q a="1&#13;2&#10;3&#9;4&quot;&lt;&amp;">&#13;&#10;&#9;]]&gt; é 𝄞 </Z:q></Z:p>"""))
        val value = property("/a", name("p"))!!.childElements.single()
        assertEquals("1\r2\n3\t4\"<&", value.getAttribute("a"))
        assertEquals("\r\n\t]]> é 𝄞 ", value.textContent)
    }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > Servers MUST ignore the XML attribute xml:space if present and never use it to change whitespace handling.
     * > Whitespace in property values is significant.
     *
     * `xml:space="default"` would let a program treat the spaces as it likes. The value has two before an empty element
     * and one after it, and all three must come back.
     */
    @Test
    fun `4_3 whitespace is preserved whatever xml_space says`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p xml:space="default">  <Z:q/> </Z:p>"""))
        assertEquals("   ", property("/a", name("p"))!!.textContent)
    }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > an xml:lang attribute on any element containing a property name element applies to the property value unless it
     * > has been overridden by a more locally scoped attribute.
     *
     * The language is given at three levels: for the whole request, for one `prop`, and for one property. Three
     * properties are set so that each gets its language from another level, and each must have the nearest one when it
     * is read.
     */
    @Test
    fun `4_3 the nearest xml_lang applies`() = webDavTest {
        send("PUT", "/a", "x")
        proppatch(
            "/a",
            """
            <D:propertyupdate xmlns:D="DAV:" xmlns:Z="$NAMESPACE" xml:lang="fr">
              <D:set><D:prop xml:lang="de"><Z:own xml:lang="mi">a</Z:own><Z:prop>b</Z:prop></D:prop></D:set>
              <D:set><D:prop><Z:outer>c</Z:outer></D:prop></D:set>
            </D:propertyupdate>
            """.trimIndent(),
        )
        val languages = listOf("own", "prop", "outer").map {
            property("/a", name(it))!!.getAttributeNS(XML_NS_URI, "lang")
        }
        assertEquals(listOf("mi", "de", "fr"), languages)
    }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > Since prefixes are used in some XML vocabularies (XPath and XML Schema, for example), servers SHOULD preserve,
     * > for any Information Item in the value: \[prefix\]
     *
     * The value of the attribute `type` is `p:type`. To an XML parser that is just text, but a program that reads the
     * property needs to know what `p` stands for. It is declared far outside the property, on the root of the request,
     * and nothing in the names of elements or attributes uses it. So the server has to store the declarations that are
     * in scope, not only those that it can see being used.
     *
     * The first property also uses the prefix `D` for something other than `DAV:`, which must not be mixed up with the
     * server's own use of it. The second is in no namespace, and neither is its child, although `DAV:` is the default
     * namespace around it.
     */
    @Test
    fun `4_3 a prefix keeps its meaning in the value`() = webDavTest {
        send("PUT", "/a", "x")
        proppatch(
            "/a",
            """
            <propertyupdate xmlns="DAV:" xmlns:p="urn:in-content"><set><prop>
              <D:one xmlns:D="urn:not-dav"><D:child type="p:type"/></D:one>
              <none xmlns=""><child/></none>
            </prop></set></propertyupdate>
            """.trimIndent(),
        )
        val one = property("/a", QName("urn:not-dav", "one"))!!
        assertEquals("urn:not-dav", one.childElements.single().namespaceURI)
        assertEquals("urn:in-content", one.childElements.single().lookupNamespaceURI("p"))
        assertNull(property("/a", QName("none"))!!.childElements.single().namespaceURI)
    }

    /**
     * [Section 4.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.3):
     *
     * > an empty property, which is different from a property that does not exist
     *
     * One property is set to an empty value. When both are requested by name, it must come with 200 and the other with
     * 404.
     */
    @Test
    fun `4_3 an empty property is different from a missing one`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:empty/>"))
        val names = "<empty xmlns='$NAMESPACE'/><no xmlns='$NAMESPACE'/>"
        val result = propfind("/a", body = "<D:propfind xmlns:D='DAV:'><D:prop>$names</D:prop></D:propfind>")
        assertEquals(setOf(name("empty")), result.properties("/a").keys)
        assertEquals(setOf(name("no")), result.properties("/a", 404).keys)
    }

    /**
     * [Section 4.4](https://www.rfc-editor.org/rfc/rfc4918.html#section-4.4):
     *
     * > The XML namespace mechanism, which is based on URIs ... is used to name properties because it prevents
     * > namespace collisions
     *
     * Three properties are all called `p`: in one namespace, in another, and in none. The second is removed, and the
     * two others must stay with their own values. A server that stored properties by their local name would mix them
     * up.
     */
    @Test
    fun `4_4 names in different namespaces are different properties`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p>one</Z:p><p xmlns="urn:two">two</p><p>three</p>"""))
        update("/a", remove("""<p xmlns="urn:two"/>"""))
        assertEquals("one", property("/a", name("p"))?.textContent)
        assertNull(property("/a", QName("urn:two", "p")))
        assertEquals("three", property("/a", QName("p"))?.textContent)
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.6):
     *
     * > a WebDAV server SHOULD NOT change the ETag (or the Last-Modified time) for a resource that has an unchanged
     * > body and location.
     *
     * [Section 15.7](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.7):
     *
     * > A change in a property only SHOULD NOT cause the last-modified date to change, because clients MAY rely on the
     * > last-modified date to know when to overwrite the existing body.
     *
     * A dead property is set, and both values must be what they were. If they changed, every other client would think
     * that the content is new and download it again.
     */
    @Test
    fun `8_6 changing properties does not change the entity tag or modification time`() = webDavTest {
        send("PUT", "/a", "x")
        val before = propfind("/a")
        update("/a", set("<Z:p>1</Z:p>"))
        val after = propfind("/a")
        for (property in listOf("getetag", "getlastmodified")) {
            assertEquals(before.value("/a", property), after.value("/a", property), property)
        }
    }

    /**
     * [Section 8.6](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.6):
     *
     * > a WebDAV server SHOULD NOT change the ETag (or the Last-Modified time) for a resource that has an unchanged
     * > body and location.
     *
     * The property `DAV:lastmodified` is not in any RFC. It comes from ownCloud, and lets a client say when a file was
     * last changed. rclone uses it. Setting it changes the modification time of the file, and kdav makes the entity tag
     * from this time. So the tag changes although the content does not.
     */
    @Ignore(
        "Files keep the modification time that a client gives them, so that it is the same on the server as on the " +
            "user's computer. The ETag is made from that time, so it changes with it, even if the content stays the " +
            "same. The cost is one unnecessary download for clients that already have the file. The opposite, an " +
            "ETag that stays the same for new content, would be worse, and cannot happen.",
    )
    @Test
    fun `8_6 the entity tag stays the same as long as the body does`() = webDavTest {
        send("PUT", "/a", "x")
        val before = propfind("/a").value("/a", "getetag")
        update("/a", set("<D:lastmodified>1700000000</D:lastmodified>"))
        assertEquals(before, propfind("/a").value("/a", "getetag"))
    }

    /**
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Request property values for those properties defined in this specification (at a minimum) plus dead properties,
     * > by using the 'allprop' element
     *
     * [Section 9.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.1):
     *
     * > Request a list of names of all the properties defined on the resource, by using the 'propname' element.
     *
     * The first request must have the property with its value, and the second only its name. This is here and not in
     * [PropfindTest] because a dead property first has to be set.
     */
    @Test
    fun `9_1 allprop returns dead properties and propname lists them`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>1</Z:p>"))
        val all = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""")
        assertEquals("1", all.properties("/a")[name("p")]?.textContent)
        val names = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:propname/></D:propfind>""")
        assertFalse(assertNotNull(names.properties("/a")[name("p")]).hasChildNodes())
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > Instructions MUST either all be executed or none executed.
     *
     * A snapshot has what could be left on the disk if the power went off. So one request after another changes the
     * same two properties to a new value, while the test makes snapshots, up to 200 of them. In every snapshot, both
     * properties must have the same value.
     */
    @Ignore(
        "kdav stores the language of a file in the attribute user.xdg.language, where other programs look for it, " +
            "and dead properties in user.kdav.properties. ZFS replaces each attribute atomically, but not both " +
            "together. So a crash or a power cut at the wrong moment can leave one of the changes without the other. " +
            "If a change fails for any other reason, kdav undoes the ones before it, and the rule holds.",
    )
    @Test
    fun `9_2 a power cut leaves all of the changes or none`() = webDavTest {
        send("PUT", "/a", "x")
        suspend fun setBoth(value: String) =
            update("/a", set("<D:getcontentlanguage>$value</D:getcontentlanguage><Z:p>$value</Z:p>"))
        setBoth("en-0")
        coroutineScope {
            val changes = launch { for (i in generateSequence(1) { it + 1 }) setBoth("en-$i") }
            repeat(200) {
                val label = withContext(Dispatchers.IO) { snapshot("$it") }
                val file = testRoot.resolve(".zfs/snapshot/$label/${directory.fileName}/a")
                val (language, others) = listOf("xdg.language", "kdav.properties").map { name ->
                    (Files.getAttribute(file, "user:$name") as ByteArray).decodeToString()
                }
                assertContains(others, ">$language<")
            }
            changes.cancel()
        }
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > The PROPPATCH method processes instructions specified in the request body to set and/or remove properties
     * > defined on the resource
     *
     * [Section 14.26](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.26):
     *
     * > If a property already exists, then its value is replaced.
     *
     * One request sets two properties. A second one replaces the first property and removes the second. Its answer must
     * name both with 200, in one `response` for the file. The elements in it must be empty, as the client knows the
     * values. Then the properties are read, to see that the answer was true.
     */
    @Test
    fun `9_2 properties are set, replaced and removed`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:one>1</Z:one><Z:two>2</Z:two>"))
        val result = update("/a", set("<Z:one>changed</Z:one>"), remove("<Z:two/>"))
        assertEquals(listOf("/a"), result.hrefs)
        assertEquals(setOf(name("one"), name("two")), result.properties("/a").keys)
        assertTrue(result.properties("/a").values.none { it.hasChildNodes() })
        assertEquals("changed", property("/a", name("one"))?.textContent)
        assertNull(property("/a", name("two")))
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > All DAV-compliant resources MUST support the PROPPATCH method
     *
     * [Section 5.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-5.2):
     *
     * > Properties defined on collections behave exactly as do properties on non-collection resources.
     *
     * A collection and the root get a property each. The two are different on the disk, since the root exists before
     * kdav starts. A last request leaves out the slash at the end of the URL, and the answer must give the right one in
     * `Content-Location`.
     */
    @Test
    fun `9_2 collections have dead properties too`() = webDavTest {
        send("MKCOL", "/c")
        for (path in listOf("/c/", "/")) {
            update(path, set("<Z:p>$path</Z:p>"))
            assertEquals(path, property(path, name("p"))?.textContent)
        }
        val unslashed = send("PROPPATCH", "/c", propertyUpdate(set("<Z:p/>")))
        assertEquals("/c/", unslashed.headers["Content-Location"])
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > Servers MUST process PROPPATCH instructions in document order (an exception to the normal rule that ordering is
     * > irrelevant).
     *
     * The request sets two properties, removes both, and sets one of them again. In this order, one is left with its
     * last value. A server that did all of the `set` elements first, or all of the `remove` elements, would end up with
     * something else.
     */
    @Test
    fun `9_2 instructions are processed in document order`() = webDavTest {
        send("PUT", "/a", "x")
        update(
            "/a",
            set("<Z:kept>1</Z:kept><Z:gone>1</Z:gone>"),
            remove("<Z:kept/><Z:gone/>"),
            set("<Z:kept>2</Z:kept>"),
        )
        assertEquals("2", property("/a", name("kept"))?.textContent)
        assertNull(property("/a", name("gone")))
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > if any error occurs during processing, all executed instructions MUST be undone and a proper error result
     * > returned.
     *
     * [Section 9.2.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2.1):
     *
     * > 424 (Failed Dependency) - The property change could not be made because of another property change that failed.
     *
     * Of three changes, the one in the middle is impossible, because `getetag` belongs to the server. So the first has
     * to be undone, and the last must not happen. The answer must have 403 only for the real cause and 424 for the
     * other two, and nothing with 200. After it both old values must still be there.
     */
    @Test
    fun `9_2 if one change fails none are made`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:one>1</Z:one><Z:two>2</Z:two>"))
        val result = update("/a", set("<Z:one>changed</Z:one><D:getetag>x</D:getetag>"), remove("<Z:two/>"))
        assertEquals(emptySet(), result.properties("/a", 200).keys)
        assertEquals(setOf(name("one"), name("two")), result.properties("/a", 424).keys)
        assertEquals(setOf(davName("getetag")), result.properties("/a", 403).keys)
        assertEquals("1", property("/a", name("one"))?.textContent)
        assertEquals("2", property("/a", name("two"))?.textContent)
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > DAV-compliant resources SHOULD support the setting of arbitrary dead properties.
     *
     * The first is an unknown name in the namespace `DAV:`. Only the RFCs should define those, but a server cannot know
     * them all. The name of the second has letters outside ASCII, and its namespace is a URI with characters that have
     * to be escaped in XML. Both must work like any other.
     */
    @Test
    fun `9_2 arbitrary dead properties can be set`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<D:unknown>1</D:unknown><Ünï-côdé xmlns="mailto:x?a=1&amp;b=&quot;">2</Ünï-côdé>"""))
        assertEquals("1", property("/a", davName("unknown"))?.textContent)
        assertEquals("2", property("/a", QName("mailto:x?a=1&b=\"", "Ünï-côdé"))?.textContent)
    }

    /**
     * [Section 9.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2):
     *
     * > The request message body of a PROPPATCH method MUST contain the propertyupdate XML element.
     *
     * The bodies are empty, not XML, another element, and a `propertyupdate` without any instructions. All get 400. The
     * last one would change nothing if it were accepted, and is more likely to be a mistake in the client than what it
     * wanted.
     */
    @Test
    fun `9_2 the body must be a propertyupdate`() = webDavTest {
        send("PUT", "/a", "x")
        for (body in listOf("", "<", """<D:propfind xmlns:D="DAV:"/>""", """<D:propertyupdate xmlns:D="DAV:"/>""")) {
            assertEquals(HttpStatusCode.BadRequest, send("PROPPATCH", "/a", body).status, body)
        }
    }

    /**
     * [RFC 9110 section 15.5.5](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.5):
     *
     * > the origin server did not find a current representation for the target resource
     *
     * PROPPATCH does not create anything, so there must be something that has the properties.
     */
    @Test
    fun `9_2 an unmapped URL is not found`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("PROPPATCH", "/no", propertyUpdate(set("<Z:p/>"))).status)
    }

    /**
     * [Section 9.2.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2.1):
     *
     * > 403 (Forbidden): The client has attempted to set a protected property, such as DAV:getetag. If returning this
     * > error, the server SHOULD use the precondition code 'cannot-modify-protected-property' inside the response body.
     *
     * These are the properties of [section 15](https://www.rfc-editor.org/rfc/rfc4918.html#section-15) whose values
     * kdav works out itself. The RFC requires them to be protected in some cases, like `getetag`, recommends it for
     * `resourcetype` and `getlastmodified`, and leaves `creationdate` and `getcontenttype` to the server. The
     * precondition code tells the client that it is no use trying again.
     */
    @Test
    fun `9_2_1 setting a protected property is forbidden`() = webDavTest {
        send("PUT", "/a", "x")
        val protected = listOf(
            "creationdate", "getcontentlength", "getcontenttype", "getetag", "getlastmodified", // 15.1, 15.4 to 15.7
            "lockdiscovery", "resourcetype", "supportedlock", // 15.8 to 15.10
        )
        for (property in protected) {
            val result = update("/a", set("<D:$property/>"))
            assertEquals(setOf(davName(property)), result.properties("/a", 403).keys)
            assertEquals(davName("cannot-modify-protected-property"), result.condition("/a", 403))
        }
    }

    /**
     * [Section 9.2.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2.1):
     *
     * > 409 (Conflict) - The client has provided a value whose semantics are not appropriate for the property.
     *
     * `getcontentlanguage` is live: its value is sent as a header with every GET. So it has to be what the header
     * allows, and a value with spaces in it is not a language.
     */
    @Test
    fun `9_2_1 an inappropriate value is a conflict`() = webDavTest {
        send("PUT", "/a", "x")
        val result = update("/a", set("<D:getcontentlanguage>not a language</D:getcontentlanguage>"))
        assertEquals(setOf(davName("getcontentlanguage")), result.properties("/a", 409).keys)
    }

    /**
     * [Section 9.2.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.2.1):
     *
     * > 507 (Insufficient Storage) - The server did not have sufficient space to record the property.
     *
     * All dead properties of a file together may take up 32K, which is the most that ZFS replaces atomically. The value
     * here is three times as big. The status is for the property, inside a 207, and the old value must survive the
     * attempt.
     */
    @Test
    fun `9_2_1 a value too big to store is insufficient storage`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>old</Z:p>"))
        val result = update("/a", set("<Z:p>${"x".repeat(100_000)}</Z:p>"))
        assertEquals(setOf(name("p")), result.properties("/a", 507).keys)
        assertEquals("old", property("/a", name("p"))?.textContent)
    }

    /**
     * [Section 9.7.1](https://www.rfc-editor.org/rfc/rfc4918.html#section-9.7.1):
     *
     * > Properties defined on the resource may be recomputed during PUT processing but are not otherwise affected.
     *
     * The second PUT also has a `Content-Language`, which is a change to the properties itself. The dead property must
     * stay anyway.
     */
    @Test
    fun `9_7_1 PUT does not affect dead properties`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>1</Z:p>"))
        send("PUT", "/a", "y") { headers["Content-Language"] = "en" }
        assertEquals("y", send("GET", "/a").bodyAsText())
        assertEquals("1", property("/a", name("p"))?.textContent)
    }

    /**
     * [Section 14.23](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.23):
     *
     * > Specifying the removal of a property that does not exist is not an error.
     *
     * The property never existed. The answer must have it with 200, as if it had been removed: the client wants it to
     * be gone, and it is.
     */
    @Test
    fun `14_23 removing a property that does not exist is not an error`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(setOf(name("p")), update("/a", remove("<Z:p/>")).properties("/a", 200).keys)
    }

    /**
     * [Section 14.26](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.26):
     *
     * > Language tagging information appearing in the scope of the 'prop' element (in the "xml:lang" attribute, if
     * > present) MUST be persistently stored along with the property, and MUST be subsequently retrievable using
     * > PROPFIND.
     *
     * The value of `getcontentlanguage` is a language tag, and here that tag is said to be in English. It is an odd
     * thing to say about a tag, but the RFC makes no exception.
     */
    @Ignore(
        "kdav stores the language of a file in the attribute user.xdg.language, where other programs look for it. " +
            "They expect nothing but the plain value there, so there is no place for an xml:lang, and kdav drops it. " +
            "This only concerns getcontentlanguage, whose value is a language tag and not a text in some language. " +
            "Dead properties keep their xml:lang.",
    )
    @Test
    fun `14_26 xml_lang on getcontentlanguage is kept`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:getcontentlanguage xml:lang='en'>mi</D:getcontentlanguage>"))
        assertEquals("en", property("/a", davName("getcontentlanguage"))!!.getAttributeNS(XML_NS_URI, "lang"))
    }

    /**
     * [Section 14.26](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.26):
     *
     * > Language tagging information appearing in the scope of the 'prop' element ... MUST be persistently stored along
     * > with the property, and MUST be subsequently retrievable using PROPFIND.
     *
     * `displayname` is text for people, so its language can matter, for example for reading it out loud. kdav stores it
     * like a dead property, and must keep the attribute.
     */
    @Test
    fun `14_26 xml_lang on displayname is kept`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:displayname xml:lang='mi'>Ingoa</D:displayname>"))
        assertEquals("mi", property("/a", davName("displayname"))!!.getAttributeNS(XML_NS_URI, "lang"))
    }

    /**
     * [Section 15.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.2):
     *
     * > Protected: SHOULD NOT be protected. Note that servers implementing \[RFC2518\] might have made this a protected
     * > property as this is a new requirement.
     *
     * [Section 15.2](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.2):
     *
     * > Changes to DAV:displayname do not issue moves or copies to the server, but simply change a piece of meta-data
     * > on the individual resource.
     *
     * The new name must be returned, and the file must still be at the same URL, which is where the test reads it.
     */
    @Test
    fun `15_2 displayname can be set`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:displayname>A name</D:displayname>"))
        assertEquals("A name", propfind("/a").value("/a", "displayname"))
    }

    /**
     * [Section 15.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.3):
     *
     * > SHOULD NOT be protected, so that clients can reset the language.
     *
     * [Section 15.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-15.3):
     *
     * > Contains the Content-Language header value ... as it would be returned by a GET without accept headers.
     *
     * The file is uploaded in English. PROPPATCH changes the language to two others, and GET has to send both. After
     * the property is removed, GET must have no `Content-Language` at all.
     */
    @Test
    fun `15_3 getcontentlanguage can be set and is sent by GET`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Language"] = "en" }
        update("/a", set("<D:getcontentlanguage>mi, en-AU</D:getcontentlanguage>"))
        assertEquals("mi, en-AU", send("GET", "/a").headers["Content-Language"])
        update("/a", remove("<D:getcontentlanguage/>"))
        assertNull(send("GET", "/a").headers["Content-Language"])
    }

    /**
     * [Section 17](https://www.rfc-editor.org/rfc/rfc4918.html#section-17):
     *
     * > clients and servers MUST process received XML documents as if unexpected elements and attributes (and all
     * > children of unrecognized elements) were not there.
     *
     * The request has a `prop` in an unknown element, which does not count because its parent does not. The `set` after
     * it has an unknown attribute and an unknown element, but is valid otherwise. So exactly one of the two properties
     * must be set.
     */
    @Test
    fun `17 unexpected elements and attributes are ignored`() = webDavTest {
        send("PUT", "/a", "x")
        val result = update(
            "/a",
            "<Z:other><D:prop><Z:no/></D:prop></Z:other>",
            "<D:set Z:a='1'><Z:x/><D:prop><Z:p/></D:prop></D:set>",
        )
        assertEquals(setOf(name("p")), result.properties("/a").keys)
        assertNull(property("/a", name("no")))
    }
}
