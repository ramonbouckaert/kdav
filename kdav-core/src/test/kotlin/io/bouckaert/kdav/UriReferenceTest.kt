package io.bouckaert.kdav

import io.bouckaert.kdav.uri.UriReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

class UriReferenceTest {
    @Test
    fun `long references are read quickly, whether or not they are legal`() {
        val long = "a".repeat(1_000_000)
        val slow = listOf("", "//", "//a:", "//a@", "a:", "/", "?", "#", "//[")
        val time = measureTime {
            for (start in slow) for (end in listOf("", " ", ":", "@", "[", "%", "/..", "#", "##")) {
                UriReference.parse(start + long + end)
            }
            assertNull(UriReference.parse("$long "))
            assertNotNull(UriReference.parse(long))
        }
        assertTrue(time < 10.seconds, "$time")
    }

    @Test
    fun `dots are applied only to the path`() {
        val base = UriReference.parse("https://example.com/a/b")!!
        fun resolve(reference: String) = UriReference.parse(reference)!!.resolve(base)
        assertEquals("https://example.com/a/c?d/../e", resolve("c?d/../e"))
        assertEquals("https://other/c", resolve("//other/b/../c"))
        assertEquals("https://other", resolve("//other"))
        assertEquals("http://other/b/../c", resolve("http://other/b/../c"))
        assertEquals("https://example.com/a//c", resolve(".//c"))
    }
}
