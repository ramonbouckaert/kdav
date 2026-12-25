package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class MkcolMethodTest {
    @Test
    fun `a type is checked when a collection is created too`() = webDavTest {
        suspend fun create(value: String) = send(
            "MKCOL",
            "/c",
            """<D:mkcol xmlns:D="DAV:" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"><D:set><D:prop>
                <p xsi:type="xs:date">$value</p></D:prop></D:set></D:mkcol>""",
        ) { contentType(ContentType.Application.Xml) }
        assertEquals(HttpStatusCode.UnprocessableEntity, create("today").status)
        assertEquals(false, isMapped("/c"))
        assertEquals(HttpStatusCode.Created, create("2026-12-24").status)
        assertContains(send("PROPFIND", "/c").bodyAsText(), "xsi:type=\"xs:date\"")
    }
}
