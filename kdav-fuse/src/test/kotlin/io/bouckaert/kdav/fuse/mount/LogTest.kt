package io.bouckaert.kdav.fuse.mount

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class LogTest {
    @Test
    fun `the same is not said all the time`() {
        var now = 0L
        val output = ByteArrayOutputStream()
        val log = Log(PrintStream(output)) { now }
        log.failed("/a", IOException("gone"))
        log.failed("/b", IOException("gone"))
        log.failed("/c", IOException("other"))
        log.failed("/d", IOException())
        now += Duration.ofMinutes(2).toNanos()
        log.failed("/e", IOException())
        val expected = listOf("/a: gone", "/c: other", "/d: IOException", "/e: IOException")
        assertEquals(expected, output.toString().trim().lines())
    }
}
