package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.encodeURLPathPart
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import javax.xml.namespace.QName

private val PROPFIND = HttpMethod("PROPFIND")
private val PROPPATCH = HttpMethod("PROPPATCH")
private val MKCOL = HttpMethod("MKCOL")
private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)
private val collectionMethods = listOf(HttpMethod.Options, HttpMethod.Delete, PROPFIND, PROPPATCH)
private const val MAX_XML_BODY = 1024 * 1024L

/** A request's target. [prefix] is the encoded URL path of the store's root, without a trailing slash. */
private class Target(val prefix: String, val path: ResourcePath, val hasTrailingSlash: Boolean) {
    val name: String get() = if (path.isRoot) "" else path.name

    fun href(path: ResourcePath, isCollection: Boolean): String = buildString {
        append(prefix)
        path.segments.forEach { append('/').append(it.encodeURLPathPart()) }
        if (isCollection) append('/')
    }
}

internal class WebDavHandler(private val store: ResourceStore) {
    /**
     * Methods with a working implementation. There is no DAV header yet: it is a compliance claim, and
     * RFC 4918 class 1 is not complete.
     */
    private val methods: Map<HttpMethod, suspend (ApplicationCall, Target) -> Unit> = mapOf(
        HttpMethod.Options to ::options,
        HttpMethod.Get to ::get,
        HttpMethod.Head to ::get,
        HttpMethod.Put to ::put,
        HttpMethod.Delete to ::delete,
        MKCOL to ::mkcol,
        PROPFIND to ::propfind,
        PROPPATCH to ::proppatch,
    )

    suspend fun handle(call: ApplicationCall) {
        val method = methods[call.request.httpMethod] ?: return call.respond(HttpStatusCode.NotImplemented)
        try {
            method(call, target(call))
        } catch (e: DavException) {
            call.respondError(e.status, e.condition)
        } catch (e: StoreException) {
            call.respondError(e.reason.status)
        }
    }

    private fun target(call: ApplicationCall): Target {
        val segments = call.parameters.getAll(RESOURCE_PARAMETER).orEmpty().filter { it.isNotEmpty() }
        val path = try {
            ResourcePath(segments)
        } catch (_: IllegalArgumentException) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val raw = call.request.path()
        val prefix = raw.split('/').filter { it.isNotEmpty() }.dropLast(segments.size)
        return Target(prefix.joinToString("") { "/$it" }, path, raw.endsWith('/'))
    }

    /** The target, which must exist. A trailing slash is allowed only on collections. */
    private suspend fun find(target: Target): Resource =
        store.find(target.path)?.takeIf { it.isCollection || !target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)

    private suspend fun options(call: ApplicationCall, target: Target) {
        call.allow(store.find(target.path))
        call.respond(HttpStatusCode.OK)
    }

    private suspend fun get(call: ApplicationCall, target: Target) {
        val resource = find(target)
        if (resource.isCollection) return call.methodNotAllowed(resource)

        val content = store.open(target.path)
        content.stream.use { stream ->
            val current = content.resource
            current.etag?.let { call.response.header(HttpHeaders.ETag, it) }
            call.response.header(HttpHeaders.LastModified, current.lastModified)
            checkPreconditions(call.request.headers, current, isRead = true)
            current.contentLanguage?.let { call.response.header(HttpHeaders.ContentLanguage, it) }
            val type = NamedResource(target.name, current).contentType
            if (call.request.httpMethod == HttpMethod.Head) {
                call.respond(object : OutgoingContent.NoContent() {
                    override val contentLength = current.length
                    override val contentType = type
                })
            } else {
                call.respondOutputStream(type, contentLength = current.length) { stream.copyTo(this) }
            }
        }
    }

    private suspend fun put(call: ApplicationCall, target: Target) {
        // Storing a fragment as if it were the whole would corrupt the resource (RFC 9110 section 14.5).
        if (HttpHeaders.ContentRange in call.request.headers) throw DavException(HttpStatusCode.BadRequest)
        val contentType = call.request.headers[HttpHeaders.ContentType]
        if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val contentLanguage = call.request.headers[HttpHeaders.ContentLanguage]
        if (contentLanguage != null && !isContentLanguage(contentLanguage)) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val existing = store.find(target.path)
        if (existing?.isCollection == true) return call.methodNotAllowed(existing)
        if (target.hasTrailingSlash) throw DavException(HttpStatusCode.Conflict)

        // Checked again when the upload is complete. Checking now saves a pointless upload.
        val check = { resource: Resource? -> checkPreconditions(call.request.headers, resource) }
        check(existing)
        val result = store.put(
            target.path,
            contentType,
            listOfNotNull(contentLanguage).associate { CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, it) },
            check,
        ) { sink ->
            val received = call.receiveChannel().copyTo(sink)
            val expected = call.request.contentLength()
            if (expected != null && received != expected) throw DavException(HttpStatusCode.BadRequest)
        }
        result.resource.etag?.let { call.response.header(HttpHeaders.ETag, it) }
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
    }

    private suspend fun delete(call: ApplicationCall, target: Target) {
        val depth = call.request.headers[HttpHeaders.Depth]
        if (find(target).isCollection && depth != null && !depth.equals("infinity", ignoreCase = true)) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val failures = store.delete(target.path) { checkPreconditions(call.request.headers, it) }
        val own = failures.singleOrNull()?.takeIf { it.path == target.path }
        when {
            failures.isEmpty() -> call.respond(HttpStatusCode.NoContent)
            own != null -> throw StoreException(own.reason)
            else -> call.respondMultiStatus {
                for (failure in failures) {
                    response(target.href(failure.path, false)) { status(failure.reason.status) }
                }
            }
        }
    }

    private suspend fun mkcol(call: ApplicationCall, target: Target) {
        val existing = store.find(target.path)
        if (existing != null) return call.methodNotAllowed(existing)
        if (!call.receiveChannel().readBuffer(1L).exhausted()) throw DavException(HttpStatusCode.UnsupportedMediaType)
        checkPreconditions(call.request.headers, null)
        store.createCollection(target.path)
        call.respond(HttpStatusCode.Created)
    }

    private suspend fun propfind(call: ApplicationCall, target: Target) {
        val depth = call.propfindDepth()
        val request = parsePropfind(call.receiveXml())
        val resource = find(target)
        // Listed before the response starts, so that a failure can still set the status.
        val members = if (resource.isCollection && depth > 0) store.members(target.path) else emptyList()
        call.contentLocation(target, resource)

        call.respondMultiStatus {
            fun write(path: ResourcePath, named: NamedResource) =
                response(target.href(path, named.resource.isCollection)) { properties(request, named) }

            write(target.path, NamedResource(target.name, resource))
            walk(target.path, members, recurse = depth > 1) { path, member ->
                write(path, NamedResource(member.name, member.resource))
            }
        }
    }

    private suspend fun proppatch(call: ApplicationCall, target: Target) {
        val changes = parseProppatch(call.receiveXml())
        val resource = find(target)
        checkPreconditions(call.request.headers, resource)
        val refusals = changes.mapNotNull { change -> change.refusal()?.let { change.name to it } }.toMap()
            .ifEmpty { update(call, target, changes) }
        call.contentLocation(target, resource)
        call.respondMultiStatus {
            response(target.href(target.path, resource.isCollection)) { outcome(changes, refusals) }
        }
    }

    /** Makes all of [changes] or none of them, returning why if they could not be stored. */
    private suspend fun update(
        call: ApplicationCall,
        target: Target,
        changes: List<PropertyChange>,
    ): Map<QName, Refusal> = try {
        store.updateProperties(target.path) { current ->
            checkPreconditions(call.request.headers, current)
            current.properties.after(changes)
        }
        emptyMap()
    } catch (e: StoreException) {
        if (e.reason == Reason.NotFound) throw e
        changes.associate { it.name to Refusal(e.reason.status) }
    }

    /** Visits [members] of [parent], and with [recurse] everything beneath them, parents first. */
    private suspend fun walk(
        parent: ResourcePath,
        members: List<Member>,
        recurse: Boolean,
        visit: (ResourcePath, Member) -> Unit,
    ) {
        // An explicit stack, because the tree can be deeper than the call stack allows.
        val pending = ArrayDeque(members.map { parent / it.name to it })
        while (pending.isNotEmpty()) {
            val (path, member) = pending.removeFirst()
            visit(path, member)
            if (recurse && member.resource.isCollection) {
                pending.addAll(0, membersIfReadable(path).map { path / it.name to it })
            }
        }
    }

    private suspend fun membersIfReadable(path: ResourcePath): List<Member> = try {
        store.members(path)
    } catch (_: StoreException) {
        emptyList() // unreadable, or deleted since it was listed
    }
}

private fun ApplicationCall.propfindDepth(): Int = when (request.headers[HttpHeaders.Depth]?.lowercase()) {
    "0" -> 0
    "1" -> 1
    "infinity", null -> Int.MAX_VALUE
    else -> throw DavException(HttpStatusCode.BadRequest)
}

private val Reason.status: HttpStatusCode
    get() = when (this) {
        Reason.NotFound -> HttpStatusCode.NotFound
        Reason.ParentNotFound -> HttpStatusCode.Conflict
        Reason.AlreadyExists, Reason.IsCollection -> HttpStatusCode.MethodNotAllowed
        Reason.Forbidden -> HttpStatusCode.Forbidden
        Reason.NameTooLong -> HttpStatusCode.RequestURITooLong
        Reason.InsufficientStorage -> HttpStatusCode.InsufficientStorage
    }

private fun ApplicationCall.allow(resource: Resource?) {
    val methods = when {
        resource == null -> listOf(HttpMethod.Options, HttpMethod.Put, MKCOL)
        resource.isCollection -> collectionMethods
        else -> collectionMethods + listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Put)
    }
    response.header(HttpHeaders.Allow, methods.joinToString { it.value })
}

private suspend fun ApplicationCall.methodNotAllowed(resource: Resource) {
    allow(resource)
    respond(HttpStatusCode.MethodNotAllowed)
}

private suspend fun ApplicationCall.respondError(status: HttpStatusCode, condition: String? = null) {
    if (condition == null) return respond(status)
    val body = buildString { XmlWriter(this).document("error") { element(dav(condition)) } }
    respondBytes(body.toByteArray(), xmlContentType, status)
}

private suspend fun ApplicationCall.respondMultiStatus(content: suspend XmlWriter.() -> Unit) =
    respondOutputStream(xmlContentType, HttpStatusCode.MultiStatus) {
        val writer = bufferedWriter()
        XmlWriter(writer).document("multistatus") { content() }
        writer.flush()
    }

/** Gives the proper URL of a collection that was addressed without its trailing slash. */
private fun ApplicationCall.contentLocation(target: Target, resource: Resource) {
    if (resource.isCollection && !target.hasTrailingSlash) {
        response.header(HttpHeaders.ContentLocation, target.href(target.path, true))
    }
}

private suspend fun ApplicationCall.receiveXml(): ByteArray {
    val body = receiveChannel().readBuffer(MAX_XML_BODY + 1).readByteArray()
    if (body.size > MAX_XML_BODY) throw DavException(HttpStatusCode.PayloadTooLarge)
    return body
}
