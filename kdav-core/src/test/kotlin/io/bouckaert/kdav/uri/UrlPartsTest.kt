package io.bouckaert.kdav.uri

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UrlPartsTest {
    @Test
    fun `the replacement character is only what the URL itself has`() {
        val legal = mapOf("%EF%BF%BD" to "\uFFFD", "a%ef%bf%bd\uFFFD" to "a\uFFFD\uFFFD", "%C3%A9" to "é", "é" to "é")
        for ((encoded, name) in legal) assertEquals(name, encoded.decodeURLPartOrNull(), encoded)
        for (encoded in listOf("%E9", "%EF%BF", "%E0%EF%BF%BD", "\uFFFD%E9", "%EF%BF%BD%FF", "%", "%g0")) {
            assertNull(encoded.decodeURLPartOrNull(), encoded)
        }
    }
}
