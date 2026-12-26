package io.bouckaert.kdav.storage.engine.operation

import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import kotlin.test.Test
import kotlin.test.assertEquals

class RequestedPathsTest {
    private fun path(name: String) = ResourcePath(name.split('/'))

    @Test
    fun `only what is beneath the stored path gets the spelling of the request`() {
        val cause = StoreException(StoreException.Reason.Forbidden)
        for ((path, expected) in mapOf("a" to "A", "a/b" to "A/b", "b" to "b", "b/a" to "b/a")) {
            val failure = ResourceFailure(path(path), false, cause)
            assertEquals(path(expected), failure.requestedAs(requested = path("A"), stored = path("a")).path)
            assertEquals(path(path), failure.requestedAs(requested = path("a"), stored = path("a")).path)
        }
    }
}
