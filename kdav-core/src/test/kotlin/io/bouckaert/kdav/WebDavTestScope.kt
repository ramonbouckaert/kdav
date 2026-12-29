package io.bouckaert.kdav

import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.zfs.Snapshots
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.ktor.client.HttpClient
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.server.application.ApplicationCall
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import java.time.InstantSource
import javax.xml.namespace.QName
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** A server over an empty directory on the ZFS test dataset. */
class WebDavTestScope(val client: HttpClient, val directory: Path) {
    suspend fun send(
        method: String,
        path: String,
        body: Any? = null,
        configure: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse {
        val response = client.request(path) {
            this.method = HttpMethod(method)
            if (body != null) setBody(body)
            configure()
        }
        checkAnswer(response.status.value) { response.headers.getAll(it).orEmpty() }
        // RFC 4918 section 12.1: it can only be a condition that has failed if there is one.
        if (response.status == HttpStatusCode.PreconditionFailed) {
            val conditions = response.request.headers.names().map { it.removePrefix("X-KDAV-") }
            assertTrue(conditions.any { it == "Overwrite" || it == "If" || it.startsWith("If-") })
        }
        return response
    }

    suspend fun propfind(path: String, depth: String? = "0", body: String? = null): MultiStatus {
        return multiStatus(send("PROPFIND", path, body) { if (depth != null) headers["Depth"] = depth })
    }

    suspend fun proppatch(path: String, body: String): MultiStatus = multiStatus(send("PROPPATCH", path, body))

    /** A COPY or MOVE. */
    suspend fun transfer(
        method: String,
        path: String,
        destination: String,
        vararg headers: Pair<String, String>,
    ): HttpResponse = send(method, path) {
        this.headers["Destination"] = destination
        for ((name, value) in headers) this.headers[name] = value
    }

    suspend fun status(
        method: String,
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = null,
    ): Int = send(method, path, body) { headers.forEach { (name, value) -> this.headers[name] = value } }.status.value

    /** Asks for a new lock, or with no [body] refreshes one. */
    suspend fun lock(
        path: String,
        vararg headers: Pair<String, String>,
        body: String? = lockInfo(),
    ): HttpResponse =
        send("LOCK", path, body) { headers.forEach { (name, value) -> this.headers[name] = value } }

    /** Takes out a lock, which must succeed, and returns its token. */
    suspend fun lockToken(path: String, vararg headers: Pair<String, String>, scope: String = "exclusive"): String {
        val response = lock(path, *headers, body = lockInfo(scope))
        assertTrue(response.status.isSuccess(), "LOCK $path got ${response.status}")
        return response.headers["Lock-Token"]!!.removeSurrounding("<", ">")
    }

    suspend fun unlock(path: String, token: String): HttpResponse =
        send("UNLOCK", path) { headers["Lock-Token"] = "<$token>" }

    /** The locks that PROPFIND reports. */
    suspend fun activeLocks(path: String): List<ActiveLock> {
        val result = propfind(path, body = "<propfind xmlns='DAV:'><prop><lockdiscovery/></prop></propfind>")
        return activeLocks(result.properties(result.hrefs.single())[dav("lockdiscovery")]!!)
    }

    /** The locks in the response to a LOCK. */
    suspend fun activeLocks(response: HttpResponse): List<ActiveLock> {
        val prop = parseXml(response.bodyAsBytes())
        assertEquals(dav("prop"), prop.qName)
        return activeLocks(prop.childElements.single())
    }

    private fun activeLocks(property: Element): List<ActiveLock> {
        assertEquals(dav("lockdiscovery"), property.qName)
        return property.childElements.map { ActiveLock(it) }
    }

    /** The precondition code in an error response, and any URLs in it. */
    suspend fun error(response: HttpResponse): Pair<String, List<String>> {
        val error = parseXml(response.bodyAsBytes())
        assertEquals(dav("error"), error.qName)
        val condition = error.childElements.single()
        return condition.qName.localPart to condition.childElements.map { it.textContent }
    }

    /** Every precondition code in an error response. */
    suspend fun conditions(response: HttpResponse): Set<String> {
        val error = parseXml(response.bodyAsBytes())
        assertEquals(dav("error"), error.qName)
        return error.childElements.map { it.qName.localPart }.toSet()
    }

    /** A BIND, REBIND, or without a [href] an UNBIND. */
    suspend fun changeBinding(
        method: String,
        collection: String,
        segment: String,
        href: String? = null,
        vararg headers: Pair<String, String>,
    ): HttpResponse {
        val content = "<D:segment>$segment</D:segment>" + if (href == null) "" else "<D:href>$href</D:href>"
        val root = "D:${method.lowercase()}"
        return send(method, collection, "<$root xmlns:D='DAV:'>$content</$root>") {
            headers.forEach { (name, value) -> this.headers[name] = value }
        }
    }

    /** Adds a binding, which must be new. */
    suspend fun bind(collection: String, segment: String, href: String, vararg headers: Pair<String, String>) {
        val response = changeBinding("BIND", collection, segment, href, *headers)
        assertEquals(HttpStatusCode.Created, response.status, "BIND $segment to $href in $collection")
    }

    /** A MKREDIRECTREF or UPDATEREDIRECTREF. */
    suspend fun changeRedirect(
        method: String,
        path: String,
        target: String? = null,
        lifetime: String? = null,
        vararg headers: Pair<String, String>,
    ): HttpResponse {
        val content = (if (target == null) "" else "<D:reftarget><D:href>$target</D:href></D:reftarget>") +
            if (lifetime == null) "" else "<D:redirect-lifetime><D:$lifetime/></D:redirect-lifetime>"
        val root = "D:${method.lowercase()}"
        return send(method, path, "<$root xmlns:D='DAV:'>$content</$root>") {
            headers.forEach { (name, value) -> this.headers[name] = value }
        }
    }

    /** Creates a redirect reference, which must succeed. */
    suspend fun redirect(
        path: String,
        target: String,
        lifetime: String? = null,
        vararg headers: Pair<String, String>,
    ) {
        val response = changeRedirect("MKREDIRECTREF", path, target, lifetime, *headers)
        assertEquals(HttpStatusCode.Created, response.status, "MKREDIRECTREF $path to $target")
    }

    /** Creates a collection that is ordered, with empty files as its members. */
    suspend fun orderedCollection(path: String, vararg members: String, type: String = "DAV:custom") {
        assertEquals(201, status("MKCOL", path, "Ordering-Type" to type))
        for (member in members) assertEquals(201, status("PUT", "$path/$member", body = ""))
    }

    /** The URLs of a collection's members, in the order that PROPFIND returns them, relative to the collection. */
    suspend fun members(path: String): List<String> {
        val hrefs = propfind(path, "1").hrefs
        return hrefs.drop(1).map { it.removePrefix(hrefs.first()) }
    }

    /** The URI in the property, which must be defined. */
    suspend fun orderingType(path: String): String {
        val result = propfind(path, body = "<propfind xmlns='DAV:'><prop><ordering-type/></prop></propfind>")
        val property = result.properties(result.hrefs.single()).getValue(dav("ordering-type"))
        return property.childElements.single().also { assertEquals(dav("href"), it.qName) }.textContent
    }

    /** An ORDERPATCH whose body has this [content], in the `DAV:` namespace. */
    suspend fun orderpatch(path: String, content: String, vararg headers: Pair<String, String>): HttpResponse =
        send("ORDERPATCH", path, "<orderpatch xmlns='DAV:'>$content</orderpatch>") {
            headers.forEach { (name, value) -> this.headers[name] = value }
        }

    suspend fun resourceId(path: String): String {
        val result = propfind(path, body = "<propfind xmlns='DAV:'><prop><resource-id/></prop></propfind>")
        val property = result.properties(result.hrefs.single()).getValue(dav("resource-id"))
        val href = property.childElements.single()
        assertEquals(dav("href"), href.qName)
        return href.textContent
    }

    suspend fun text(path: String): String = send("GET", path).bodyAsText()

    suspend fun isMapped(path: String): Boolean = send("PROPFIND", path).status == HttpStatusCode.MultiStatus

    suspend fun multiStatus(response: HttpResponse): MultiStatus {
        assertEquals(HttpStatusCode.MultiStatus, response.status)
        return MultiStatus(parseXml(response.bodyAsBytes()))
    }
}

fun lockInfo(scope: String = "exclusive", owner: String = ""): String =
    "<D:lockinfo xmlns:D='DAV:'><D:lockscope><D:$scope/></D:lockscope>" +
        "<D:locktype><D:write/></D:locktype>$owner</D:lockinfo>"

/** An instruction in an ORDERPATCH. The [position] is XML, like `<first/>`. */
fun place(segment: String, position: String): String =
    "<order-member><segment>$segment</segment><position>$position</position></order-member>"

fun before(segment: String): String = "<before><segment>$segment</segment></before>"

fun after(segment: String): String = "<after><segment>$segment</segment></after>"

class ActiveLock(element: Element) {
    init {
        assertEquals(dav("activelock"), element.qName)
    }

    val scope: String = element.child(dav("lockscope"))!!.childElements.single().localName
    val type: String = element.child(dav("locktype"))!!.childElements.single().localName
    val depth: String = element.child(dav("depth"))!!.textContent
    val owner: Element? = element.child(dav("owner"))
    val seconds: Long = element.child(dav("timeout"))!!.textContent.removePrefix("Second-").toLong()
    val token: String = element.child(dav("locktoken"))!!.child(dav("href"))!!.textContent
    val root: String = element.child(dav("lockroot"))!!.child(dav("href"))!!.textContent
}

/**
 * The body of a 207. Whatever a test is about, it has to be as RFC 4918 demands:
 *
 * - [Section 8.3](https://www.rfc-editor.org/rfc/rfc4918.html#section-8.3): the URLs all have the same format
 * - [Section 14.22](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.22): a `propstat` has one `prop` and one
 *   `status`
 * - [Section 14.24](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.24): a `response` has either a `status` or
 *   at least one `propstat`, and no URL is there twice
 * - [Section 14.28](https://www.rfc-editor.org/rfc/rfc4918.html#section-14.28): a `status` is like the first line of an
 *   answer
 */
class MultiStatus(root: Element) {
    private val responses = root.childElements.filter { it.qName == dav("response") }
    val hrefs: List<String> = responses.map { it.child(dav("href"))!!.textContent }

    init {
        assertEquals(QName("DAV:", "multistatus"), root.qName)
        val all = responses.flatMap { it.childElements(dav("href")) }.map { it.textContent }
        assertEquals(all.distinct(), all)
        assertTrue(all.size == all.count { it.startsWith("/") } || all.none { it.startsWith("/") }, "$all")
        for (response in responses) {
            val results = response.childElements(dav("propstat"))
            assertEquals(if (results.isEmpty()) 1 else 0, response.childElements(dav("status")).size)
            for (result in results) assertEquals(1, result.childElements(dav("prop")).size)
            for (result in results.ifEmpty { listOf(response) }) {
                assertTrue(result.childElements(dav("status")).single().textContent.matches(statusLine))
            }
        }
    }

    private fun Element.childElements(name: QName) = childElements.filter { it.qName == name }

    private fun response(href: String) =
        assertNotNull(responses.find { it.child(dav("href"))!!.textContent == href }, "no response for $href in $hrefs")

    /** Where a response without properties says that the resource is. */
    fun location(href: String): String? =
        response(href).child(dav("location"))?.childElements?.single()?.also { assertEquals(dav("href"), it.qName) }
            ?.textContent

    /** The status of a response that has no properties. */
    fun status(href: String): String? = response(href).child(dav("status"))?.textContent

    /** The precondition code of a response that has no properties. */
    fun error(href: String): QName? = response(href).child(dav("error"))?.childElements?.single()?.qName

    private fun propstats(href: String, status: Int) =
        response(href).childElements.filter { it.qName == dav("propstat") }
            .filter { it.child(dav("status"))!!.textContent.startsWith("HTTP/1.1 $status ") }

    /** The precondition code reported for properties with [status]. */
    fun condition(href: String, status: Int): QName? =
        propstats(href, status).single().child(dav("error"))?.childElements?.single()?.qName

    /** The explanation, for people, of why properties have [status]. */
    fun description(href: String, status: Int): String? =
        propstats(href, status).single().child(dav("responsedescription"))?.textContent

    /** Property elements reported with [status]. */
    fun properties(href: String, status: Int = 200): Map<QName, Element> =
        propstats(href, status)
            .flatMap { it.child(dav("prop"))!!.childElements }
            .also { all -> assertEquals(all.size, all.distinctBy { it.qName }.size, "a property is repeated") }
            .associateBy { it.qName }

    fun value(href: String, name: String): String? = properties(href)[dav(name)]?.textContent

    private companion object {
        val statusLine = Regex("""HTTP/1\.1 [1-5]\d\d .+""")
    }
}

fun davName(name: String) = QName("DAV:", name)

/** A dataset on which a file can be found by several names. */
val namesRoot: Path = testRoot.resolve("names")

fun createTestDirectory(dataset: Path = testRoot): Path {
    check(Files.isWritable(testRoot)) {
        "Storage tests need a writable directory on ZFS. Set KDAV_TEST_ROOT; $testRoot is not usable"
    }
    return Files.createTempDirectory(dataset, "test-")
}

fun webDavTest(
    mount: String = "/",
    wrap: (ResourceStore) -> ResourceStore = { it },
    users: Collection<User> = emptyList(),
    user: (ApplicationCall) -> User? = { null },
    authentication: Authentication? = null,
    isSecure: Boolean = false,
    dataset: Path = testRoot,
    /** What to serve, given the empty directory. */
    root: (Path) -> Path = { it },
    test: suspend WebDavTestScope.() -> Unit,
) = withTestDirectory(dataset) { directory ->
    testApplication {
        val store = wrap(testStore(directory, root(directory)))
        routing {
            if (authentication == null) {
                webDav(store, mount, isSecure, users, user)
            } else {
                webDav(store, authentication, mount)
            }
        }
        val client = createClient {
            followRedirects = false
            expectSuccess = false
            install(hostHeader)
        }
        WebDavTestScope(client, directory).test()
    }
}

/** Every real client sends this header, but that of Ktor's test host does not. */
val hostHeader = createClientPlugin("Host") {
    onRequest { request, _ -> if ("Host" !in request.headers) request.headers["Host"] = "localhost" }
}

/** Runs a [test] with an empty directory on ZFS, and cleans up after it. */
fun withTestDirectory(dataset: Path = testRoot, test: (Path) -> Unit) {
    val directory = createTestDirectory(dataset)
    try {
        test(directory)
    } finally {
        deleteTestDirectory(directory)
    }
}

/** Deletes [directory] with its snapshots, even if a test has taken permissions away. */
fun deleteTestDirectory(directory: Path) {
    val directories = directory.toFile().walkTopDown().onEnter { it.setReadable(true) && it.setExecutable(true) }
    directories.filter { it.isDirectory }.forEach { it.setWritable(true) }
    directory.toFile().deleteRecursively()
    destroySnapshots(directory)
}

/** A store that knows only its own snapshots, so that tests can run at the same time. */
fun testStore(
    directory: Path,
    root: Path = directory,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    clock: InstantSource = InstantSource.system(),
): ZfsStore = ZfsStore(root, dispatcher, clock, Snapshots(snapshotPrefix(directory)))

fun snapshotPrefix(directory: Path): String = "kdav-${directory.fileName}-"

/** The names of the snapshots of [dataset] that the [testStore] for [directory] knows, in alphabetical order. */
fun snapshotsFor(directory: Path, dataset: Path = testRoot): List<String> =
    dataset.resolve(".zfs/snapshot").listDirectoryEntries("${snapshotPrefix(directory)}*").map { it.name }.sorted()

fun destroySnapshots(directory: Path) {
    for (dataset in listOf(testRoot, testRoot.resolve("quota"), namesRoot).filter { Files.isDirectory(it) }) {
        val names = snapshotsFor(directory, dataset)
        if (names.isNotEmpty()) zfs("destroy", "${Files.getFileStore(dataset).name()}@${names.joinToString(",")}")
    }
}

/** Makes a snapshot that does not come from kdav, and returns its name without the dataset. */
fun WebDavTestScope.snapshot(name: String): String {
    val label = snapshotPrefix(directory) + name
    zfs("snapshot", "${Files.getFileStore(directory).name()}@$label")
    return label
}

fun WebDavTestScope.destroySnapshot(label: String) =
    zfs("destroy", "${Files.getFileStore(directory).name()}@$label")

fun zfs(vararg arguments: String) {
    var output = ""
    repeat(10) {
        val process = ProcessBuilder("zfs", *arguments).redirectErrorStream(true).start()
        output = process.inputReader().use { it.readText() }
        if (process.waitFor() == 0) return
        if ("dataset is busy" !in output) fail(output)
        Thread.sleep(50) // sometimes it is, but not for long
    }
    fail(output)
}
