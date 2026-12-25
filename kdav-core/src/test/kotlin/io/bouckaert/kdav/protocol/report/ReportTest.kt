package io.bouckaert.kdav.protocol.report

import io.bouckaert.kdav.aclTest
import io.bouckaert.kdav.parseXml
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Requests that could harm the server, or lead to a broken response. */
class ReportTest {
    private fun expansion(content: String) = "<expand-property xmlns='DAV:'>$content</expand-property>"

    @Test
    fun `a small request cannot ask for a huge response`() = aclTest {
        // Each level has twice as many responses as the one before.
        var content = "<property name='displayname'/>"
        repeat(30) { content = "<property name='principal-collection-set'>$content</property>" }
        val response = send("REPORT", "/", expansion(content))
        assertEquals(207, response.status.value)
        val text = response.bodyAsText()
        assertTrue(text.length < 50_000_000, "${text.length} characters")
        assertContains(text, "507 Insufficient Storage")
        parseXml(text.toByteArray())
    }

    @Test
    fun `deep nesting does not exhaust the stack`() = aclTest {
        for (depth in listOf(100, 1_000, 20_000)) {
            val body = expansion("<property name='current-user-principal'>".repeat(depth) + "</property>".repeat(depth))
            assertContains(listOf(207, 400), status("REPORT", "/", body = body), "$depth")
        }
        assertEquals(207, status("REPORT", "/", body = expansion("<property name='owner'/>")))
    }

    @Test
    fun `any namespace leads to a valid response`() = aclTest {
        for (namespace in listOf(
            "", "urn:e", "a&amp;b", "&lt;&quot;'", " ", "http://www.w3.org/XML/1998/namespace",
            "http://www.w3.org/2000/xmlns/",
        )) {
            val attribute = "namespace=\"$namespace\""
            val response = send("REPORT", "/", expansion("<property name='lang' $attribute/>"))
            assertContains(listOf(207, 400), response.status.value, namespace)
            if (response.status.value == 207) {
                val name = multiStatus(response).properties("/", 404).keys.single()
                assertEquals("lang", name.localPart, namespace)
            }
        }
    }

    @Test
    fun `redirect references are reported like in PROPFIND`() = aclTest {
        send("PUT", "/a", "x")
        redirect("/ref", "/a")
        val body = expansion("<property name='reftarget'/>")
        val all = multiStatus(send("REPORT", "/", body) { headers["Depth"] = "1" })
        assertEquals("HTTP/1.1 302 Found", all.status("/ref"))
        val shown = multiStatus(
            send("REPORT", "/", body) {
                headers["Depth"] = "1"
                headers["Apply-To-Redirect-Ref"] = "T"
            },
        )
        assertEquals("/a", shown.value("/ref", "reftarget"))
        assertEquals(302, status("REPORT", "/ref", body = body))
        assertContains(send("REPORT", "/ref", body) { headers["Apply-To-Redirect-Ref"] = "T" }.bodyAsText(), "/a")
    }

    @Test
    fun `a property is reported once even if it is asked for twice`() = aclTest {
        val twice = "<property name='owner'/><property name='owner'/>"
        assertEquals(1, multiStatus(send("REPORT", "/", expansion(twice))).properties("/").size)
        assertEquals(400, status("REPORT", "/", body = "<!DOCTYPE x>" + expansion("<property/>")))
        assertTrue(send("REPORT", "/", expansion("")).bodyAsBytes().isNotEmpty())
    }
}
