package io.bouckaert.kdav.protocol.response

import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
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

    @Test
    fun `every reason has a status`() {
        val expected = mapOf(
            404 to setOf(Reason.NotFound),
            409 to setOf(Reason.ParentNotFound, Reason.NotOrdered),
            405 to setOf(Reason.AlreadyExists, Reason.IsCollection),
            403 to setOf(
                Reason.Forbidden, Reason.NotPermitted, Reason.NamedPermissionsNotSupported, Reason.NameNotAllowed,
                Reason.PositionNotFound,
            ),
            414 to setOf(Reason.NameTooLong),
            507 to setOf(Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage),
            502 to setOf(Reason.DifferentDataset),
            423 to setOf(Reason.Locked),
        )
        assertEquals(expected, Reason.entries.groupBy { it.status.value }.mapValues { it.value.toSet() })
    }

    @Test
    fun `an ACL with names that the dataset cannot store has a condition`() {
        assertEquals("allowed-principal", StoreException(Reason.NamedPermissionsNotSupported).condition)
    }
}
