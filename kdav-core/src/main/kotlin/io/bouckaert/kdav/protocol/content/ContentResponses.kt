package io.bouckaert.kdav.protocol.content

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.compression.Coding
import io.bouckaert.kdav.protocol.access.privilege.isDenied
import io.bouckaert.kdav.protocol.compression.AnswerBody
import io.bouckaert.kdav.protocol.compression.WrittenContent
import io.bouckaert.kdav.protocol.compression.isWorthCompressing
import io.bouckaert.kdav.protocol.compression.negotiateCoding
import io.bouckaert.kdav.protocol.compression.withCoding
import io.bouckaert.kdav.protocol.condition.checkPreconditionsOfRead
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.REPRESENTATION
import io.bouckaert.kdav.protocol.http.RangeUnit
import io.bouckaert.kdav.protocol.http.parseRange
import io.bouckaert.kdav.protocol.http.preferences
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.http.respondHead
import io.bouckaert.kdav.protocol.property.file.KDAV_MTIME
import io.bouckaert.kdav.protocol.resource.contentLanguage
import io.bouckaert.kdav.protocol.resource.contentTypeAt
import io.bouckaert.kdav.protocol.resource.lastModified
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.utils.io.discard
import java.io.EOFException

private const val MAX_DISCARDED_BODY = 1024 * 1024L

/** Answers a GET or HEAD for the target, which is a file. */
internal suspend fun Exchange.sendContent() {
    val content = store.open(target.path)
    content.stream.use {
        val part = call.part(content.resource)
        val isResumed = part != null && HttpHeaders.IfRange in call.request.headers
        // A part is always one of the file as it is.
        val coding = call.negotiateCoding(target.path, content.resource).takeIf { part == null }
        call.validators(content.resource, coding, isResumed)
        call.checkPreconditionsOfRead(content.resource, coding)
        // Those of kdav are only in the answer to OPTIONS, because some clients understand only this.
        call.response.header(HttpHeaders.AcceptRanges, RangeUnit.bytes.name)
        if (part == null) call.respondContent(HttpStatusCode.OK, target.path, content, coding)
        else call.respondPart(part, target.path, content, isResumed)
    }
}

/**
 * Answers a request that was not a GET as if it were one for [target], if the client prefers that (RFC
 * 8144 section 3). Returns false if there is nothing to send, or if another client has already replaced
 * the [expected] resource, because the client would take that for the result of its own request.
 */
internal suspend fun Exchange.respondRepresentation(
    target: Target,
    status: HttpStatusCode,
    expected: Resource? = null,
): Boolean {
    if (!call.preferences.wantsRepresentation || user.isDenied(Privilege.Read)) return false
    // Many clients read nothing until they have sent everything. Sending them a large file before then would
    // leave both sides waiting, so a long upload that has been refused gets only the status.
    if (call.request.receiveChannel().discard(MAX_DISCARDED_BODY + 1) > MAX_DISCARDED_BODY) return false
    val content = try {
        store.open(target.path)
    } catch (_: StoreException) {
        return false // a collection, or there is nothing there
    }
    content.stream.use {
        if (content.resource.redirect != null) return false
        if (expected != null && expected.etag != content.resource.etag) return false
        call.preferencesApplied(REPRESENTATION)
        call.response.header(HttpHeaders.ContentLocation, urls.href(target.path, false))
        val coding = call.negotiateCoding(target.path, content.resource)
        call.validators(content.resource, coding)
        call.respondContent(status, target.path, content, coding)
    }
    return true
}

/**
 * Reports that this [resource] is now at [target], where there was nothing if it [isNew]. If the request itself
 * [hasContent] for it, the answer has the ETag of that, and when it was modified.
 */
internal suspend fun Exchange.respondStored(
    target: Target,
    resource: Resource?,
    isNew: Boolean,
    hasContent: Boolean = true,
) {
    if (respondRepresentation(target, if (isNew) HttpStatusCode.Created else HttpStatusCode.OK, resource)) return
    if (hasContent) resource?.let { call.validators(it, coding = null) }
    call.respond(if (isNew) HttpStatusCode.Created else HttpStatusCode.NoContent)
}

/** How to compress the content of the [resource] at [path], if at all. */
private fun ApplicationCall.negotiateCoding(path: ResourcePath, resource: Resource): Coding? =
    negotiateCoding(resource.contentTypeAt(path), resource.length, resource.etag)

/**
 * Says exactly when this [resource] was modified. This is wherever there is `Last-Modified`, and in the answer to
 * MKCOL. A client that shows exact times would otherwise have to ask for the new one after each change.
 */
internal fun ApplicationCall.exactlyModified(resource: Resource) =
    response.header(KDAV_MTIME, resource.modified.toString())

/** With [isResumed], the client has the rest of the file and its headers, and needs only the entity tag. */
internal fun ApplicationCall.validators(resource: Resource, coding: Coding?, isResumed: Boolean = false) {
    resource.etag?.let { response.header(HttpHeaders.ETag, it.withCoding(coding)) }
    if (isResumed) return
    response.header(HttpHeaders.LastModified, resource.lastModified)
    exactlyModified(resource)
}

/**
 * Keeps a file from doing anything in a browser with the login of whoever looks at it. It has the same origin as the
 * page for a folder, so a script in it could otherwise change whatever that user can. In a sandbox it still runs, but
 * with an origin of its own. Never add `allow-same-origin`, which takes that away again.
 */
private fun ApplicationCall.restrictFile() {
    response.header("X-Content-Type-Options", "nosniff") // or a text could be taken for a script
    response.header("Content-Security-Policy", "sandbox allow-scripts")
}

/** Sends [content], compressed with [coding] if that is not null, or for a HEAD request only what describes it. */
private suspend fun ApplicationCall.respondContent(
    status: HttpStatusCode,
    path: ResourcePath,
    content: Content,
    coding: Coding?,
) {
    val resource = content.resource
    resource.contentLanguage?.let { response.header(HttpHeaders.ContentLanguage, it) }
    val type = resource.contentTypeAt(path)
    restrictFile()
    if (request.httpMethod == HttpMethod.Head) {
        respondHead(status, type, resource.length, coding)
    } else {
        val body = WrittenContent(type, status, coding, resource.length) {
            write(content, 0..<resource.length, isCompressed = coding != null)
        }
        respond(body.prepared())
    }
}

/** A part of a file that a client wants, and how. */
private class RequestedPart(val range: LongRange, val unit: RangeUnit)

/** The part of the file that a GET asks for. Null for all of it. */
private fun ApplicationCall.part(resource: Resource): RequestedPart? {
    if (request.httpMethod != HttpMethod.Get) return null
    val header = request.headers.getAll(HttpHeaders.Range)?.singleOrNull() ?: return null
    // This can also be a date. But a file can change twice in one second, so that would not be reliable enough
    // (RFC 9110 section 13.1.5).
    val validator = request.headers[HttpHeaders.IfRange]
    if (validator != null && (validator != resource.etag || validator.startsWith("W/"))) return null
    val unit = RangeUnit.of(header) ?: return null
    return parseRange(header, resource.length)?.let { RequestedPart(it, unit) }
}

/** Sends only this [part] of the [content], or 416 if that is empty (RFC 9110 sections 15.3.7 and 15.5.17). */
private suspend fun ApplicationCall.respondPart(
    part: RequestedPart,
    path: ResourcePath,
    content: Content,
    isResumed: Boolean,
) {
    val resource = content.resource
    val range = part.range
    if (range.isEmpty()) {
        response.header(HttpHeaders.ContentRange, "${part.unit.name} */${resource.length}")
        return respond(HttpStatusCode.RequestedRangeNotSatisfiable)
    }
    val size = range.last - range.first + 1
    val unit = if (resource.contentTypeAt(path).isWorthCompressing(size)) part.unit else RangeUnit.bytes
    val coding = unit.coding
    response.header(HttpHeaders.ContentRange, "${unit.name} ${range.first}-${range.last}/${resource.length}")
    if (!isResumed) resource.contentLanguage?.let { response.header(HttpHeaders.ContentLanguage, it) }
    restrictFile()
    val type = if (isResumed) null else resource.contentTypeAt(path)
    val body = WrittenContent(type, HttpStatusCode.PartialContent, coding, size, isPart = true) {
        write(content, range, isCompressed = coding != null)
    }
    respond(body.prepared())
}

private const val READ_SIZE = 64 * 1024

/** Writes this [range] of the [content], which can be all of it. */
private suspend fun AnswerBody.write(content: Content, range: LongRange, isCompressed: Boolean) {
    content.stream.skipNBytes(range.first)
    val buffer = ByteArray(READ_SIZE)
    var left = range.last - range.first + 1
    while (left > 0) {
        val count = content.stream.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (count < 0) {
            // A program other than kdav has made the file shorter, and the client has to notice. It sees that something
            // is missing if it knows how much there should be, but not if that is compressed.
            if (isCompressed) throw EOFException("The file has become shorter")
            return
        }
        write(buffer, count)
        left -= count
    }
}
