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
        val slow = listOf("", "//", "//a:", "//a@", "a:", "/", "?", "#", "//[", "//[::", "//[v1.")
        val time = measureTime {
            for (start in slow) for (end in listOf("", " ", ":", "@", "[", "%", "/..", "#", "##", "]")) {
                UriReference.parse(start + long + end)
            }
            for (part in listOf(":", "::", "0:", "%25")) {
                assertNull(UriReference.parse("//[::1" + part.repeat(300_000) + ":]"))
            }
            assertNull(UriReference.parse("$long "))
            assertNotNull(UriReference.parse(long))
        }
        assertTrue(time < 10.seconds, "$time")
    }

    @Test
    fun `brackets hold an IPv6 address, or one of a later version`() {
        val legal = listOf(
            "::", "::1", "1::", "2001:db8::7", "1:2:3:4:5:6:7:8", "1:2:3:4:5:6:7::", "::2:3:4:5:6:7:8", "ABCD:ef01::",
            "::ffff:192.0.2.1", "1:2:3:4:5:6:255.249.199.0", "1::5:1.2.3.4", "v1.a:b", "VF.~", "fe80::1%25eth0",
        )
        for (address in legal) assertNotNull(UriReference.parse("http://[$address]:80/"), address)
        val illegal = listOf(
            "zz", "1", ":", ":::", "1:2", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1:2:3:4::5:6:7:8", "1::2::3", ":1::2",
            "1::2:", "12345::", "g::", "192.0.2.1", "::1.2.3", "::256.1.1.1", "::01.2.3.4", "1.2.3.4::", "::1.2.3.4:5",
            "1:2:3:4:5:6:7:1.2.3.4", "v.a", "v1.", "vg.a", "::1%25", "%25eth0", "::1%41",
        )
        for (address in illegal) assertNull(UriReference.parse("http://[$address]:80/"), address)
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
