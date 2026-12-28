package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.fuse.encoded
import java.io.IOException
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.ResponseInfo
import java.nio.ByteBuffer
import java.util.concurrent.Flow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a server sends too late must not get into memory that has been given to somebody else. */
class ReceptionTest {
    private val memory = ByteBuffer.allocate(5)

    private fun answer(unit: String) = object : ResponseInfo {
        override fun statusCode() = 206
        override fun version() = HttpClient.Version.HTTP_1_1
        override fun headers(): HttpHeaders =
            HttpHeaders.of(mapOf("Content-Range" to listOf("$unit 0-4/5"))) { _, _ -> true }
    }

    private class Connection : Flow.Subscription {
        var isCancelled = false

        override fun request(count: Long) = Unit
        override fun cancel() {
            isCancelled = true
        }
    }

    private fun BodySubscriber<Int>.send(bytes: ByteArray) = onNext(listOf(ByteBuffer.wrap(bytes)))

    private fun assertUnused() = assertEquals(ByteBuffer.allocate(5), memory.duplicate().clear())

    /** Without compression, and with each way to do that: what `hello` is then, and the unit. */
    private val sent = mapOf(null to "hello".toByteArray()) + Coding.entries.associateWith { it.encoded("hello") }

    private fun unit(coding: Coding?) = coding?.rangeUnit ?: "bytes"

    @Test
    fun `nothing is written after the end`() {
        for ((coding, hello) in sent) {
            val reception = Reception(0, memory, coding)
            val first = reception.apply(answer(unit(coding))).apply { onSubscribe(Connection()) }
            reception.close()
            first.send(hello)
            first.onComplete()
            assertTrue(first.body.toCompletableFuture().isCompletedExceptionally)
            assertUnused()

            val connection = Connection()
            val late = reception.apply(answer(unit(coding))).apply { onSubscribe(connection) }
            late.send(hello)
            late.onComplete()
            assertTrue(late.body.toCompletableFuture().isCompletedExceptionally)
            assertTrue(connection.isCancelled)
            assertUnused()
        }
    }

    @Test
    fun `only the last answer counts`() {
        for ((coding, hello) in sent) {
            val reception = Reception(0, memory, coding)
            val first = reception.apply(answer(unit(coding))).apply { onSubscribe(Connection()) }
            first.send(hello.copyOf(1))
            val second = reception.apply(answer(unit(coding))).apply { onSubscribe(Connection()) }
            second.send(hello.copyOf(3))
            first.send(hello.copyOfRange(1, hello.size))
            first.onError(IOException())
            second.send(hello.copyOfRange(3, hello.size))
            second.onComplete()
            assertEquals(5, second.body.toCompletableFuture().get())
            assertTrue(first.body.toCompletableFuture().isCompletedExceptionally)
            assertEquals("hello", String(memory.array()))
        }
    }
}
