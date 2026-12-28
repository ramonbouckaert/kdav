package io.bouckaert.kdav.server

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Somebody who can add photos to a folder and see their names, but not get any photo, not even their own. Their Linux
 * user is the owner of all of them, so only `allow` in `config.json` limits what they can do.
 */
class UploadOnlyUserTest {
    private fun send(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = server.send(method, path, user, "secret", *headers, body = body)

    private fun status(
        user: String,
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String = "",
    ) = send(user, method, path, *headers, body = body).statusCode()

    private fun photo(extension: String = "jpg") = "/Photos/${UUID.randomUUID()}.$extension"

    private fun names() = server.directory.resolve("Photos").listDirectoryEntries().map { it.name }.toSet()

    private fun bind(name: String, path: String) =
        "<bind xmlns='DAV:'><segment>${name.substringAfterLast('/')}</segment><href>$path</href></bind>"

    /** One that the owner has added. */
    private val old = photo()

    /** One that the uploader has added. */
    private val new = photo()

    @BeforeEach
    fun prepare() {
        for (path in listOf("/Photos", "/Private")) assertEquals(201, status("owner", "MKCOL", path))
        for (path in listOf("/Private/a", old)) assertEquals(201, status("owner", "PUT", path, body = "old"))
        assertEquals(201, status("uploader", "PUT", new, body = "new"))
    }

    @AfterEach
    fun deleteEverything() {
        for (path in server.directory.listDirectoryEntries()) {
            assertEquals(204, status("owner", "DELETE", "/${path.name}/"))
        }
    }

    @Test
    fun `photos can be added with their dates`() {
        val extensions = listOf("HEIC", "heic", "HEIF", "AVIF", "GIF", "PNG", "JPG", "jpeg")
        val capitals = "/Photos/${UUID.randomUUID().toString().uppercase()}.HEIC" // like those of iOS
        for (path in extensions.map { photo(it) } + capitals) {
            assertEquals(201, status("uploader", "PUT", path, "X-OC-Mtime" to "1700000000", body = path), path)
            assertEquals(path, send("owner", "GET", path).body())
            val modified = Files.getLastModifiedTime(server.directory.resolve(path.drop(1)))
            assertEquals(1_700_000_000, modified.to(TimeUnit.SECONDS), path)
        }
    }

    @Test
    fun `the folder can be listed`() {
        val list = send("uploader", "PROPFIND", "/", "Depth" to "infinity")
        assertEquals(207, list.statusCode())
        for (path in listOf("/Photos/", old, new, "/Private/")) {
            assertContains(list.body(), "<D:href>$path</D:href>")
        }
        assertFalse("/Private/a" in list.body())
        assertFalse("getcontentlength" in list.body()) // of photos, there are only names
        val page = send("uploader", "GET", "/Photos/")
        assertEquals(200, page.statusCode())
        assertContains(page.body(), " data-can=\"add\"")
        for (path in listOf(old, new)) assertContains(page.body(), path.substringAfterLast('/'))
    }

    @Test
    fun `there is no way to get a photo`() {
        for (path in listOf(old, new, "/Private/", "/Private/a")) {
            for (method in listOf("GET", "HEAD", "PROPFIND", "REPORT")) {
                assertEquals(403, status("uploader", method, path), "$method $path")
            }
            assertEquals(403, status("uploader", "GET", path, "Range" to "bytes=0-0"), path)
        }
        for (path in listOf(old, new)) {
            for (method in listOf("COPY", "MOVE")) {
                assertEquals(403, status("uploader", method, path, "Destination" to photo()), "$method $path")
            }
            assertEquals(403, status("uploader", "BIND", "/Photos/", body = bind(photo(), path)), path)
            val everything = "<acl xmlns='DAV:'><ace><principal><all/></principal>" +
                "<grant><privilege><read/></privilege></grant></ace></acl>"
            assertEquals(403, status("uploader", "ACL", path, body = everything), path)
        }
        val answer = send("uploader", "PUT", photo(), "Prefer" to "return=representation", body = "content")
        assertEquals(201, answer.statusCode())
        assertFalse("content" in answer.body())
    }

    @Test
    fun `photos cannot be changed or deleted`() {
        val before = names()
        val patch = "<propertyupdate xmlns='DAV:'><set><prop><x/></prop></set></propertyupdate>"
        val append = arrayOf("Content-Type" to "application/x-sabredav-partialupdate", "X-Update-Range" to "append")
        for ((path, content) in listOf(old to "old", new to "new")) {
            assertEquals(403, status("uploader", "PUT", path, body = "x"), path)
            assertEquals(403, status("uploader", "PATCH", path, *append, body = "x"), path)
            assertEquals(403, status("uploader", "PROPPATCH", path, body = patch), path)
            assertEquals(403, status("uploader", "DELETE", path), path)
            assertEquals(content, send("owner", "GET", path).body())
        }
        assertEquals(403, status("uploader", "DELETE", "/Photos/"))
        assertEquals(before, names())
    }

    @Test
    fun `nothing but photos can be added, and only to that folder`() {
        val before = names()
        val id = UUID.randomUUID().toString()
        val otherVersion = id.replaceRange(14, 15, "1")
        val otherVariant = id.replaceRange(19, 20, "c")
        for (path in listOf(
            "/Photos/a.jpg", "/Photos/$id", "/Photos/$id.html", "/Photos/$id.jpg.html", "/Photos/$id.svg",
            "/Photos/x$id.jpg", "/Photos/$id%0A.jpg", "/Photos/$id.jpg%0A", "/Photos/$otherVersion.jpg",
            "/Photos/$otherVariant.jpg", "/$id.jpg", "/Private/$id.jpg", "/Private/a",
        )) {
            assertEquals(403, status("uploader", "PUT", path, body = "x"), path)
        }
        assertEquals(403, status("uploader", "POST", "/Photos/", "Slug" to "a.jpg", body = "x"))
        for (path in listOf("/a", "/Photos/a", "/Photos/$id.jpg")) {
            assertEquals(403, status("uploader", "MKCOL", path), path)
        }
        assertEquals(before, names())
        assertEquals(setOf("Photos", "Private"), server.directory.listDirectoryEntries().map { it.name }.toSet())
        assertEquals("old", send("owner", "GET", "/Private/a").body())
    }

    companion object {
        /** Both have the same Linux user. Every Linux system has this one. */
        private fun user(name: String, more: String = "") = LinuxServer.user(name, "secret", "daemon", more)

        private const val UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
        private const val EXTENSIONS = "heic|heif|avif|gif|png|jpe?g|webp|jxl|tiff?|bmp|dng"

        private const val RULES = """, "allow": [
            { "actions": ["read"], "paths": "/|/Photos/" },
            { "actions": ["bind"], "paths": "/Photos/(?i:$UUID_V4\\.($EXTENSIONS))" }
        ]"""

        private val server by lazy { LinuxServer(user("owner"), user("uploader", RULES)) }

        @AfterAll
        @JvmStatic
        fun stop() = server.close()
    }
}
