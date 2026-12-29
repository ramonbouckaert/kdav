package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.createTestDirectory
import io.bouckaert.kdav.lockInfo
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.storeTest
import io.bouckaert.kdav.webDavTest
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Files that are not served, whichever method a request has. */
class ResourceFilesTest {
    @Test
    fun `symlinks are not followed, listed or overwritten`() = webDavTest {
        val outside = createTestDirectory()
        try {
            outside.resolve("secret").writeText("secret")
            Files.createSymbolicLink(directory.resolve("dir"), outside)
            Files.createSymbolicLink(directory.resolve("file"), outside.resolve("secret"))
            assertEquals(HttpStatusCode.NotFound, send("GET", "/file").status)
            assertEquals(HttpStatusCode.NotFound, send("GET", "/dir/secret").status)
            assertEquals(HttpStatusCode.Conflict, send("PUT", "/dir/new", "x").status)
            for (method in listOf("PUT", "MKCOL", "LOCK")) {
                val body = if (method == "LOCK") lockInfo() else if (method == "PUT") "x" else null
                assertEquals(HttpStatusCode.Forbidden, send(method, "/file", body).status, method)
            }
            assertEquals(setOf("bind-source-exists"), conditions(changeBinding("BIND", "/", "b", "/file")))
            send("PUT", "/a", "x")
            for (method in listOf("BIND", "REBIND")) {
                assertEquals(setOf("name-allowed"), conditions(changeBinding(method, "/", "file", "/a")))
            }
            assertEquals(HttpStatusCode.NoContent, send("DELETE", "/a").status)
            assertEquals(listOf("/"), propfind("/", "infinity").hrefs)
            assertEquals("secret", outside.resolve("secret").readText())
        } finally {
            outside.toFile().deleteRecursively()
        }
    }

    @Test
    fun `reserved names are hidden and refused`() = webDavTest {
        directory.resolve(".kdav-upload-x").writeText("partial")
        assertEquals(listOf("/"), propfind("/", "1").hrefs)
        for (path in listOf("/.kdav-upload-x", "/.kdav-other", "/.zfs")) {
            assertEquals(HttpStatusCode.NotFound, send("GET", path).status)
            assertEquals(HttpStatusCode.Forbidden, send("PUT", path, "x").status)
            assertEquals(HttpStatusCode.Forbidden, send("MKCOL", path).status)
        }
        send("PUT", "/a", "x")
        for (name in listOf(".kdav-upload-x", ".kdav-other", ".zfs")) {
            assertEquals(setOf("name-allowed"), conditions(changeBinding("BIND", "/", name, "/a")))
            assertEquals(setOf("name-allowed"), conditions(changeBinding("REBIND", "/", name, "/a")))
            assertEquals(setOf("bind-source-exists"), conditions(changeBinding("BIND", "/", "b", "/$name")))
            assertEquals(setOf("unbind-source-exists"), conditions(changeBinding("UNBIND", "/", name)))
        }
        assertEquals("x", text("/a"))
    }

    @Test
    fun `nothing can take the place of the root`() = storeTest {
        val root = ResourcePath(emptyList())
        val attempts = listOf<Pair<Reason, suspend () -> Unit>>(
            Reason.AlreadyExists to { store.createCollection(root) },
            Reason.IsCollection to { store.createRedirect(root, Redirect("http://example.com/", false)) },
            Reason.IsCollection to { store.put(root, Upload {}) {} },
            Reason.Forbidden to { store.unbind(root) },
        )
        for ((reason, attempt) in attempts) {
            assertEquals(reason, assertFailsWith<StoreException> { attempt() }.reason)
        }
    }

    @Test
    fun `a root that is gone has nothing in it`() = storeTest {
        put("x")
        directory.toFile().deleteRecursively()
        for (path in listOf(ResourcePath(emptyList()), file)) assertNull(store.find(path))
    }
}
