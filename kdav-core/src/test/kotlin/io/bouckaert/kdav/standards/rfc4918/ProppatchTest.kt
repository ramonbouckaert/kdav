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

private const val NAMESPACE = "http://example.com/ns"

private fun name(local: String) = QName(NAMESPACE, local)

private fun set(properties: String) = "<D:set><D:prop>$properties</D:prop></D:set>"

private fun remove(properties: String) = "<D:remove><D:prop>$properties</D:prop></D:remove>"

private fun propertyUpdate(instructions: String) =
    """<D:propertyupdate xmlns:D="DAV:" xmlns:Z="$NAMESPACE">$instructions</D:propertyupdate>"""

private suspend fun WebDavTestScope.update(path: String, vararg instructions: String): MultiStatus =
    proppatch(path, propertyUpdate(instructions.joinToString("")))

private suspend fun WebDavTestScope.property(path: String, name: QName): Element? =
    propfind(path).properties(path)[name]

/** The information RFC 4918 section 4.3 says must or should be preserved, apart from `xml:lang` on the root. */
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

class ProppatchTest {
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

    @Test
    fun `4_3 characters that XML parsers normalize are preserved`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p><Z:q a="1&#13;2&#10;3&#9;4&quot;&lt;&amp;">&#13;&#10;&#9;]]&gt; é 𝄞 </Z:q></Z:p>"""))
        val value = property("/a", name("p"))!!.childElements.single()
        assertEquals("1\r2\n3\t4\"<&", value.getAttribute("a"))
        assertEquals("\r\n\t]]> é 𝄞 ", value.textContent)
    }

    @Test
    fun `4_3 whitespace is preserved whatever xml_space says`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p xml:space="default">  <Z:q/> </Z:p>"""))
        assertEquals("   ", property("/a", name("p"))!!.textContent)
    }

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

    @Test
    fun `4_3 an empty property is different from a missing one`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:empty/>"))
        val names = "<empty xmlns='$NAMESPACE'/><no xmlns='$NAMESPACE'/>"
        val result = propfind("/a", body = "<D:propfind xmlns:D='DAV:'><D:prop>$names</D:prop></D:propfind>")
        assertEquals(setOf(name("empty")), result.properties("/a").keys)
        assertEquals(setOf(name("no")), result.properties("/a", 404).keys)
    }

    @Test
    fun `4_4 names in different namespaces are different properties`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<Z:p>one</Z:p><p xmlns="urn:two">two</p><p>three</p>"""))
        update("/a", remove("""<p xmlns="urn:two"/>"""))
        assertEquals("one", property("/a", name("p"))?.textContent)
        assertNull(property("/a", QName("urn:two", "p")))
        assertEquals("three", property("/a", QName("p"))?.textContent)
    }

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

    @Ignore("D-4918-4: a file gets the modification time that the client gives it")
    @Test
    fun `8_6 the entity tag stays the same as long as the body does`() = webDavTest {
        send("PUT", "/a", "x")
        val before = propfind("/a").value("/a", "getetag")
        update("/a", set("<D:lastmodified>1700000000</D:lastmodified>"))
        assertEquals(before, propfind("/a").value("/a", "getetag"))
    }

    @Test
    fun `9_1 allprop returns dead properties and propname lists them`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>1</Z:p>"))
        val all = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:allprop/></D:propfind>""")
        assertEquals("1", all.properties("/a")[name("p")]?.textContent)
        val names = propfind("/a", body = """<D:propfind xmlns:D="DAV:"><D:propname/></D:propfind>""")
        assertFalse(assertNotNull(names.properties("/a")[name("p")]).hasChildNodes())
    }

    /** A snapshot has what could be left on the disk if the power went off. */
    @Ignore("D-4918-1: the language has an attribute of its own, so a power cut can separate it from the others")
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

    @Test
    fun `9_2 arbitrary dead properties can be set`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("""<D:unknown>1</D:unknown><Ünï-côdé xmlns="mailto:x?a=1&amp;b=&quot;">2</Ünï-côdé>"""))
        assertEquals("1", property("/a", davName("unknown"))?.textContent)
        assertEquals("2", property("/a", QName("mailto:x?a=1&b=\"", "Ünï-côdé"))?.textContent)
    }

    @Test
    fun `9_2 the body must be a propertyupdate`() = webDavTest {
        send("PUT", "/a", "x")
        for (body in listOf("", "<", """<D:propfind xmlns:D="DAV:"/>""", """<D:propertyupdate xmlns:D="DAV:"/>""")) {
            assertEquals(HttpStatusCode.BadRequest, send("PROPPATCH", "/a", body).status, body)
        }
    }

    @Test
    fun `9_2 an unmapped URL is not found`() = webDavTest {
        assertEquals(HttpStatusCode.NotFound, send("PROPPATCH", "/no", propertyUpdate(set("<Z:p/>"))).status)
    }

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

    @Test
    fun `9_2_1 an inappropriate value is a conflict`() = webDavTest {
        send("PUT", "/a", "x")
        val result = update("/a", set("<D:getcontentlanguage>not a language</D:getcontentlanguage>"))
        assertEquals(setOf(davName("getcontentlanguage")), result.properties("/a", 409).keys)
    }

    @Test
    fun `9_2_1 a value too big to store is insufficient storage`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>old</Z:p>"))
        val result = update("/a", set("<Z:p>${"x".repeat(100_000)}</Z:p>"))
        assertEquals(setOf(name("p")), result.properties("/a", 507).keys)
        assertEquals("old", property("/a", name("p"))?.textContent)
    }

    @Test
    fun `9_7_1 PUT does not affect dead properties`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<Z:p>1</Z:p>"))
        send("PUT", "/a", "y") { headers["Content-Language"] = "en" }
        assertEquals("y", send("GET", "/a").bodyAsText())
        assertEquals("1", property("/a", name("p"))?.textContent)
    }

    @Test
    fun `14_23 removing a property that does not exist is not an error`() = webDavTest {
        send("PUT", "/a", "x")
        assertEquals(setOf(name("p")), update("/a", remove("<Z:p/>")).properties("/a", 200).keys)
    }

    @Ignore("D-4918-2: the language is stored as plain text, which has nowhere to keep xml:lang")
    @Test
    fun `14_26 xml_lang on getcontentlanguage is kept`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:getcontentlanguage xml:lang='en'>mi</D:getcontentlanguage>"))
        assertEquals("en", property("/a", davName("getcontentlanguage"))!!.getAttributeNS(XML_NS_URI, "lang"))
    }

    @Test
    fun `14_26 xml_lang on displayname is kept`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:displayname xml:lang='mi'>Ingoa</D:displayname>"))
        assertEquals("mi", property("/a", davName("displayname"))!!.getAttributeNS(XML_NS_URI, "lang"))
    }

    @Test
    fun `15_2 displayname can be set`() = webDavTest {
        send("PUT", "/a", "x")
        update("/a", set("<D:displayname>A name</D:displayname>"))
        assertEquals("A name", propfind("/a").value("/a", "displayname"))
    }

    @Test
    fun `15_3 getcontentlanguage can be set and is sent by GET`() = webDavTest {
        send("PUT", "/a", "x") { headers["Content-Language"] = "en" }
        update("/a", set("<D:getcontentlanguage>mi, en-AU</D:getcontentlanguage>"))
        assertEquals("mi, en-AU", send("GET", "/a").headers["Content-Language"])
        update("/a", remove("<D:getcontentlanguage/>"))
        assertNull(send("GET", "/a").headers["Content-Language"])
    }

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
