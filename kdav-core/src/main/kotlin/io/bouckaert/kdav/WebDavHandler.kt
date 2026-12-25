package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.FoundRedirect
import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.Member
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.Position
import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourceFailure
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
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
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.discard
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import org.w3c.dom.Element
import java.nio.channels.WritableByteChannel
import java.time.Duration
import javax.xml.namespace.QName

private val PROPFIND = HttpMethod("PROPFIND")
private val PROPPATCH = HttpMethod("PROPPATCH")
private val COPY = HttpMethod("COPY")
private val MOVE = HttpMethod("MOVE")
private val MKCOL = HttpMethod("MKCOL")
private val LOCK = HttpMethod("LOCK")
private val UNLOCK = HttpMethod("UNLOCK")
private val BIND = HttpMethod("BIND")
private val UNBIND = HttpMethod("UNBIND")
private val REBIND = HttpMethod("REBIND")
private val MKREDIRECTREF = HttpMethod("MKREDIRECTREF")
private val UPDATEREDIRECTREF = HttpMethod("UPDATEREDIRECTREF")
private val ORDERPATCH = HttpMethod("ORDERPATCH")
private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)
private val commonMethods =
    listOf(HttpMethod.Options, HttpMethod.Delete, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK)

/** The methods that work on a principal. */
internal val principalMethods = listOf(HttpMethod.Options, PROPFIND)

/** RFC 5842 section 8.1 wants this from everything on the server. */
private const val BINDINGS = "bind"

/** RFC 4918 section 18, RFC 5689 section 3.1 and RFC 4437 section 16. */
private const val COMPLIANCE_CLASSES = "1, 2, 3, extended-mkcol, $BINDINGS, redirectrefs"

/** RFC 3648 section 10 allows this only for collections, and where there could be one. */
private const val ORDERED_COLLECTIONS = "ordered-collections"
private const val NOT_IN_SCOPE = "lock-token-matches-request-uri"
private val readMethods = setOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head, PROPFIND)
private val codedUrl = Regex("<([^<>\\s]+)>")
internal const val MAX_XML_BODY = 1024 * 1024L
private const val MAX_DISCARDED_BODY = 1024 * 1024L

/** Answers requests from one [user], if it is known who they are. With [isSecure], they are using HTTPS. */
internal class WebDavHandler(
    private val store: ResourceStore,
    private val user: User?,
    private val isSecure: Boolean,
) {
    /** Without a Linux user of their own, a user has the file permissions of the one that runs this process. */
    private val principal by lazy { user?.let { Principal(it.systemUser ?: SystemUser.process) } }

    suspend fun handle(call: ApplicationCall) {
        val method = methods[call.request.httpMethod] ?: return call.respond(HttpStatusCode.NotImplemented)
        try {
            val segments = call.parameters.getAll(RESOURCE_PARAMETER).orEmpty().filter { it.isNotEmpty() }
            val legal = segments.takeWhile { ResourcePath.isLegal(it) }
            val target = target(call, legal, segments.size)
            try {
                answer(call, target, segments.size - legal.size, method)
            } catch (e: StoreException) {
                throw DavException(e.reason.status, e.condition, e.href(target))
            } catch (e: ConditionFailedException) {
                val hasOtherBody = e.condition != null || call.request.httpMethod in readMethods
                if (hasOtherBody || !respondRepresentation(call, target, e.status)) throw e
            }
        } catch (e: DavException) {
            call.respondError(e)
        }
    }

    /** Answers a request for [target], or for a path that goes on after it with an [excess] of segments. */
    private suspend fun answer(
        call: ApplicationCall,
        target: Target,
        excess: Int,
        method: suspend WebDavHandler.(ApplicationCall, Target) -> Unit,
    ) {
        val found = store.findRedirect(target.path)
        val below = target.path.segments.size + excess - (found?.path?.segments?.size ?: 0)
        val isForReference = found != null && below == 0 && call.appliesToReferences
        // Before looking at any conditions, which are for whatever is at the other URL (RFC 9110 section 13.2.1).
        if (found != null && !isForReference) return redirect(call, target, found, below)
        if (excess > 0) throw DavException(HttpStatusCode.BadRequest)
        checkIfHeader(call, target)
        when {
            target.path.isWithin(Principal.ROOT) -> principal(call, target)
            // The target of a reference can be a collection, so clients may well add a slash.
            isForReference -> method(call, target.withoutTrailingSlash())
            else -> method(call, target)
        }
    }

    /**
     * Sends the client to where the redirect that was [found] leads (RFC 4437 sections 5 and 11). The last [below]
     * segments of the request's path come after it.
     */
    private suspend fun redirect(call: ApplicationCall, target: Target, found: FoundRedirect, below: Int) {
        require(Privilege.Read)
        val reference = call.server + target.href(found.path, isCollection = false)
        val location = found.redirect.location(reference, endOfPath(call.request.uri, below))
        call.response.header(HttpHeaders.Location, location)
        call.response.header(REDIRECT_REF, found.redirect.target)
        call.response.header(HttpHeaders.Vary, APPLY_TO_REDIRECT_REF)
        call.respond(found.redirect.status)
    }

    /** The start of the absolute URL of anything on this server, as the client sees it. */
    private val ApplicationCall.server: String
        get() {
            val url = "${if (isSecure) "https" else request.origin.scheme}://$host"
            val isLegal = host.none { it in "/?#" } && UriReference.parse(url) != null
            return if (isLegal) url else throw DavException(HttpStatusCode.BadRequest) // RFC 9112 section 3.2
        }

    /** Applies the restrictions on the user, following RFC 3744 appendix B. The store applies file permissions. */
    private fun require(vararg privileges: Privilege) {
        if (privileges.any { it.isDenied }) throw DavException(HttpStatusCode.Forbidden)
    }

    private val Privilege.isDenied: Boolean get() = user != null && this in user.denied

    /** The target of a request whose path has [count] segments beneath the root, starting with [segments]. */
    private fun target(call: ApplicationCall, segments: List<String>, count: Int): Target {
        val raw = call.request.path()
        val prefix = raw.split('/').filter { it.isNotEmpty() }.dropLast(count)
        return Target(prefix.joinToString("") { "/$it" }, ResourcePath(segments), raw.endsWith('/'))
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
        if (!header.matches(store.find(target.path))) {
            // In a LOCK, the token is for the lock to refresh.
            val isRefresh = call.request.httpMethod == LOCK && header.lockTokens.isNotEmpty()
            throw ConditionFailedException(if (isRefresh) NOT_IN_SCOPE else null)
        }
    }

    /** The target, which must exist. A trailing slash is allowed only on collections. */
    private suspend fun find(target: Target): Resource =
        store.find(target.path)?.takeIf { it.isCollection || !target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)

    private suspend fun options(call: ApplicationCall, target: Target) {
        require(Privilege.Read)
        val resource = store.find(target.path)
        val canBeOrdered = resource == null || resource.isCollection
        call.response.header(
            HttpHeaders.DAV,
            if (canBeOrdered) "$COMPLIANCE_CLASSES, $ORDERED_COLLECTIONS" else COMPLIANCE_CLASSES,
        )
        call.allow(resource)
        call.respond(HttpStatusCode.OK)
    }

    /**
     * Answers a request for a principal. RFC 3744 section 2 asks only for PROPFIND, so the `DAV` header leaves out
     * the classes that would promise more methods (RFC 4918 section 18).
     */
    private suspend fun principal(call: ApplicationCall, target: Target) {
        require(Privilege.Read)
        val user = principal
        val principal = user?.find(target.path)
        if (principal == null || target.hasTrailingSlash) throw DavException(HttpStatusCode.NotFound)
        if (call.request.httpMethod != PROPFIND) {
            call.response.header(HttpHeaders.Allow, principalMethods.joinToString { it.value })
            val isOptions = call.request.httpMethod == HttpMethod.Options
            if (isOptions) call.response.header(HttpHeaders.DAV, BINDINGS)
            return call.respond(if (isOptions) HttpStatusCode.OK else HttpStatusCode.MethodNotAllowed)
        }
        call.response.header(HttpHeaders.Vary, PREFER)
        val request = parsePropfind(call.receiveXml())
        val isMinimal = call.preferences.isMinimal
        call.preferencesApplied(MINIMAL.takeIf { isMinimal })
        val id = store.find(ResourcePath(emptyList()))?.id?.let { principal.idOn(it) }
        call.respondMultiStatus {
            response(target.href(target.path, isCollection = false)) {
                properties(request, principal, id, user, target, omitMissing = isMinimal)
            }
        }
    }

    private suspend fun get(call: ApplicationCall, target: Target) {
        require(Privilege.Read)
        val resource = find(target)
        if (resource.isCollection) {
            val isMount = call.request.queryParameters["action"] == "davmount"
            return if (isMount) mount(call, target) else call.methodNotAllowed(resource)
        }
        if (resource.redirect != null) throw DavException(HttpStatusCode.Forbidden) // RFC 4437 section 5

        val content = store.open(target.path)
        content.stream.use {
            call.validators(content.resource)
            call.checkPreconditions(content.resource, isRead = true)
            call.respondContent(HttpStatusCode.OK, target, content)
        }
    }

    /** Sends a document that opens a collection in the user's WebDAV client (RFC 4709). */
    private suspend fun mount(call: ApplicationCall, target: Target) {
        val url = call.server + target.href(target.path, isCollection = true)
        val document = mountDocument(url, user?.name).toByteArray()
        call.response.header(HttpHeaders.CacheControl, "private") // it is for this user (section 3.4)
        if (call.request.httpMethod == HttpMethod.Head) {
            call.respondHead(HttpStatusCode.OK, mountContentType, document.size.toLong())
        } else {
            call.respondBytes(document, mountContentType)
        }
    }

    /**
     * Answers a request that was not a GET as if it were one for [target], if the client prefers that (RFC
     * 8144 section 3). Returns false if there is nothing to send, or if another client has already replaced
     * the [expected] resource, because the client would take that for the result of its own request.
     */
    private suspend fun respondRepresentation(
        call: ApplicationCall,
        target: Target,
        status: HttpStatusCode,
        expected: Resource? = null,
    ): Boolean {
        if (!call.preferences.wantsRepresentation || Privilege.Read.isDenied) return false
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
            call.response.header(HttpHeaders.ContentLocation, target.href(target.path, false))
            call.validators(content.resource)
            call.respondContent(status, target, content)
        }
        return true
    }

    /** Where the request asks for a member to be put in its collection, if it does (RFC 3648 section 6.1). */
    private fun position(call: ApplicationCall): Position? {
        val value = call.request.headers[POSITION] ?: return null
        require(Privilege.Bind)
        return parsePosition(value)
    }

    private suspend fun put(call: ApplicationCall, target: Target) {
        val metadata = call.uploadMetadata()
        val existing = store.find(target.path)
        if (existing?.isCollection == true) return call.methodNotAllowed(existing)
        if (target.hasTrailingSlash) throw DavException(HttpStatusCode.Conflict)

        // Checked again when the upload is complete. Checking now saves a pointless upload.
        val check = { resource: Resource? ->
            if (resource?.redirect != null) throw DavException(HttpStatusCode.Forbidden) // RFC 4437 section 5
            require(if (resource == null) Privilege.Bind else Privilege.WriteContent)
            call.checkPreconditions(resource)
        }
        check(existing)
        val result = store.put(
            target.path,
            metadata.contentType,
            metadata.properties,
            call.lockTokens,
            position(call),
            check,
        ) { call.receiveUpload(it) }
        val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
        if (respondRepresentation(call, target, status, result.resource)) return
        result.resource.etag?.let { call.response.header(HttpHeaders.ETag, it) }
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
    }

    /** Adds a member to a collection, under a name that kdav chooses (RFC 5995). */
    private suspend fun post(call: ApplicationCall, target: Target) {
        if (call.isFromAnotherSite) throw DavException(HttpStatusCode.Forbidden)
        require(Privilege.Bind)
        val metadata = call.uploadMetadata()
        val collection = find(target)
        if (!collection.isCollection) return call.methodNotAllowed(collection)
        call.checkPreconditions(collection)
        val member = store.addMember(
            target.path,
            memberNames(call.request.headers["Slug"]),
            metadata.contentType,
            metadata.properties,
            call.lockTokens,
            position(call),
            { call.checkPreconditions(it) },
        ) { call.receiveUpload(it) }

        val created = target.member(member.name)
        call.response.header(HttpHeaders.Location, created.href(created.path, false))
        if (respondRepresentation(call, created, HttpStatusCode.Created, member.resource)) return
        member.resource.etag?.let { call.response.header(HttpHeaders.ETag, it) }
        call.respond(HttpStatusCode.Created)
    }

    private suspend fun delete(call: ApplicationCall, target: Target) {
        require(Privilege.Unbind)
        val depth = call.request.headers[HttpHeaders.Depth]
        if (find(target).isCollection && depth != null && !depth.equals("infinity", ignoreCase = true)) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val failures = store.delete(target.path, call.lockTokens) { call.checkPreconditions(it) }
        if (failures.isEmpty()) call.respond(HttpStatusCode.NoContent) else call.respondFailures(target, failures)
    }

    private suspend fun copy(call: ApplicationCall, target: Target) {
        require(Privilege.Read)
        val recurse = when (call.request.headers[HttpHeaders.Depth]?.lowercase()) {
            null, "infinity" -> true
            "0" -> false
            else -> if (find(target).isCollection) throw DavException(HttpStatusCode.BadRequest) else true
        }
        val position = position(call)
        transfer(call, target) { destination, check ->
            store.copy(target.path, destination, recurse, call.lockTokens, position) { source, replaced ->
                if (replaced != null) require(Privilege.WriteContent, Privilege.WriteProperties)
                // Members of a collection are replaced one by one.
                if (replaced?.isCollection != false || source.isCollection) require(Privilege.Bind)
                if (replaced != null && (replaced.isCollection || source.isCollection)) require(Privilege.Unbind)
                check(source, replaced)
            }
        }
    }

    private suspend fun move(call: ApplicationCall, target: Target) {
        require(Privilege.Unbind, Privilege.Bind)
        val depth = call.request.headers[HttpHeaders.Depth]
        if (depth != null && !depth.equals("infinity", ignoreCase = true) && find(target).isCollection) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val position = position(call)
        transfer(call, target) { destination, check ->
            store.move(target.path, destination, call.lockTokens, position, check)
        }
    }

    private suspend fun transfer(
        call: ApplicationCall,
        target: Target,
        transfer: suspend (ResourcePath, check: (Resource, Resource?) -> Unit) -> TransferResult,
    ) {
        val overwrite = call.overwrite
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
        val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
        if (respondRepresentation(call, destination, status, result.resource)) return
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
    }

    /** Adds a resource to a collection without removing it from where it is (RFC 5842 section 4). */
    private suspend fun bind(call: ApplicationCall, target: Target) {
        require(Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "bind")
        requireCollection(call, target, "bind-into-collection")
        val source = source(call, target, request, "bind-source-exists")
        if (source.path.isWithin(Principal.ROOT)) throw DavException(HttpStatusCode.Forbidden, "binding-allowed")
        val new = newMember(target, request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "locked-overwrite-allowed",
        )
        val overwrite = call.overwrite
        val isNew = withBindingConditions(target, "bind-source-exists", locks) {
            store.bind(source.path, new.path, call.lockTokens, position(call)) { _, replaced ->
                checkOverwrite(replaced, overwrite)
                if (replaced != null) require(Privilege.Unbind)
            }
        }
        call.respondBinding(new, isNew, isCollection = false)
    }

    /** Moves a resource into a collection, all at once or not at all (RFC 5842 section 6). */
    private suspend fun rebind(call: ApplicationCall, target: Target) {
        require(Privilege.Unbind, Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "rebind")
        requireCollection(call, target, "rebind-into-collection")
        val source = source(call, target, request, "rebind-source-exists")
        if (source.path.isWithin(Principal.ROOT)) throw DavException(HttpStatusCode.Forbidden)
        if (target.path.isWithin(source.path)) throw DavException(HttpStatusCode.Forbidden, "cycle-allowed")
        val new = newMember(target, request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "protected-url-modification-allowed",
            source.path.parent to "locked-source-collection-update-allowed",
            source.path to "protected-source-url-deletion-allowed",
        )
        val overwrite = call.overwrite
        val result = withBindingConditions(target, "rebind-source-exists", locks) {
            val result = store.move(source.path, new.path, call.lockTokens, position(call)) { _, replaced ->
                checkOverwrite(replaced, overwrite)
            }
            result.also { result.failures.firstOrNull()?.let { throw MemberException(it) } }
        }
        call.respondBinding(new, result.created, result.resource?.isCollection == true)
    }

    /** Removes a resource from a collection, all at once or not at all (RFC 5842 section 5). */
    private suspend fun unbind(call: ApplicationCall, target: Target) {
        require(Privilege.Unbind)
        val request = BindingRequest(call.receiveXml(), "unbind")
        requireCollection(call, target, "unbind-from-collection")
        val missing = "unbind-source-exists"
        val member = request.member(target) ?: throw DavException(HttpStatusCode.Conflict, missing)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            member.path to "protected-url-deletion-allowed",
        )
        withBindingConditions(target, missing, locks) { store.unbind(member.path, call.lockTokens) }
        call.respond(HttpStatusCode.NoContent)
    }

    /** Fails with [condition] unless [target] is a collection that meets the request's conditions. */
    private suspend fun requireCollection(call: ApplicationCall, target: Target, condition: String) {
        val collection = store.find(target.path) ?: throw DavException(HttpStatusCode.NotFound, condition)
        if (!collection.isCollection) throw DavException(HttpStatusCode.Forbidden, condition)
        call.checkPreconditions(collection)
    }

    /** The resource that a BIND or REBIND is about. If it does not exist, the request fails with [condition]. */
    private suspend fun source(
        call: ApplicationCall,
        target: Target,
        request: BindingRequest,
        condition: String,
    ): Target {
        val source = target.resolve(request.href, call.host)
            ?: throw DavException(HttpStatusCode.Forbidden, "cross-server-binding")
        if (source.path.isWithin(Principal.ROOT)) return source
        val resource = store.find(source.path)
        val isFound = resource != null && (resource.isCollection || !source.hasTrailingSlash)
        return if (isFound) source else throw DavException(HttpStatusCode.Conflict, condition)
    }

    private fun newMember(collection: Target, request: BindingRequest): Target =
        request.member(collection) ?: throw DavException(HttpStatusCode.Forbidden, "name-allowed")

    private fun checkOverwrite(replaced: Resource?, overwrite: Boolean) {
        if (replaced != null && !overwrite) throw DavException(HttpStatusCode.PreconditionFailed, "can-overwrite")
    }

    private suspend fun mkcol(call: ApplicationCall, target: Target) {
        require(Privilege.Bind)
        val existing = store.find(target.path)
        if (existing != null) return call.methodNotAllowed(existing)
        val body = call.receiveXml()
        if (body.isNotEmpty() && !call.hasXmlBody) throw DavException(HttpStatusCode.UnsupportedMediaType)
        val changes = if (body.isEmpty()) emptyList() else parseMkcol(body)
        call.checkPreconditions(null)

        val refusals = changes.mapNotNull { change -> change.refusalInMkcol()?.let { change.name to it } }.toMap()
            .ifEmpty { createCollection(call, target, changes) }
        if (refusals.isEmpty()) {
            if (call.preferences.isMinimal) call.preferencesApplied(MINIMAL)
            return call.respond(HttpStatusCode.Created)
        }
        call.respondXml(refusals.values.first().status, "mkcol-response") { outcome(changes, refusals) }
    }

    /** Creates a collection with all of its properties, or returns why they could not be stored. */
    private suspend fun createCollection(
        call: ApplicationCall,
        target: Target,
        changes: List<PropertyChange>,
    ): Map<QName, Refusal> = try {
        val properties = emptyMap<QName, Element>().after(changes) - RESOURCE_TYPE
        val orderingType = call.request.headers[ORDERING_TYPE_HEADER]?.let { parseOrderingType(it.trim()) }
        store.createCollection(target.path, properties, call.lockTokens, orderingType, position(call))
        emptyMap()
    } catch (e: StoreException) {
        if (changes.isEmpty() || e.reason.status != HttpStatusCode.InsufficientStorage) throw e
        changes.associate { it.name to Refusal(e.reason.status, e.condition) }
    }

    /** RFC 4437 section 6. */
    private suspend fun createRedirect(call: ApplicationCall, target: Target) {
        require(Privilege.Bind)
        val request = RedirectRequest(call.receiveXml(), "mkredirectref")
        val redirect = Redirect(
            request.target ?: throw DavException(HttpStatusCode.BadRequest),
            isPermanent = request.isPermanent ?: false,
        )
        withRedirectConditions(target) {
            if (store.find(target.path) != null) throw StoreException(Reason.AlreadyExists)
            call.checkPreconditions(null)
            store.createRedirect(target.path, redirect, call.lockTokens, position(call))
        }
        call.respond(HttpStatusCode.Created)
    }

    /** RFC 4437 section 7. */
    private suspend fun updateRedirect(call: ApplicationCall, target: Target) {
        require(Privilege.WriteProperties)
        val request = RedirectRequest(call.receiveXml(), "updateredirectref")
        withRedirectConditions(target) {
            store.updateRedirect(target.path, call.lockTokens) { current ->
                val redirect = current.redirect
                    ?: throw DavException(HttpStatusCode.Forbidden, "must-be-redirectref")
                call.checkPreconditions(current)
                Redirect(request.target ?: redirect.target, request.isPermanent ?: redirect.isPermanent)
            }
        }
        call.respond(HttpStatusCode.OK)
    }

    private suspend fun propfind(call: ApplicationCall, target: Target) {
        require(Privilege.Read)
        // For caches, whether or not there are any preferences (RFC 7240 section 2).
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.propfindDepth()
        val request = parsePropfind(call.receiveXml())
        val resource = find(target)
        // Listed before the response starts, so that a failure can still set the status.
        val members = if (resource.isCollection && depth > 0) store.members(target.path) else emptyList()
        call.contentLocation(target, resource)

        val isMinimal = call.preferences.isMinimal
        val excludesRoot = depth > 0 && call.preferences.excludesRoot
        call.preferencesApplied(MINIMAL.takeIf { isMinimal }, DEPTH_NOROOT.takeIf { excludesRoot })
        val server = call.server
        call.respondMultiStatus {
            fun write(path: ResourcePath, resource: Resource) {
                val href = target.href(path, resource.isCollection)
                val redirect = resource.redirect?.takeUnless { call.appliesToReferences }
                response(href) {
                    if (redirect == null) {
                        properties(request, LocatedResource(target, path, resource, principal), omitMissing = isMinimal)
                    } else {
                        status(redirect.status)
                        element(dav("location")) { element(dav("href"), redirect.location(server + href)) }
                    }
                }
            }

            if (!excludesRoot) write(target.path, resource)
            walk(target.path, members, recurse = depth > 1) { path, member -> write(path, member.resource) }
        }
    }

    private suspend fun proppatch(call: ApplicationCall, target: Target) {
        require(Privilege.WriteProperties)
        val changes = parseProppatch(call.receiveXml())
        val resource = find(target)
        call.checkPreconditions(resource)
        val refusals = changes.mapNotNull { change -> change.refusal()?.let { change.name to it } }.toMap()
            .ifEmpty { update(call, target, changes) }
        if (refusals.isEmpty() && call.preferences.isMinimal) {
            call.preferencesApplied(MINIMAL)
            return call.respond(HttpStatusCode.NoContent)
        }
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
        store.updateProperties(target.path, call.lockTokens) { current ->
            call.checkPreconditions(current)
            current.properties.after(changes)
        }
        emptyMap()
    } catch (e: StoreException) {
        if (e.reason == Reason.NotFound || e.reason == Reason.Locked) throw e
        changes.associate { it.name to Refusal(e.reason.status, e.condition) }
    }

    /** Changes the order of a collection's members (RFC 3648 section 7). */
    private suspend fun orderpatch(call: ApplicationCall, target: Target) {
        require(Privilege.WriteProperties)
        val request = OrderRequest(call.receiveXml())
        val collection = find(target)
        if (!collection.isCollection) return call.methodNotAllowed(collection)
        call.checkPreconditions(collection)
        val failures = store.reorder(target.path, request.placements, call.lockTokens) { current ->
            call.checkPreconditions(current)
            request.orderingType(current.orderingType)
        }
        if (failures.isEmpty()) return call.respond(HttpStatusCode.OK)
        call.respondMultiStatus { for (failure in failures) failure(target, failure) }
    }

    private suspend fun lock(call: ApplicationCall, target: Target) {
        val body = call.receiveXml()
        val timeout = parseTimeout(call.request.headers[HttpHeaders.Timeout])
        if (body.isEmpty()) return refreshLock(call, target, timeout)

        val isInfinite = when (call.request.headers[HttpHeaders.Depth]?.lowercase()) {
            null, "infinity" -> true
            "0" -> false
            else -> throw DavException(HttpStatusCode.BadRequest)
        }
        val request = parseLockInfo(body, isInfinite, timeout)
        // Locking an unmapped URL creates a file, and a URL that ends in a slash can only name a collection.
        if (target.hasTrailingSlash && store.find(target.path)?.isCollection != true) {
            throw DavException(HttpStatusCode.Conflict)
        }
        val result = try {
            store.lock(target.path, request, call.lockTokens, position(call)) {
                require(if (it == null) Privilege.Bind else Privilege.WriteContent)
                call.checkPreconditions(it)
            }
        } catch (e: MemberException) {
            return call.respondMultiStatus {
                failure(target, e.member)
                response(target.href(target.path, true)) { status(HttpStatusCode.FailedDependency) }
            }
        }
        call.response.header(HttpHeaders.LockToken, "<${result.lock.token}>")
        call.respondLocks(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, target, result.resource)
    }

    private suspend fun refreshLock(call: ApplicationCall, target: Target, timeout: Duration) {
        if (call.lockTokens.isEmpty()) throw DavException(HttpStatusCode.BadRequest)
        val submitted = store.find(target.path)?.locks.orEmpty().filter { it.token in call.lockTokens }
        if (submitted.size > 1) throw DavException(HttpStatusCode.BadRequest) // only one may be refreshed at a time
        val token = submitted.firstOrNull()?.token
        if (token == null || !store.refreshLock(target.path, token, timeout)) {
            throw DavException(HttpStatusCode.PreconditionFailed, NOT_IN_SCOPE)
        }
        call.respondLocks(HttpStatusCode.OK, target, find(target))
    }

    private suspend fun unlock(call: ApplicationCall, target: Target) {
        val header = call.request.headers[HttpHeaders.LockToken].orEmpty().trim()
        val token = codedUrl.matchEntire(header)?.groupValues?.get(1) ?: throw DavException(HttpStatusCode.BadRequest)
        call.checkPreconditions(store.find(target.path))
        if (!store.unlock(target.path, token)) throw DavException(HttpStatusCode.Conflict, NOT_IN_SCOPE)
        call.respond(HttpStatusCode.NoContent)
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

    private companion object {
        /** Methods with a working implementation. */
        val methods: Map<HttpMethod, suspend WebDavHandler.(ApplicationCall, Target) -> Unit> = mapOf(
            HttpMethod.Options to WebDavHandler::options,
            HttpMethod.Get to WebDavHandler::get,
            HttpMethod.Head to WebDavHandler::get,
            HttpMethod.Put to WebDavHandler::put,
            HttpMethod.Post to WebDavHandler::post,
            HttpMethod.Delete to WebDavHandler::delete,
            MKCOL to WebDavHandler::mkcol,
            PROPFIND to WebDavHandler::propfind,
            PROPPATCH to WebDavHandler::proppatch,
            COPY to WebDavHandler::copy,
            MOVE to WebDavHandler::move,
            LOCK to WebDavHandler::lock,
            UNLOCK to WebDavHandler::unlock,
            BIND to WebDavHandler::bind,
            UNBIND to WebDavHandler::unbind,
            REBIND to WebDavHandler::rebind,
            MKREDIRECTREF to WebDavHandler::createRedirect,
            UPDATEREDIRECTREF to WebDavHandler::updateRedirect,
            ORDERPATCH to WebDavHandler::orderpatch,
        )
    }
}

/** The last [count] segments of the path of a request's [uri] with the slashes around them, and any query. */
private fun endOfPath(uri: String, count: Int): String {
    val path = uri.substringBefore('?')
    var end = path.trimEnd('/').length
    repeat(count) { end = path.take(end).substringBeforeLast('/').trimEnd('/').length }
    return uri.drop(end)
}

/** Whether the request is meant for redirect references themselves (RFC 4437 section 12.2). */
private val ApplicationCall.appliesToReferences: Boolean
    get() = request.headers[APPLY_TO_REDIRECT_REF].equals("T", ignoreCase = true)

/** The lock tokens submitted with a request. */
private val ApplicationCall.lockTokens: Set<String> get() = attributes.getOrNull(IfHeader.KEY)?.lockTokens.orEmpty()

/** The precondition code for this failure, if there is one. */
internal val StoreException.condition: String?
    get() = when {
        this is LockedException -> if (isConflict) "no-conflicting-lock" else "lock-token-submitted"
        this is MemberException -> member.cause.condition
        reason == Reason.QuotaExceeded -> "quota-not-exceeded"
        reason == Reason.DiskFull -> "sufficient-disk-space"
        reason == Reason.NotOrdered -> "collection-must-be-ordered"
        reason == Reason.PositionNotFound -> "segment-must-identify-member"
        else -> null
    }

/** The URL to report with the [condition]. */
internal fun StoreException.href(target: Target): String? = when (this) {
    is LockedException -> target.href(lock)
    is MemberException -> member.cause.href(target)
    else -> null
}

private val fullUrl = Regex("^https?://([^/?]*)", RegexOption.IGNORE_CASE)

/**
 * The host and port that the client used. If there is a whole URL in the request line, that counts and the Host header
 * does not (RFC 9112 section 3.2.2). HTTP/2 has no Host header.
 */
private val ApplicationCall.host: String
    get() = fullUrl.find(request.local.uri)?.groupValues?.get(1)
        ?: request.headers[HttpHeaders.Host]
        ?: request.origin.run { "$serverHost:$serverPort" }

/**
 * Whether a page on another website sent this. Browsers let any page send a POST to any server, although they
 * ask the server first about the other methods that change things.
 */
private val ApplicationCall.isFromAnotherSite: Boolean
    get() = request.headers[HttpHeaders.Origin]?.let { !isSameServer(it.substringAfter("://"), host) } ?: false

private class UploadMetadata(val contentType: String?, val properties: Map<QName, Element>)

/** What the headers of the request say about its body. */
private fun ApplicationCall.uploadMetadata(): UploadMetadata {
    // Storing a fragment as if it were the whole would corrupt the resource (RFC 9110 section 14.5).
    if (HttpHeaders.ContentRange in request.headers) throw DavException(HttpStatusCode.BadRequest)
    val contentType = request.headers[HttpHeaders.ContentType]
    if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) {
        throw DavException(HttpStatusCode.BadRequest)
    }
    val language = request.headers[HttpHeaders.ContentLanguage]
    if (language != null && !isContentLanguage(language)) throw DavException(HttpStatusCode.BadRequest)
    val properties = listOfNotNull(language).associate { CONTENT_LANGUAGE to davElement(CONTENT_LANGUAGE, it) }
    return UploadMetadata(contentType, properties)
}

private suspend fun ApplicationCall.receiveUpload(sink: WritableByteChannel) {
    val received = receiveChannel().copyTo(sink)
    val expected = request.contentLength()
    if (expected != null && received != expected) throw DavException(HttpStatusCode.BadRequest)
}

private fun ApplicationCall.validators(resource: Resource) {
    resource.etag?.let { response.header(HttpHeaders.ETag, it) }
    response.header(HttpHeaders.LastModified, resource.lastModified)
}

/** Sends [content], or for a HEAD request only what describes it. */
private suspend fun ApplicationCall.respondContent(status: HttpStatusCode, target: Target, content: Content) {
    val resource = content.resource
    resource.contentLanguage?.let { response.header(HttpHeaders.ContentLanguage, it) }
    val type = resource.contentTypeAt(target.path)
    if (request.httpMethod == HttpMethod.Head) {
        respondHead(status, type, resource.length)
    } else {
        respondOutputStream(type, status, resource.length) { content.stream.copyTo(this) }
    }
}

/** Answers a HEAD request, for which GET would send this [length] and [type]. */
private suspend fun ApplicationCall.respondHead(status: HttpStatusCode, type: ContentType, length: Long) =
    respond(object : OutgoingContent.NoContent() {
        override val status = status
        override val contentLength = length
        override val contentType = type
    })

/** Whether the request may replace something. */
private val ApplicationCall.overwrite: Boolean
    get() = when (request.headers[HttpHeaders.Overwrite]?.uppercase()) {
        null, "T" -> true
        "F" -> false
        else -> throw DavException(HttpStatusCode.BadRequest)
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
        Reason.ParentNotFound, Reason.NotOrdered -> HttpStatusCode.Conflict
        Reason.AlreadyExists, Reason.IsCollection -> HttpStatusCode.MethodNotAllowed
        Reason.Forbidden, Reason.NameNotAllowed, Reason.PositionNotFound -> HttpStatusCode.Forbidden
        Reason.NameTooLong -> HttpStatusCode.RequestURITooLong
        Reason.QuotaExceeded, Reason.DiskFull, Reason.InsufficientStorage -> HttpStatusCode.InsufficientStorage
        Reason.DifferentDataset -> HttpStatusCode.BadGateway
        Reason.Locked -> HttpStatusCode.Locked
    }

/** The methods that work on this, or on a URL that has nothing if this is null. */
internal val Resource?.methods: List<HttpMethod>
    get() = when {
        this == null -> listOf(HttpMethod.Options, HttpMethod.Put, MKCOL, LOCK, MKREDIRECTREF)
        redirect != null -> commonMethods + UPDATEREDIRECTREF
        isCollection -> commonMethods + listOf(HttpMethod.Post, BIND, UNBIND, REBIND, ORDERPATCH)
        else -> commonMethods + listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Put)
    }

private fun ApplicationCall.allow(resource: Resource?) =
    response.header(HttpHeaders.Allow, resource.methods.joinToString { it.value })

private suspend fun ApplicationCall.methodNotAllowed(resource: Resource) {
    allow(resource)
    respond(HttpStatusCode.MethodNotAllowed)
}

private suspend fun ApplicationCall.respondError(error: DavException) {
    if (error.condition == null) return respond(error.status)
    respondXml(error.status, "error") {
        error.methodCondition?.let { condition(it, null) }
        condition(error.condition, error.href)
    }
}

/** Reports the locks that cover [resource], as LOCK must. */
private suspend fun ApplicationCall.respondLocks(status: HttpStatusCode, target: Target, resource: Resource) {
    contentLocation(target, resource)
    respondXml(status, "prop") { element(dav("lockdiscovery")) { activeLocks(resource.locks, target) } }
}

/** Reports a successful BIND or REBIND. A body would have to be of a kind that RFC 5842 leaves empty. */
private suspend fun ApplicationCall.respondBinding(new: Target, isNew: Boolean, isCollection: Boolean) {
    if (isNew) response.header(HttpHeaders.Location, new.href(new.path, isCollection))
    respond(if (isNew) HttpStatusCode.Created else HttpStatusCode.NoContent)
}

private suspend fun ApplicationCall.respondXml(status: HttpStatusCode, root: String, content: XmlWriter.() -> Unit) =
    respondBytes(buildString { XmlWriter(this).document(root, content) }.toByteArray(), xmlContentType, status)

private fun XmlWriter.condition(name: String, href: String?) =
    element(dav(name)) { if (href != null) element(dav("href"), href) }

private fun XmlWriter.failure(target: Target, failure: ResourceFailure) =
    response(target.href(failure.path, failure.isCollection)) {
        val cause = failure.cause
        status(cause.reason.status)
        cause.condition?.let { element(dav("error")) { condition(it, cause.href(target)) } }
    }

/** Reports a failure of [target] itself as the status of the response, and anything else in a multistatus. */
private suspend fun ApplicationCall.respondFailures(target: Target, failures: List<ResourceFailure>) {
    failures.singleOrNull()?.takeIf { it.path == target.path }?.let { throw it.cause }
    respondMultiStatus {
        for (failure in failures) failure(target, failure)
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

/** Whether the body is declared to be XML. One that is not declared to be anything gets the benefit of the doubt. */
private val ApplicationCall.hasXmlBody: Boolean
    get() {
        val header = request.headers[HttpHeaders.ContentType] ?: return true
        val type = runCatching { ContentType.parse(header) }.getOrNull() ?: return false
        return type.match(ContentType.Application.Xml) || type.match(ContentType.Text.Xml) ||
            type.contentSubtype.endsWith("+xml", ignoreCase = true)
    }

private suspend fun ApplicationCall.receiveXml(): ByteArray {
    val body = receiveChannel().readBuffer(MAX_XML_BODY + 1).readByteArray()
    if (body.size > MAX_XML_BODY) throw DavException(HttpStatusCode.PayloadTooLarge)
    return body
}
