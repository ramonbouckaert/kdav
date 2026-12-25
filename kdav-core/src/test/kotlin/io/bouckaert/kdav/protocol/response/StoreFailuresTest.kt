package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.webDavTest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals

class StoreFailuresTest {
    @Test
    fun `a name that is too long gets 414`() = webDavTest {
        assertEquals(HttpStatusCode.RequestURITooLong, send("PUT", "/" + "x".repeat(2000), "x").status)
        assertEquals(emptyList(), directory.listDirectoryEntries())
    }

    @Test
    fun `a limit of kdav's own is not reported as a quota`() = webDavTest {
        send("PUT", "/a", "x")
        val response = lock("/a", body = lockInfo(owner = "<D:owner>${"x".repeat(20_000)}</D:owner>"))
        assertEquals(HttpStatusCode.InsufficientStorage, response.status)
        assertEquals("", response.bodyAsText())
    }
}
