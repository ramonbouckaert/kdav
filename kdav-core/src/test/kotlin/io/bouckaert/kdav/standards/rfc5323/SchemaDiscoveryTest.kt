package io.bouckaert.kdav.standards.rfc5323

import io.bouckaert.kdav.WebDavTestScope
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.compare
import io.bouckaert.kdav.davName
import io.bouckaert.kdav.parseXml
import io.bouckaert.kdav.qName
import io.bouckaert.kdav.requestSearch
import io.bouckaert.kdav.scope
import io.bouckaert.kdav.searchBody
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsBytes
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Finding out what a query can have in it (RFC 5323 [section 4](https://www.rfc-editor.org/rfc/rfc5323.html#section-4)
 * and [section 5.19](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.19)).
 *
 * A client sends SEARCH with the element `query-schema-discovery`, and gets a list of properties and operators. This is
 * optional. A search form could use it to offer only what the server can do.
 */
class SchemaDiscoveryTest {
    /** A request for the schema of these [scopes]. */
    private fun body(vararg scopes: String) = "<query-schema-discovery xmlns='DAV:'><basicsearch>" +
        "<from>${scopes.joinToString("") { scope(it) }}</from></basicsearch></query-schema-discovery>"

    /** The names of the elements in this one. */
    private val Element.names: List<String> get() = childElements.map { it.localName }

    /** The child with this [name], which must exist. */
    private fun Element.the(name: String): Element = assertNotNull(child(davName(name)), name)

    /** What the response has for each scope. */
    private suspend fun WebDavTestScope.discover(vararg scopes: String): List<Element> {
        val response = requestSearch(body(*scopes))
        assertEquals(207, response.status.value)
        return parseXml(response.bodyAsBytes()).also { assertEquals(davName("multistatus"), it.qName) }.childElements
    }

    /**
     * [Section 4.1](https://www.rfc-editor.org/rfc/rfc5323.html#section-4.1):
     *
     * > The response body takes the form of a DAV:multistatus element (\[RFC4918\], Section 13), where DAV:response is
     * > extended to hold the returned query grammar inside a DAV:query-schema container element.
     *
     * Two scopes are asked for, and each must have its own response, with a URL, a status and a schema.
     */
    @Test
    fun `4_1 the response has the schema for the scope`() = webDavTest {
        send("MKCOL", "/c")
        val (first, second) = discover("/c/", "/")
        assertEquals(listOf("href", "status", "query-schema"), first.names)
        assertEquals("/c/", first.the("href").textContent)
        assertEquals("HTTP/1.1 200 OK", first.the("status").textContent)
        assertEquals(listOf("basicsearchschema"), first.the("query-schema").names)
        assertEquals("/", second.the("href").textContent)
    }

    /**
     * [Section 2.2.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-2.2.2):
     *
     * > (DAV:search-scope-valid): the supplied search scope must be valid.
     *
     * This is the same as for a search. A request without any scope is a bad request.
     */
    @Test
    fun `4_1 the scope must be valid`() = webDavTest {
        val response = requestSearch(body("/missing"))
        assertEquals(409, response.status.value)
        assertEquals("search-scope-valid", error(response).first)
        assertEquals(400, requestSearch(body()).status.value)
    }

    /**
     * [Section 5.19.2](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.19.2):
     *
     * > If a property has a description for a section, then the server MUST allow the property to be used in that
     * > section.
     *
     * [Section 5.19.3](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.19.3):
     *
     * > Where appropriate, a server SHOULD use the simple data types defined in \[XS2\].
     *
     * The properties from RFC 4918 must have the right types. A client can use them to show a field for a date or for a
     * number. Dead properties cannot be listed, because clients can invent any. `any-other-property` stands for them.
     *
     * kdav says of all properties that a query can have them in a condition, in the result and in the order. The last
     * part tries this with every property in the list and with an unknown one.
     */
    @Test
    fun `5_19 the properties, with their types and uses`() = webDavTest {
        val schema = discover("/").single().the("query-schema").the("basicsearchschema")
        assertEquals(listOf("properties", "operators"), schema.names)
        val descriptions = schema.the("properties").childElements.onEach { assertEquals("propdesc", it.localName) }
        val types = descriptions.filter { it.childElements.first().localName == "prop" }.flatMap { description ->
            val type = description.the("datatype").childElements.single()
            assertEquals("http://www.w3.org/2001/XMLSchema", type.namespaceURI)
            description.the("prop").names.map { it to type.localName }
        }.toMap()
        assertEquals("nonNegativeInteger", types["getcontentlength"])
        assertEquals("dateTime", types["creationdate"])
        assertEquals("dateTime", types["getlastmodified"])
        assertEquals("string", types["displayname"])
        // Section 5.19.2.1.
        assertEquals(1, descriptions.count { it.childElements.first().localName == "any-other-property" })
        for (description in descriptions) {
            for (use in listOf("searchable", "selectable", "sortable")) description.the(use)
        }
        // What is described has to work.
        for (name in types.keys + "x:x") {
            val order = "<order><prop><$name/></prop></order>"
            val condition = compare("eq", "1", property = "<$name/>")
            val query = searchBody(condition, select = "<prop><$name/></prop>", order = order)
            assertEquals(207, requestSearch(query).status.value, name)
        }
    }

    /**
     * [Section 5.19.8](https://www.rfc-editor.org/rfc/rfc5323.html#section-5.19.8):
     *
     * > All optional operators that are supported MUST be listed in the DAV:operators element. The listing for an
     * > operator, contained in an DAV:opdesc element, consists of the operator (as an empty element), followed by one
     * > element for each operand.
     *
     * The test checks this in both directions. For each operator in the list it builds a query from the described
     * operands, which must work. Each optional operator of the RFC that is not in the list must be refused with 422.
     * That is only `contains` (D-5323-1 in PLAN.md).
     */
    @Test
    fun `5_19_8 every optional operator is listed, and works`() = webDavTest {
        val operators = discover("/").single().the("query-schema").the("basicsearchschema").the("operators")
        val listed = operators.childElements.onEach { assertEquals("opdesc", it.localName) }
            .associate { it.names.first() to it.names.drop(1) }
        val property = "operand-property"
        assertEquals(listOf(property, "operand-literal"), listed["like"])
        assertEquals(listOf(property), listed["language-defined"])
        assertEquals(listOf(property, "operand-literal"), listed["language-matches"])
        val operands = mapOf(
            property to "<prop><x:x/></prop>",
            "operand-literal" to "<literal>1</literal>",
            "operand-typed-literal" to "<typed-literal xsi:type='xs:integer'>1</typed-literal>",
        )
        for ((operator, kinds) in listed) {
            val condition = "<$operator>${kinds.joinToString("") { operands.getValue(it) }}</$operator>"
            assertEquals(207, requestSearch(searchBody(condition)).status.value, condition)
        }
        // Anything that is not listed is not supported.
        val optional = listOf("like", "language-defined", "language-matches", "contains")
        for (operator in optional - listed.keys) {
            assertEquals(422, requestSearch(searchBody("<$operator>x</$operator>")).status.value, operator)
        }
        assertContains(optional - listed.keys, "contains")
    }
}
