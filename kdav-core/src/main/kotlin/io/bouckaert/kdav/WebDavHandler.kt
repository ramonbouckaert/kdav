package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.TransferResult
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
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
private val COPY = HttpMethod("COPY")
private val MOVE = HttpMethod("MOVE")
private val MKCOL = HttpMethod("MKCOL")
private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)
private val collectionMethods = listOf(HttpMethod.Options, HttpMethod.Delete, PROPFIND, PROPPATCH, COPY, MOVE)

/** RFC 4918 section 18. Class 2 is locking. */
private const val COMPLIANCE_CLASSES = "1, 3"
private const val MAX_XML_BODY = 1024 * 1024L

internal class WebDavHandler(private val store: ResourceStore) {
    /** Methods with a working implementation. */
    private val methods: Map<HttpMethod, suspend (ApplicationCall, Target) -> Unit> = mapOf(
        HttpMethod.Options to ::options,
        HttpMethod.Get to ::get,
        HttpMethod.Head to ::get,
        HttpMethod.Put to ::put,
        HttpMethod.Delete to ::delete,
        MKCOL to ::mkcol,
        PROPFIND to ::propfind,
        PROPPATCH to ::proppatch,
        COPY to ::copy,
        MOVE to ::move,
    )

    suspend fun handle(call: ApplicationCall) {
        val method = methods[call.request.httpMethod] ?: return call.respond(HttpStatusCode.NotImplemented)
        try {
            val target = target(call)
            checkIfHeader(call, target)
            method(call, target)
        } catch (e: DavException) {
            call.respondError(e.status, e.condition)
        } catch (e: StoreException) {
            call.respondError(e.reason.status)
        }
    }

    private fun target(call: ApplicationCall): Target {
        val segments = call.parameters.getAll(RESOURCE_PARAMETER).orEmpty().filter { it.isNotEmpty() }
        val path = resourcePath(segments)
        val raw = call.request.path()
        val prefix = raw.split('/').filter { it.isNotEmpty() }.dropLast(segments.size)
        return Target(prefix.joinToString("") { "/$it" }, path, raw.endsWith('/'))
    }

    /** Fails early if the `If` header is false, and keeps it to be checked again right before any change. */
    private suspend fun checkIfHeader(call: ApplicationCall, target: Target) {
        val values = call.request.headers.getAll(HttpHeaders.If) ?: return
        val value = values.singleOrNull() ?: throw DavException(HttpStatusCode.BadRequest)
        val header = IfHeader.parse(value) { tag ->
            val tagged = target.resolve(tag, call.host)
            if (tagged?.path == target.path) {
                IfHeader.Subject.RequestUri
            } else {
                IfHeader.Subject.Other(tagged?.let { store.find(it.path) })
            }
        }
        call.attributes.put(IfHeader.KEY, header)
        if (!header.matches(store.find(target.path))) throw DavException(HttpStatusCode.PreconditionFailed)
    }

    /** The target, which must exist. A trailing slash is allowed only on collections. */
    private suspend fun find(target: Target): Resource =
        store.find(target.path)?.takeIf { it.isCollection || !target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)

    private suspend fun options(call: ApplicationCall, target: Target) {
        call.response.header(HttpHeaders.DAV, COMPLIANCE_CLASSES)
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
            call.checkPreconditions(current, isRead = true)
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
        val check = { resource: Resource? -> call.checkPreconditions(resource) }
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
        val failures = store.delete(target.path) { call.checkPreconditions(it) }
        if (failures.isEmpty()) call.respond(HttpStatusCode.NoContent) else call.respondFailures(target, failures)
    }

    private suspend fun copy(call: ApplicationCall, target: Target) {
        val recurse = when (call.request.headers[HttpHeaders.Depth]?.lowercase()) {
            null, "infinity" -> true
            "0" -> false
            else -> if (find(target).isCollection) throw DavException(HttpStatusCode.BadRequest) else true
        }
        transfer(call, target) { destination, check -> store.copy(target.path, destination, recurse, check) }
    }

    private suspend fun move(call: ApplicationCall, target: Target) {
        val depth = call.request.headers[HttpHeaders.Depth]
        if (depth != null && !depth.equals("infinity", ignoreCase = true) && find(target).isCollection) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        transfer(call, target) { destination, check -> store.move(target.path, destination, check) }
    }

    private suspend fun transfer(
        call: ApplicationCall,
        target: Target,
        transfer: suspend (ResourcePath, check: (Resource, Resource?) -> Unit) -> TransferResult,
    ) {
        val overwrite = when (call.request.headers[HttpHeaders.Overwrite]?.uppercase()) {
            null, "T" -> true
            "F" -> false
            else -> throw DavException(HttpStatusCode.BadRequest)
        }
        val reference = call.request.headers[HttpHeaders.Destination] ?: throw DavException(HttpStatusCode.BadRequest)
        val destination = target.resolve(reference, call.host) ?: throw DavException(HttpStatusCode.BadGateway)
        val isCollection = find(target).isCollection
        val result = transfer(destination.path) { source, replaced ->
            call.checkPreconditions(source)
            if (replaced != null && !overwrite) throw DavException(HttpStatusCode.PreconditionFailed)
            // A URL that ends in a slash can only name a collection.
            if (destination.hasTrailingSlash && !source.isCollection && replaced?.isCollection != true) {
                throw DavException(HttpStatusCode.Conflict)
            }
        }
        if (result.failures.isNotEmpty()) return call.respondFailures(destination, result.failures)
        if (result.created) {
            call.response.header(HttpHeaders.Location, destination.href(destination.path, isCollection))
        }
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
    }

    private suspend fun mkcol(call: ApplicationCall, target: Target) {
        val existing = store.find(target.path)
        if (existing != null) return call.methodNotAllowed(existing)
        if (!call.receiveChannel().readBuffer(1L).exhausted()) throw DavException(HttpStatusCode.UnsupportedMediaType)
        call.checkPreconditions(null)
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
        call.checkPreconditions(resource)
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
            call.checkPreconditions(current)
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

/** The host and port that the client used. HTTP/2 has no Host header. */
private val ApplicationCall.host: String
    get() = request.headers[HttpHeaders.Host] ?: request.origin.run { "$serverHost:$serverPort" }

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
        Reason.DifferentDataset -> HttpStatusCode.BadGateway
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

/** Reports a failure of [target] itself as the status of the response, and anything else in a multistatus. */
private suspend fun ApplicationCall.respondFailures(target: Target, failures: List<ResourceFailure>) {
    failures.singleOrNull()?.takeIf { it.path == target.path }?.let { throw StoreException(it.reason) }
    respondMultiStatus {
        for (failure in failures) {
            response(target.href(failure.path, failure.isCollection)) { status(failure.reason.status) }
        }
    }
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
