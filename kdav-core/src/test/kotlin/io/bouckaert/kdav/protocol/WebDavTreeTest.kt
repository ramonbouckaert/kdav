package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.io.path.createDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class WebDavTreeTest {
    @Test
    fun `paths cannot leave the root`() = webDavTest {
        directory.resolve("inner").createDirectory()
        for (path in listOf("/%2e%2e/x", "/inner/%2E%2E/%2e%2e/x", "/a%00b")) {
            assertEquals(HttpStatusCode.BadRequest, send("PUT", path, "x").status, path)
        }
    }
}
