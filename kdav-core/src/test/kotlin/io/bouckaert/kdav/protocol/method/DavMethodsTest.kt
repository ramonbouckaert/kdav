package io.bouckaert.kdav.protocol.method

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DavMethodsTest {
    private class PretendMethod(override val name: HttpMethod) : DavMethod {
        override suspend fun Exchange.answer() = Unit
    }

    private val all = SupportedMethods.all.map { PretendMethod(it) }

    @Test
    fun `there is one method for each that clients are told about`() {
        val methods = DavMethods(all)
        for (method in all) assertEquals(method, methods[method.name])
        for (wrong in listOf(all + all.first(), all.drop(1), all + PretendMethod(HttpMethod("NOPE")))) {
            assertFailsWith<IllegalArgumentException> { DavMethods(wrong) }
        }
    }
}
