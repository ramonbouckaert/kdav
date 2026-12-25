package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.storage.PutResult
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Upload
import io.bouckaert.kdav.xml.davElement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.w3c.dom.Element
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.time.Duration
import javax.xml.namespace.QName

/** A store without a server, for an empty [directory] on the ZFS test dataset. */
class StoreTestScope(val directory: Path, scope: CoroutineScope) : CoroutineScope by scope {
    val store: ResourceStore = testStore(directory)

    /** The path of the file `a`, which most tests are about. */
    val file: ResourcePath = path("a")

    fun path(name: String): ResourcePath = ResourcePath(name.split('/'))

    /** Uploads [text] to [file]. */
    suspend fun put(text: String, check: (Resource?) -> Unit = {}): PutResult =
        store.put(file, Upload { it.write(ByteBuffer.wrap(text.toByteArray())) }, check = check)

    /** The extended attribute of [file] in the `user` namespace that has this [name], or null if there is none. */
    fun attribute(name: String): String? {
        val path = directory.resolve("a")
        val view = Files.getFileAttributeView(path, UserDefinedFileAttributeView::class.java)
        return if (name in view.list()) String(Files.getAttribute(path, "user:$name") as ByteArray) else null
    }

    suspend fun lock(
        path: ResourcePath = file,
        store: ResourceStore = this.store,
        request: LockRequest = lockRequest(),
    ): Lock = store.lock(path, request) {}.lock

    /** The tokens of all locks that cover what is at [path]. */
    suspend fun tokens(path: ResourcePath = file): List<String> = store.find(path)!!.locks.map { it.token }
}

/** Runs a [test] with a store for an empty directory on ZFS, and cleans up after it. */
fun storeTest(test: suspend StoreTestScope.() -> Unit) = withTestDirectory { directory ->
    runBlocking { StoreTestScope(directory, this).test() }
}

fun lockRequest(isExclusive: Boolean = true, owner: Element? = null): LockRequest =
    LockRequest(isExclusive, isInfinite = true, owner, Duration.ofMinutes(1))

/** The property [name] in the `DAV:` namespace, as the only one of a resource. */
fun textProperty(name: String, text: String): Map<QName, Element> = dav(name).let { mapOf(it to davElement(it, text)) }
