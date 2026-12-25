package io.bouckaert.kdav.storage.engine.resource

import io.bouckaert.kdav.StoreTestScope
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storeTest
import java.nio.ByteBuffer
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FileRedirectStoreTest {
    private suspend fun StoreTestScope.redirect() = store.findRedirect(file)?.redirect

    @Test
    fun `a redirect is an empty file with one attribute, which other programs can write`() = storeTest {
        store.createRedirect(file, Redirect("/b?c", isPermanent = true))
        assertEquals("permanent /b?c", attribute("kdav.redirect"))
        assertEquals(0, Files.size(directory.resolve("a")))
        assertEquals(listOf("a"), directory.listDirectoryEntries().map { it.name })
        for ((text, expected) in mapOf(
            "temporary http://example.com/\n" to Redirect("http://example.com/", isPermanent = false),
            "permanent " to Redirect("", isPermanent = true),
            // A header must not be able to contain any of these.
            "temporary /a\r\nX: y" to null,
            "temporary a b" to null,
            "forever /b" to null,
            "temporary" to null,
            "" to null,
        )) {
            Files.setAttribute(directory.resolve("a"), "user:kdav.redirect", ByteBuffer.wrap(text.toByteArray()))
            assertEquals(expected, redirect(), text)
            assertEquals(expected, store.find(file)!!.redirect, text)
        }
    }

    @Test
    fun `content that another program puts in a redirect can be reached`() = storeTest {
        store.createRedirect(file, Redirect("/b", isPermanent = false))
        directory.resolve("a").writeText("content")
        assertNull(redirect())
        val resource = store.find(file)!!
        assertNull(resource.redirect)
        assertNotNull(resource.etag)
        assertEquals("content", store.open(file).stream.use { it.readBytes().decodeToString() })
        // It does not become a redirect again when it is next empty.
        put("")
        assertNull(redirect())
        assertNull(attribute("kdav.redirect"))
    }

    @Test
    fun `a redirect is found on the way to a path`() = storeTest {
        store.createCollection(path("c"))
        store.createRedirect(path("c/r"), Redirect("/b", isPermanent = false))
        for (name in listOf("c/r", "c/r/x", "c/r/x/y", "c/r/" + "x".repeat(300))) {
            assertEquals(path("c/r"), store.findRedirect(path(name))?.path, name)
        }
        for (name in listOf("c", "c/x", "x/r", ".zfs/r", "x".repeat(300))) {
            assertNull(store.findRedirect(path(name)), name)
        }
        assertNull(store.findRedirect(ResourcePath(emptyList())))
        Files.createSymbolicLink(directory.resolve("link"), directory.resolve("c"))
        assertNull(store.findRedirect(path("link/r")))
    }
}
