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
 * Somebody who can add photos to the folder of a year, or create that, and see which there are. But they cannot open
 * any, not even their own. Their Linux user is the owner of all of them, so only `allow` in `config.json` limits what
 * they can do.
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

    private fun photo(extension: String = "jpg") = "$FOLDER${UUID.randomUUID()}.$extension"

    private fun names() = server.directory.resolve(FOLDER.trim('/')).listDirectoryEntries().map { it.name }.toSet()

    private fun bind(name: String, path: String) =
        "<bind xmlns='DAV:'><segment>${name.substringAfterLast('/')}</segment><href>$path</href></bind>"

    /** One that the owner has added. */
    private val old = photo()

    /** One that the uploader has added. */
    private val new = photo()

    @BeforeEach
    fun prepare() {
        for (path in listOf("/Photos", FOLDER, "/Private")) assertEquals(201, status("owner", "MKCOL", path))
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
        val capitals = "$FOLDER${UUID.randomUUID().toString().uppercase()}.HEIC" // like those of iOS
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
        for (path in listOf("/Photos/", FOLDER, old, new, "/Private/")) {
            assertContains(list.body(), "<D:href>$path</D:href>")
        }
        assertFalse("/Private/a" in list.body())
        val photo = send("uploader", "PROPFIND", new)
        assertEquals(207, photo.statusCode())
        assertContains(photo.body(), "<D:getcontentlength>3</D:getcontentlength>")
        val page = send("uploader", "GET", FOLDER)
        assertEquals(200, page.statusCode())
        assertContains(page.body(), " data-can=\"add\"")
        for (path in listOf(old, new)) assertContains(page.body(), path.substringAfterLast('/'))
    }

    @Test
    fun `there is no way to get a photo`() {
        for (path in listOf(old, new, "/Private/", "/Private/a")) {
            for (method in listOf("GET", "HEAD")) assertEquals(403, status("uploader", method, path), "$method $path")
            assertEquals(403, status("uploader", "GET", path, "Range" to "bytes=0-0"), path)
        }
        for (path in listOf("/Private/", "/Private/a")) assertEquals(403, status("uploader", "PROPFIND", path), path)
        for (path in listOf(old, new)) {
            for (method in listOf("COPY", "MOVE")) {
                assertEquals(403, status("uploader", method, path, "Destination" to photo()), "$method $path")
            }
            assertEquals(403, status("uploader", "BIND", FOLDER, body = bind(photo(), path)), path)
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
        for (path in listOf("/Photos/", FOLDER)) assertEquals(403, status("uploader", "DELETE", path), path)
        assertEquals(before, names())
    }

    @Test
    fun `nothing but photos can be added, and only to the folder of a year`() {
        val otherFolders = listOf("/Photos/26/", "/Photos/20266/", "/Photos/year/", "${FOLDER}a/", "/2026/")
        for (path in otherFolders) assertEquals(201, status("owner", "MKCOL", path), path)
        val before = names()
        val id = UUID.randomUUID().toString()
        val otherVersion = id.replaceRange(14, 15, "1")
        val otherVariant = id.replaceRange(19, 20, "c")
        val otherNames = listOf(
            "a.jpg", id, "$id.html", "$id.jpg.html", "$id.svg", "x$id.jpg", "$id%0A.jpg", "$id.jpg%0A",
            "$otherVersion.jpg", "$otherVariant.jpg",
        )
        val otherPlaces = (otherFolders + listOf("/", "/Photos/", "/Private/")).map { "$it$id.jpg" }
        for (path in otherNames.map { FOLDER + it } + otherPlaces + "/Private/a") {
            assertEquals(403, status("uploader", "PUT", path, body = "x"), path)
        }
        assertEquals(403, status("uploader", "POST", FOLDER, "Slug" to "a.jpg", body = "x"))
        for (path in listOf("/a", "/Photos/a", "${FOLDER}b", "$FOLDER$id.jpg")) {
            assertEquals(403, status("uploader", "MKCOL", path), path)
        }
        assertEquals(before, names())
        assertEquals("old", send("owner", "GET", "/Private/a").body())
    }

    @Test
    fun `the folder of a new year can be created`() {
        for ((year, url) in listOf("2027" to "/Photos/2027/", "2028" to "/Photos/2028")) {
            val path = "/Photos/$year/${UUID.randomUUID()}.jpg"
            assertEquals(409, status("uploader", "PUT", path, body = "x"), path)
            assertEquals(201, status("uploader", "MKCOL", url), url)
            assertEquals(201, status("uploader", "PUT", path, body = "x"), path)
            // Apps may try to create it each time, and nothing happens to what is in there.
            assertEquals(405, status("uploader", "MKCOL", url), url)
            assertEquals("x", send("owner", "GET", path).body())
            assertEquals(403, status("uploader", "GET", path), path)
            assertEquals(403, status("uploader", "DELETE", url), url)
            assertEquals(403, status("uploader", "MOVE", url, "Destination" to "/Photos/2029/"), url)
        }
    }

    @Test
    fun `no other folder can be created`() {
        val others = listOf(
            "/2027/", "/Photos/27/", "/Photos/20277/", "/Photos/a/", "/Photos/2027a/", "${FOLDER}a/", "${FOLDER}2027/",
            "/Private/2027/", "${photo()}/",
        )
        for (path in others) {
            for (url in listOf(path, path.dropLast(1))) assertEquals(403, status("uploader", "MKCOL", url), url)
        }
        // Nor a file with the name of a year.
        assertEquals(403, status("uploader", "PUT", "/Photos/2027", body = "x"))
        assertEquals(listOf("2026"), server.directory.resolve("Photos").listDirectoryEntries().map { it.name })
    }

    @Test
    fun `a copy of a folder has no photos in it`() {
        val copy = send("uploader", "COPY", FOLDER, "Destination" to "/Photos/2027/")
        assertEquals(207, copy.statusCode())
        for (path in listOf(old, new)) assertContains(copy.body(), "<D:href>$path</D:href>")
        assertEquals(emptyList(), server.directory.resolve("Photos/2027").listDirectoryEntries())
    }

    companion object {
        /** Both have the same Linux user. Every Linux system has this one. */
        private fun user(name: String, more: String = "") = LinuxServer.user(name, "secret", "daemon", more)

        private const val UUID_V4 = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
        private const val EXTENSIONS = "heic|heif|avif|gif|png|jpe?g|webp|jxl|tiff?|bmp|dng"

        private const val FOLDER = "/Photos/2026/"

        /** With the question mark at the end, the path of the folder matches too. */
        private const val RULES = """, "allow": [
            { "actions": ["list"], "paths": "/|/Photos/.*" },
            { "actions": ["bind"], "paths": "/Photos/[0-9]{4}/(?i:$UUID_V4\\.($EXTENSIONS))?" }
        ]"""

        private val server by lazy { LinuxServer(user("owner"), user("uploader", RULES)) }

        @AfterAll
        @JvmStatic
        fun stop() = server.close()
    }
}
