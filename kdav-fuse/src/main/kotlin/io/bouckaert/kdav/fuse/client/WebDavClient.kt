package io.bouckaert.kdav.fuse.client

import io.bouckaert.kdav.compression.Coding
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.URI
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublisher
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.net.http.HttpResponse.BodySubscriber
import java.net.http.HttpResponse.BodySubscribers
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CompletableFuture
import javax.xml.namespace.QName

/**
 * Asks a server for what is in the folder at [root], and changes it. If the server refuses anything, that is a
 * [StatusException].
 *
 * If it [isVanilla], this only uses what RFCs define, and the `PATCH` of SabreDAV, whatever else the server can do. No
 * RFC has a way to say when a file was modified, or whether it can be executed.
 */
internal class WebDavClient(
    root: URI,
    login: Login? = null,
    private val patience: Duration = PATIENCE,
    codings: List<Coding> = Coding.available,
    val isVanilla: Boolean = false,
) : AutoCloseable {
    private val urls = ResourceUrls(root)
    private val codings = ServerCodings(codings)
    private val http = Http(login, isSecure = root.scheme == "https", patience)

    /** Whether the server has said that it knows [MODIFIED]. */
    @Volatile
    private var hasExactTimes = false

    /** Whether the server knows [ANCESTORS] and [LISTS]. */
    @Volatile
    var hasLists = false
        private set

    /**
     * Finds out what the server can do, which is how files get compressed from then on. Returns whether it can change a
     * part of a file. kdav always can, and there is no other way to write one.
     */
    fun learnFeatures(): Boolean {
        val headers = send(request("OPTIONS", "/", isFolder = true), isRepeatable = true).headers()
        codings.learn(headers, hasOwnUnits = !isVanilla)
        val classes = headers.list("DAV")
        hasExactTimes = !isVanilla && EXACT_TIMES in classes
        hasLists = !isVanilla && MORE_LISTS in classes
        return PARTIAL_UPDATE in classes
    }

    fun find(path: String): Attributes =
        attributes(path, propfind(path, properties()) ?: throw StatusException(Status.NOT_FOUND, "PROPFIND $path"))

    /**
     * The names of what to ask for. The time is there twice, because the server can be replaced by one that knows only
     * the first.
     */
    private fun properties() = PROPERTIES + (if (isVanilla) "" else EXECUTABLE.element()) +
        if (hasExactTimes) MODIFIED.element() else ""

    /**
     * Calls [found] with everything in the folder at [path] while it arrives. The folder itself mostly comes first, and
     * has an empty name.
     */
    fun list(path: String, found: (name: String, attributes: Attributes) -> Unit) =
        propfind(path, depth = 1, properties()) { href, properties ->
            val name = if (urls.isAt(path, href)) "" else urls.nameIn(path, href)
            if (name != null) found(name, attributes(pathIn(path, name), properties))
        }

    /**
     * Like [list], but also tells the [receiver] what is on the way to the folder, how much room there is, and what is
     * in [more] folders. Only a server that [hasLists] can do that.
     */
    fun lists(path: String, more: MoreLists?, receiver: ListsReceiver) {
        var hasEnded = false
        val request = propfindRequest(path, depth = 1, properties(), ancestors(path) + more?.element().orEmpty())
        read(request.setHeader("Accept-Encoding", codings.accepted)) { answer ->
            readLists(
                answer,
                found = { href, properties -> receive(path, href, properties, receiver) },
                end = {
                    hasEnded = true
                    receiver.end()
                },
                list = { content -> receive(content, receiver) },
            )
        }
        // This is an older server than the one that was there at the start.
        if (more != null && !hasEnded) hasLists = false
    }

    private fun ancestors(path: String): String =
        if (path == "/") "" else ANCESTORS.element("<prop xmlns=\"DAV:\">${properties()}$QUOTA</prop>")

    private fun MoreLists.element(): String {
        val hrefs = folders.joinToString("") { "<href xmlns=\"DAV:\">${urls.of(it, isFolder = true).rawPath}</href>" }
        val depth = if (isDeep) "infinity" else "1"
        return LISTS.element(hrefs, " files=\"$maxFiles\" depth=\"$depth\"")
    }

    private fun receive(path: String, href: String, properties: Properties, receiver: ListsReceiver) {
        val ancestor = urls.ancestorAt(path, href)
        if (ancestor != null) {
            return receiver.ancestor(ancestor, attributes(ancestor, properties), quotaIn(properties))
        }
        val name = if (urls.isAt(path, href)) "" else urls.nameIn(path, href) ?: return
        receiver.found(name, attributes(pathIn(path, name), properties))
    }

    /**
     * The server says about the folder itself first, and then about what is in it. If anything is not as it should be,
     * this does not count, because something would be missing.
     */
    private fun receive(content: List<Pair<String, Properties>>, receiver: ListsReceiver) {
        val (href, folder) = content.firstOrNull() ?: return
        val path = urls.pathOf(href) ?: return
        val members = content.drop(1).mapNotNull { (href, properties) ->
            urls.nameIn(path, href)?.let { it to attributes(pathIn(path, it), properties) }
        }
        if (!folder.isFolder || members.size < content.size - 1) return
        receiver.list(path, listOf("" to attributes(path, folder)) + members)
    }

    /** Null if the server does not say. */
    fun quota(): Quota? = quotaIn(propfind("/", QUOTA))

    /** Like [quota], but does not wait. It is not tried again if anything goes wrong. */
    fun startQuota(): CompletableFuture<Quota?> = startPropfind("/", QUOTA).thenApply(::quotaIn)

    private fun quotaIn(answer: Properties?): Quota? =
        answer?.available?.let { Quota(available = it, used = answer.used ?: 0) }

    /**
     * Reads a part of a file into the rest of [memory], from the version [etag] unless that is null. There are fewer
     * bytes than fit only at the end of the file.
     */
    fun read(path: String, etag: String?, offset: Long, memory: ByteBuffer): Part {
        val free = memory.slice()
        var version = etag
        while (true) {
            val part = readSome(path, version, offset + free.position(), free)
            free.position(free.position() + part.length)
            if (part.isEnd || !free.hasRemaining()) return Part(free.position(), part.etag, part.isEnd)
            // The server may send less than what was asked for. The rest has to be from the same version.
            version = version ?: part.etag ?: throw IOException("The server does not say from which version a part is")
        }
    }

    private fun readSome(path: String, etag: String?, offset: Long, memory: ByteBuffer): Part = codings.use {
        val coding = codings.ofParts
        Reception(offset, memory, coding).use {
            part(http.send(rangeRequest(path, etag, offset, memory, coding), it, isRepeatable = true), etag, coding)
        }
    }

    /** Like [read], but does not wait. If the server sends less than what was asked for, there is no more than that. */
    fun startReading(path: String, etag: String?, offset: Long, memory: ByteBuffer): Fetch {
        val coding = codings.ofParts
        val reception = Reception(offset, memory, coding)
        val request = rangeRequest(path, etag, offset, memory, coding)
        return Fetch(http.start(request, reception), reception) { part(it, etag, coding) }
    }

    /**
     * Asks for the attributes of a file and as much of its start as fits into [memory], both with one request, and does
     * not wait. Null if there is no such answer, for whatever reason: [find] then says what there is. The server does
     * not say here whether the file can be executed.
     */
    fun startOpening(path: String, memory: ByteBuffer): CompletableFuture<Opening?> {
        val coding = codings.ofParts
        val request = rangeRequest(path, etag = null, offset = 0, memory, coding)
        return http.start(request, Reception(0, memory, coding)).handle { response, _ ->
            response?.let { opening(it, memory, coding) }
        }
    }

    private fun opening(response: HttpResponse<Int>, memory: ByteBuffer, coding: Coding?): Opening? {
        if (response.statusCode() != Status.PARTIAL_CONTENT) return null
        val attributes = Attributes(
            size = ContentRange.parse(response.header("Content-Range"), coding)?.size ?: return null,
            modified = response.version.modified ?: return null,
            etag = response.etag ?: return null,
        )
        return Opening(attributes, memory.slice(0, response.body()))
    }

    private fun rangeRequest(
        path: String,
        etag: String?,
        offset: Long,
        memory: ByteBuffer,
        coding: Coding?,
    ): HttpRequest.Builder {
        val range = "${ContentRange.unit(coding)}=$offset-${offset + memory.remaining() - 1}"
        val request = request("GET", path).header("Range", range)
        return if (etag == null) request else request.header("If-Match", etag)
    }

    /** What has arrived, if that is from the version [etag] or if that is null. It was asked for with this [coding]. */
    private fun part(response: HttpResponse<Int>, etag: String?, coding: Coding?): Part {
        // After the end, or if the file is empty, there is nothing.
        if (response.statusCode() == Status.AFTER_END) return Part(0, etag, isEnd = true)
        response.check()
        if (response.statusCode() != Status.PARTIAL_CONTENT) return Part(0, response.etag, isEnd = true)
        // A cache on the way may not know If-Match. Parts of different versions must not be put together.
        if (etag != null && response.etag != etag) {
            throw StatusException(Status.CONDITION_FAILED, response.request().toString())
        }
        val range = ContentRange.parse(response.header("Content-Range"), coding)
        return Part(response.body(), response.etag, isEnd = range?.isEnd == true, range?.size)
    }

    /** Creates an empty file, but only if there is nothing yet. */
    fun create(path: String): Attributes = send(request("PUT", path).header("If-None-Match", "*")).attributesOfNew

    /** Those of something that the server has just made, which has nothing in it. */
    private val HttpResponse<*>.attributesOfNew: Attributes
        get() {
            val now = parseDate(header("Date")) ?: Instant.now().truncatedTo(ChronoUnit.SECONDS)
            return Attributes(modified = version.modified ?: now, etag = etag)
        }

    private val HttpResponse<*>.version: Version
        get() {
            // If the server is newer than at the start, its lists are still without exact times. Both have to agree.
            val exactly = if (hasExactTimes) parseExactDate(header(EXACT_TIME)) else null
            return Version(etag, exactly ?: parseDate(header("Last-Modified")), isExact = exactly != null)
        }

    /**
     * Writes the rest of [content] at a [place] in a file that exists, if that is still the version [etag] or if that
     * is null. Returns the new version. The content is only compressed if there is [memory] for that. The file gets the
     * time [modified] only if the server can do that with the same request, and then the new version has it too.
     */
    fun write(
        path: String,
        place: Place,
        content: ByteBuffer,
        etag: String?,
        memory: ByteBuffer? = null,
        modified: Instant? = null,
    ): Version =
        codings.use { coding ->
            val encoded = if (memory == null) null else coding?.compress(content, memory)
            val range = when (place) {
                is Place.At -> "bytes=${place.offset}-"
                is Place.End -> "append"
            }
            val request = request("PATCH", path, MemoryBody(encoded ?: content))
                .header("Content-Type", "application/x-$PARTIAL_UPDATE")
                .header("X-Update-Range", range)
                .header("If-Match", etag ?: "*")
            if (encoded != null) request.header("Content-Encoding", coding?.label)
            if (modified != null && hasExactTimes) request.header(EXACT_TIME, "$modified")
            // The same content at the same place can be written twice. At the end, it would be there twice.
            send(request, isRepeatable = place is Place.At).version
        }

    /** Leaves nothing in a file. The server does not say whether that can still be executed. */
    fun clear(path: String): Attributes =
        send(request("PUT", path).header("If-Match", "*"), isRepeatable = true).attributesOfNew

    /** Leaves only the first [size] bytes of the version [etag] of a file. Returns the new version. */
    fun shorten(path: String, size: Long, etag: String): Version = codings.use { coding ->
        // The server has no request for this, so what is left has to come here and go back.
        val content = StartOfFile(size, coding) { offset, memory ->
            startReading(path, etag, offset, memory).part.thenAccept {
                if (it.length < memory.remaining()) throw IOException("Not all of the file has arrived")
            }
        }
        val request = request("PUT", path, content).header("If-Match", etag)
        if (coding != null) request.header("Content-Encoding", coding.label)
        try {
            send(request, extraTime = Duration.ofSeconds(size / SLOWEST)).version
        } catch (e: IOException) {
            // That of reading, which the client puts inside its own.
            throw e.cause as? StatusException ?: e.cause as? UnitRefusedException ?: e
        }
    }

    /**
     * Sets when a file was modified, if it is still the version [etag] or if that is null. The server knows the time
     * itself for folders, and refuses this. Returns the new version, or nothing if the server is old.
     */
    fun setModified(path: String, time: Instant, etag: String? = null): Version {
        if (hasExactTimes) {
            val next = change(path, MODIFIED.element("$time"), etag)
            if (next.isExact) return next
            // This is an older server than the one that was there at the start. It keeps any property that it does not
            // know, but that does nothing.
            hasExactTimes = false
        }
        return change(path, "<lastmodified>${time.epochSecond}</lastmodified>", etag)
    }

    /** Returns the version that the file has then, which is mostly the same, or nothing if the server is old. */
    fun setExecutable(path: String, isExecutable: Boolean): Version =
        change(path, EXECUTABLE.element(if (isExecutable) "T" else "F"))

    private fun change(path: String, property: String, etag: String? = null): Version {
        val body = "<propertyupdate xmlns=\"DAV:\"><set><prop>$property</prop></set></propertyupdate>"
        val request = xmlRequest("PROPPATCH", path, body).header("Prefer", "return=minimal")
        if (etag != null) request.header("If-Match", etag)
        // If only the answer to the first one was lost, the second one finds another version and is refused.
        return send(request, isRepeatable = true).version
    }

    fun createFolder(path: String): Attributes =
        send(request("MKCOL", path, isFolder = true)).attributesOfNew.copy(isFolder = true, etag = null)

    /** Creates a link, or answers false if the server cannot have one to this [target]. */
    fun createLink(path: String, target: String): Boolean {
        val href = urls.linkReference(target) ?: return false
        val body = "<mkredirectref xmlns=\"DAV:\"><reftarget><href>$href</href></reftarget></mkredirectref>"
        send(xmlRequest("MKREDIRECTREF", path, body))
        return true
    }

    /** Deletes a file or a link. If it has become a folder, the server refuses to do this. */
    fun delete(path: String) {
        send(request("DELETE", path).header("Depth", "0"))
    }

    /**
     * Deletes a folder with all that is in it, unless that has changed since the time [modified]. Older servers do not
     * notice a change in the same second. Newer ones have a header for the exact time, and then ignore the other one.
     */
    fun deleteFolder(path: String, modified: Instant) {
        val request = request("DELETE", path, isFolder = true).header("If-Unmodified-Since", formatDate(modified))
        if (hasExactTimes) request.header(EXACTLY_UNMODIFIED, "$modified")
        send(request)
    }

    /** Moves something. If there is a file with the ETag [replaced] at [to], this replaces it, but nothing else. */
    fun move(from: String, to: String, isFolder: Boolean, replaced: String? = null) {
        // Without the host, because a proxy can change the one that the server sees, and then a whole URL would be on
        // another server.
        val destination = urls.of(to, isFolder).rawPath
        val request = request("MOVE", from, isFolder = isFolder).header("Destination", destination)
        if (replaced == null) request.header("Overwrite", "F")
        // A proxy that does not know WebDAV must not answer this by itself (RFC 4918 section 10.4.5).
        else request.header("If", "<$destination> ([$replaced])").header("Cache-Control", "no-cache")
        send(request)
    }

    /** Asks for these [properties], and for [more] that only kdav knows. */
    private fun propfindRequest(path: String, depth: Int, properties: String, more: String = ""): HttpRequest.Builder {
        val body = "<propfind xmlns=\"DAV:\"><prop>$properties</prop>$more</propfind>"
        // Before the first answer, nobody knows whether something else is a folder.
        return xmlRequest("PROPFIND", path, body, isFolder = depth > 0 || path == "/")
            .header("Depth", "$depth")
            .header("Prefer", "return=minimal")
    }

    /** Asks for [properties] of only what is at [path]. Null if the answer has nothing in it. */
    private fun propfind(path: String, properties: String): Properties? {
        var answer: Properties? = null
        propfind(path, depth = 0, properties) { _, found -> answer = found }
        return answer
    }

    /** Like [propfind], but does not wait. */
    private fun startPropfind(path: String, properties: String): CompletableFuture<Properties?> =
        http.start(propfindRequest(path, depth = 0, properties), shortAnswer()).thenApply {
            it.check()
            var answer: Properties? = null
            readProperties(it.body().inputStream()) { _, found -> answer = found }
            answer
        }

    private fun propfind(path: String, depth: Int, properties: String, found: (String, Properties) -> Unit) {
        val request = propfindRequest(path, depth, properties)
        // For a folder with many files, this is by far the most that is sent. For one file, it is next to nothing.
        if (depth > 0) request.setHeader("Accept-Encoding", codings.accepted)
        read(request) { readProperties(it, found) }
    }

    /** Has [read] read the answer to a [request] while it arrives. */
    private fun read(request: HttpRequest.Builder, read: (InputStream) -> Unit) {
        val response = http.send(request, stream(), isRepeatable = true)
        response.body().use {
            response.check()
            read(it)
        }
    }

    private fun attributes(path: String, properties: Properties): Attributes {
        val target = properties.target?.let { urls.linkTarget(path, it) }
        return Attributes(
            isFolder = properties.isFolder,
            target = target,
            size = target?.toByteArray()?.size?.toLong() ?: properties.size ?: 0,
            modified = properties.modified ?: Instant.EPOCH,
            etag = properties.etag?.takeIfStrong(),
            isExecutable = properties.isExecutable,
        )
    }

    private fun request(
        method: String,
        path: String,
        body: BodyPublisher = BodyPublishers.noBody(),
        isFolder: Boolean = false,
    ): HttpRequest.Builder = HttpRequest.newBuilder(urls.of(path, isFolder))
        .method(method, body)
        // Otherwise, the server would not let us see links, but send us to where they lead.
        .header("Apply-To-Redirect-Ref", "T")
        .header("User-Agent", "kdav-fuse")
        // Without this, the server could send anything (RFC 9110 section 12.5.3).
        .header("Accept-Encoding", ServerCodings.NOT_ENCODED)

    private fun xmlRequest(method: String, path: String, body: String, isFolder: Boolean = false) =
        request(method, path, BodyPublishers.ofString(body), isFolder).header("Content-Type", "application/xml")

    /** What comes with a failure is read and forgotten, because otherwise the connection could not be used again. */
    private fun stream() = HttpResponse.BodyHandler<InputStream> { response ->
        if (response.statusCode() in Status.SUCCESS) decoded(AnswerStream(patience), response.headers())
        else BodySubscribers.replacing(InputStream.nullInputStream())
    }

    private fun decoded(stream: AnswerStream, headers: HttpHeaders): BodySubscriber<InputStream> =
        if (headers.codings.isEmpty()) stream else BodySubscribers.mapping(stream) { decoded(it, headers) }

    private fun decoded(stream: InputStream, headers: HttpHeaders): InputStream {
        val names = headers.codings.ifEmpty { return stream }
        val coding = names.singleOrNull()?.let { Coding.find(it) }
        return if (coding != null) DecodingStream(stream, coding)
        else stream.use { throw ProtocolException("The server has compressed the answer in an unknown way: $names") }
    }

    /** Sends a [request] whose answer has little in it. */
    private fun send(
        request: HttpRequest.Builder,
        isRepeatable: Boolean = false,
        extraTime: Duration = Duration.ZERO,
    ): HttpResponse<ByteArray> {
        val response = http.send(request, shortAnswer(), isRepeatable, extraTime)
        response.check()
        if (response.statusCode() == Status.MULTI_STATUS) {
            if (response.headers().codings.isNotEmpty()) throw ProtocolException("The server has compressed the answer")
            // This means nothing by itself. Mostly, something has gone wrong.
            val statuses = readStatuses(response.body().inputStream()).ifEmpty { throw IOException("No status") }
            statuses.find { it !in Status.SUCCESS }?.let { throw StatusException(it, response.request().toString()) }
        }
        return response
    }

    private fun HttpResponse<*>.check() {
        if (statusCode() !in Status.SUCCESS) throw StatusException(statusCode(), request().toString())
    }

    /** The value of the header with this [name], or nothing if there is none. */
    private fun HttpResponse<*>.header(name: String): String = headers().firstValue(name).orElse("")

    private val HttpResponse<*>.etag: String? get() = headers().firstValue("ETag").orElse(null)?.takeIfStrong()

    /**
     * This computer is going to sleep. Whoever waits for the server gets an error at once, and so does everybody else
     * until [resume], mostly a [PausedException].
     */
    fun pause() = http.pause()

    /** This computer is awake again. */
    fun resume() = http.resume()

    override fun close() = http.close()

    private companion object {
        val PATIENCE: Duration = Duration.ofMinutes(1)

        /** How many bytes a connection has to manage in a second, so that a large request is not given up. */
        const val SLOWEST = 100_000L

        /** In bytes, for what should be nothing or the reason why something has failed. */
        const val MAX_ANSWER = 1L shl 20

        const val PARTIAL_UPDATE = "sabredav-partialupdate"

        /** By this name, a server says that it knows [MODIFIED]. */
        const val EXACT_TIMES = "<https://bouckaert.io/kdav/modified>"

        /** By this one, it says that it knows [ANCESTORS] and [LISTS]. */
        const val MORE_LISTS = "<https://bouckaert.io/kdav/lists>"

        /** The header that is the same as [MODIFIED]. */
        const val EXACT_TIME = "X-KDAV-Mtime"

        /** The same as `If-Unmodified-Since`, but with an exact time. */
        const val EXACTLY_UNMODIFIED = "X-KDAV-If-Unmodified-Since"

        const val PROPERTIES = "<resourcetype/><getcontentlength/><getlastmodified/><getetag/><reftarget/>"
        const val QUOTA = "<quota-available-bytes/><quota-used-bytes/>"

        fun shortAnswer(): HttpResponse.BodyHandler<ByteArray> =
            BodyHandlers.limiting(BodyHandlers.ofByteArray(), MAX_ANSWER)

        fun QName.element() = "<$localPart xmlns=\"$namespaceURI\"/>"

        fun QName.element(content: String, attributes: String = "") =
            "<$localPart xmlns=\"$namespaceURI\"$attributes>$content</$localPart>"
    }
}
