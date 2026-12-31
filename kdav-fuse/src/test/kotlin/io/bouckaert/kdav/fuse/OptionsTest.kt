package io.bouckaert.kdav.fuse

import java.net.URI
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OptionsTest {
    private fun parse(vararg arguments: String) = Options.parse(arguments.asList())

    private fun assertRefused(explanation: String, vararg arguments: String) =
        assertContains(assertFailsWith<IllegalArgumentException> { parse(*arguments) }.message!!, explanation)

    @Test
    fun `options can be anywhere`() {
        val options = parse(
            "-o", "ro", "https://example.org/a", "--user", "alice", "/mnt", "--password-file", "secret",
            "-o", "uid=5,gid=6", "--vanilla",
        )
        assertEquals(URI("https://example.org/a"), options.url)
        assertEquals(Path.of("/mnt"), options.folder)
        assertEquals("alice", options.user)
        assertEquals(Path.of("secret"), options.passwordFile)
        assertEquals(listOf("ro", "uid=5,gid=6"), options.mountOptions)
        assertTrue(options.isVanilla)
    }

    @Test
    fun `only a URL and a folder are needed`() {
        val options = parse("HTTP://localhost:8080", "/mnt")
        assertNull(options.user)
        assertNull(options.passwordFile)
        assertFalse(options.isVanilla)
        assertEquals(emptyList(), options.mountOptions)
    }

    @Test
    fun `mistakes are explained`() {
        assertRefused("needs a URL and a folder")
        assertRefused("needs a URL and a folder", "http://a", "/mnt", "more")
        assertRefused("There is no option --password", "--password", "secret", "http://a", "/mnt")
        assertRefused("--user needs a value", "http://a", "/mnt", "--user")
        assertRefused("--password-file needs --user", "http://a", "/mnt", "--password-file", "secret")
        assertRefused("Use --user", "http://alice:secret@a", "/mnt")
        for (url in listOf("ftp://a", "a", "http:a", "http://a b", "//a")) {
            assertRefused("not a URL of a server", url, "/mnt")
        }
        for (url in listOf("http://a/?b", "http://a/#b")) assertRefused("not the URL of a folder", url, "/mnt")
    }
}
