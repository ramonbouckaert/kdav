package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.net.http.HttpHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** What the client does if the server refuses what it has said it can do. */
class ServerCodingsTest {
    private var now = 0L

    private val codings = ServerCodings(listOf(Coding.Zstd, Coding.Gzip)) { now }.apply {
        val headers = mapOf(
            "Accept-Encoding" to listOf("zstd, gzip"),
            "Accept-Ranges" to listOf("bytes, kdav-zstd, kdav-gzip"),
        )
        learn(HttpHeaders.of(headers) { _, _ -> true })
    }

    private fun seconds(count: Long) = count * 1_000_000_000

    /** Sends something to a server that takes nothing compressed. Answers what was tried. */
    private fun send(): List<Coding?> = buildList {
        codings.use { coding ->
            add(coding)
            if (coding != null) throw StatusException(415, "PATCH /a")
        }
    }

    /** kdav refuses zstd while too many others use it. That is over soon, but the client can run for weeks. */
    @Test
    fun `bodies are compressed again a minute after a refusal`() {
        assertEquals(listOf(Coding.Zstd, null), send())
        now += seconds(59)
        assertEquals(listOf<Coding?>(null), send())
        now += seconds(1)
        // If nothing has changed, that costs one more request each minute.
        assertEquals(listOf(Coding.Zstd, null), send())
        assertEquals(listOf<Coding?>(null), send())
    }

    /** Several threads send at the same time, so one can be refused what it sent before another one was. */
    @Test
    fun `a refusal counts although there was another one in the meantime`() {
        val tried = mutableListOf<Coding?>()
        codings.use { coding ->
            tried += coding
            if (tried.size == 1) assertEquals(listOf(Coding.Zstd, null), send())
            if (coding != null) throw StatusException(415, "PATCH /a")
        }
        assertEquals(listOf(Coding.Zstd, null), tried)
    }

    @Test
    fun `something that is refused without compression is not sent again`() {
        val tried = mutableListOf<Coding?>()
        repeat(2) {
            assertFailsWith<StatusException> {
                codings.use { coding ->
                    tried += coding
                    throw StatusException(415, "PATCH /a")
                }
            }
        }
        assertEquals(listOf(Coding.Zstd, null, null), tried)
    }

    /** Only another server refuses a unit that this one has announced. */
    @Test
    fun `parts are not compressed anymore after a refusal`() {
        codings.use { if (codings.ofParts != null) throw UnitRefusedException() }
        now += seconds(3600)
        assertNull(codings.ofParts)
        assertEquals(listOf(Coding.Zstd, null), send())
    }
}
