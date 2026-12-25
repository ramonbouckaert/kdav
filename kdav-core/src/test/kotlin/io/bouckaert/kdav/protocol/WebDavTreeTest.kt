package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import kotlin.io.path.createDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class WebDavTreeTest {
    @Test
    fun `unimplemented methods get 501`() = webDavTest {
        send("PUT", "/a", "x")
        for (method in listOf("VERSION-CONTROL", "CHECKOUT", "CHECKIN", "UPDATE")) {
            for (path in listOf("/", "/a")) assertEquals(501, status(method, path), "$method $path")
        }
    }

    @Test
    fun `paths cannot leave the root`() = webDavTest {
        directory.resolve("inner").createDirectory()
        for (path in listOf("/%2e%2e/x", "/inner/%2E%2E/%2e%2e/x", "/a%2Fb", "/a%00b")) {
            assertEquals(HttpStatusCode.BadRequest, send("PUT", path, "x").status, path)
        }
    }
}
