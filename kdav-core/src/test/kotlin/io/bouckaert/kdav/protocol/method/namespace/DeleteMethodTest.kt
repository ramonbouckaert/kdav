package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

class DeleteMethodTest {
    @Test
    fun `the root cannot be deleted`() = webDavTest {
        assertEquals(HttpStatusCode.Forbidden, send("DELETE", "/").status)
    }
}
