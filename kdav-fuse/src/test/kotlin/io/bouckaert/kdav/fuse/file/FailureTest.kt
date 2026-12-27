package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.StatusException
import java.io.IOException
import java.net.http.HttpTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals

class FailureTest {
    @Test
    fun `programs get the number that fits`() {
        val failures = mapOf(
            401 to Failure.AccessDenied, 403 to Failure.AccessDenied, 405 to Failure.AccessDenied,
            404 to Failure.NotFound, 409 to Failure.NotFound, 408 to Failure.TimedOut, 504 to Failure.TimedOut,
            412 to Failure.Stale, 414 to Failure.NameTooLong, 423 to Failure.Busy, 502 to Failure.OtherFileSystem,
            507 to Failure.NoSpace, 500 to Failure.InputOutput, 302 to Failure.InputOutput,
        )
        for ((status, failure) in failures) assertEquals(failure, Failure.of(StatusException(status, "")), "$status")
        assertEquals(Failure.NotEmpty, Failure.of(FileException(Failure.NotEmpty)))
        assertEquals(Failure.TimedOut, Failure.of(HttpTimeoutException("")))
        assertEquals(Failure.OutOfMemory, Failure.of(OutOfMemoryError()))
        assertEquals(Failure.InputOutput, Failure.of(IOException()))
    }
}
