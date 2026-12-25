package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Content
import io.bouckaert.kdav.storage.FoundRedirect
import io.bouckaert.kdav.storage.LockedException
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
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.discard
import io.ktor.utils.io.jvm.javaio.toOutputStream
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import org.w3c.dom.Element
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.WritableByteChannel
import java.time.Duration
import java.time.Instant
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
private val REPORT = HttpMethod("REPORT")
private val ACL = HttpMethod("ACL")
private val VERSION_CONTROL = HttpMethod("VERSION-CONTROL")
private val CHECKIN = HttpMethod("CHECKIN")
private val UPDATE = HttpMethod("UPDATE")
internal val SEARCH = HttpMethod("SEARCH")
private val xmlContentType = ContentType.Application.Xml.withCharset(Charsets.UTF_8)
private val commonMethods =
    listOf(HttpMethod.Options, HttpMethod.Delete, PROPFIND, PROPPATCH, COPY, MOVE, LOCK, UNLOCK, REPORT, ACL, SEARCH)

/** The methods that work on a principal. */
internal val principalMethods = listOf(HttpMethod.Options, PROPFIND, REPORT)
internal val versionMethods =
    listOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head, PROPFIND, REPORT, COPY)

private val listingFileMethods = listOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head)

/** RFC 5842 section 8.1 and RFC 3744 section 7.2 want these from everything on the server. */
private const val EVERYWHERE = "bind, access-control"

/** RFC 4918 section 18, RFC 5689 section 3.1 and RFC 4437 section 16. */
private const val COMPLIANCE_CLASSES = "1, 2, 3, extended-mkcol, $EVERYWHERE, redirectrefs"

/** RFC 3648 section 10 allows this only for collections, and where there could be one. */
private const val ORDERED_COLLECTIONS = "ordered-collections"

/** What RFC 3253 wants from everything with one of its properties, which everything has, if there can be versions. */
private const val VERSIONING = "version-control, update"
private const val NOT_IN_SCOPE = "lock-token-matches-request-uri"
private val readMethods = setOf(HttpMethod.Options, HttpMethod.Get, HttpMethod.Head, PROPFIND, REPORT, SEARCH)
private val codedUrl = Regex("<([^<>\\s]+)>")
internal const val MAX_XML_BODY = 1024 * 1024L
private const val MAX_DISCARDED_BODY = 1024 * 1024L

/**
 * Answers one request from [user], if it is known who they are. With [isSecure], they are using HTTPS. If they are
 * logged in, they can find out about the Linux users that are [known].
 */
internal class WebDavHandler(
    private val store: ResourceStore,
    private val user: User?,
    private val isSecure: Boolean,
    known: Collection<SystemUser>,
) {
    private val principals by lazy { Principals(known, user?.linuxUser) }

    /** The privileges that the request has turned out to need so far. */
    private val needed = mutableListOf<MissingPrivilege>()

    suspend fun handle(call: ApplicationCall) {
        val method = methods[call.request.httpMethod] ?: return call.respond(HttpStatusCode.NotImplemented)
        try {
            val segments = call.parameters.getAll(RESOURCE_PARAMETER).orEmpty().filter { it.isNotEmpty() }
            val legal = segments.takeWhile { ResourcePath.isLegal(it) }
            val target = target(call, legal, segments.size)
            try {
                answer(call, target, segments.size - legal.size, method)
            } catch (e: StoreException) {
                val missing = if (e.reason == Reason.NotPermitted) missingPrivileges(e, target) else emptyList()
                if (missing.isNotEmpty()) throw MissingPrivilegesException(missing)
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
            target.path.isWithin(Principals.ROOT) -> principal(call, target)
            target.path.isWithin(VersionPath.ROOT) -> version(call, target)
            target.path.isWithin(ListingFiles.ROOT) -> listingFile(call, target)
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
        require(target, found.path, Privilege.Read)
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

    /**
     * Fails unless the user has all of [privileges] for what is at [path]. RFC 3744 appendix B says which ones a
     * method needs. If there is nothing there, only the restrictions on the user apply.
     */
    private suspend fun require(target: Target, path: ResourcePath, vararg privileges: Privilege) {
        requireNotDenied(target, path, null, *privileges) // whether or not there is anything there
        require(target, path, store.find(path, target), *privileges)
    }

    private fun require(target: Target, path: ResourcePath, resource: Resource?, vararg privileges: Privilege) {
        requireNotDenied(target, path, resource, *privileges)
        if (resource == null) return
        val href = target.href(path, resource.isCollection)
        needed += privileges.map { MissingPrivilege(href, it.label) }
        val missing = privileges.filterNot { user.has(it, resource) }
        if (missing.isNotEmpty()) throw MissingPrivilegesException(missing.map { MissingPrivilege(href, it.label) })
    }

    private fun requireNotDenied(
        target: Target,
        path: ResourcePath,
        resource: Resource?,
        vararg privileges: Privilege,
    ) {
        val denied = privileges.filter { user.isDenied(it) }
        if (denied.isEmpty()) return
        // Anything else that a method needs a privilege for is a collection that has or gets a member.
        val isCollection = resource?.isCollection ?: (path != target.path || target.hasTrailingSlash)
        val href = target.href(path, isCollection)
        throw MissingPrivilegesException(denied.map { MissingPrivilege(href, it.label) })
    }

    /**
     * What to report if Linux does not permit something although the user has the privileges for it. Other things
     * matter to it too, such as whose files are in a directory like `/tmp`.
     */
    private fun missingPrivileges(e: StoreException, target: Target): List<MissingPrivilege> {
        if (e is MemberException) {
            val collection = target.href(e.member.path.parent, isCollection = true)
            return listOf(MissingPrivilege(collection, Privilege.Unbind.label))
        }
        return needed.filter { it.privilege != Privilege.Read.label }.ifEmpty { needed }.distinct()
    }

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
                IfHeader.Subject.Other(tagged?.let { store.find(it.path, target) })
            }
        }
        call.attributes.put(IfHeader.KEY, header)
        val current = store.find(target.path, target)
        if (!withContext(Dispatchers.IO) { header.matches(current) }) {
            // In a LOCK, the token is for the lock to refresh.
            val isRefresh = call.request.httpMethod == LOCK && header.lockTokens.isNotEmpty()
            throw ConditionFailedException(if (isRefresh) NOT_IN_SCOPE else null)
        }
    }

    /** The target, which must exist. A trailing slash is allowed only on collections. */
    private suspend fun find(target: Target): Resource =
        store.find(target.path, target)?.takeIf { it.isCollection || !target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)

    private suspend fun options(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.Read)
        val resource = store.find(target.path)
        val classes = listOfNotNull(
            COMPLIANCE_CLASSES,
            ORDERED_COLLECTIONS.takeIf { resource == null || resource.isCollection },
            VERSIONING.takeIf { resource?.canHaveVersions == true },
        )
        call.response.header(HttpHeaders.DAV, classes.joinToString())
        if (resource != null) call.response.header("DASL", GRAMMARS)
        call.response.header("MS-Author-Via", "DAV") // tells Microsoft's clients to use WebDAV (MS-WDVSE section 2.2.2)
        call.allow(resource)
        call.respond(HttpStatusCode.OK)
    }

    /**
     * Answers a request for a principal. RFC 3744 section 2 asks only for PROPFIND, so the `DAV` header leaves out
     * the classes that would promise more methods (RFC 4918 section 18).
     */
    private suspend fun principal(call: ApplicationCall, target: Target) {
        findReadable(target)
        when (call.request.httpMethod) {
            PROPFIND -> return propfind(call, target)
            REPORT -> return report(call, target)
        }
        call.response.header(HttpHeaders.Allow, principalMethods.joinToString { it.value })
        val isOptions = call.request.httpMethod == HttpMethod.Options
        if (isOptions) {
            val canHaveVersions = store.find(ResourcePath(emptyList()))?.canHaveVersions == true
            call.response.header(HttpHeaders.DAV, if (canHaveVersions) "$EVERYWHERE, $VERSIONING" else EVERYWHERE)
        }
        call.respond(if (isOptions) HttpStatusCode.OK else HttpStatusCode.MethodNotAllowed)
    }

    /** Answers a request for a version of a file, which can be read but never changes. */
    private suspend fun version(call: ApplicationCall, target: Target) {
        findReadable(target)
        val method = call.request.httpMethod
        val refusal = when (method) {
            HttpMethod.Options -> null
            HttpMethod.Get, HttpMethod.Head -> return sendContent(call, target)
            PROPFIND -> return propfind(call, target)
            REPORT -> return report(call, target)
            COPY -> return copy(call, target)
            HttpMethod.Put, PROPPATCH -> "cannot-modify-version"
            MOVE -> "cannot-rename-version"
            HttpMethod.Delete -> "no-version-delete"
            else -> null
        }
        if (refusal != null) throw DavException(HttpStatusCode.Forbidden, refusal)
        call.response.header(HttpHeaders.Allow, versionMethods.joinToString { it.value })
        if (method == HttpMethod.Options) call.response.header(HttpHeaders.DAV, "$EVERYWHERE, $VERSIONING")
        call.respond(if (method == HttpMethod.Options) HttpStatusCode.OK else HttpStatusCode.MethodNotAllowed)
    }

    /** Answers a request for a file that belongs to the page of a collection, and is the same for everybody. */
    private suspend fun listingFile(call: ApplicationCall, target: Target) {
        val file = ListingFiles.find(target.path)?.takeUnless { target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)
        val method = call.request.httpMethod
        if (method in listingFileMethods && method != HttpMethod.Options) {
            call.response.header(HttpHeaders.ETag, file.etag)
            call.response.header(HttpHeaders.CacheControl, ListingFile.CACHING)
            call.checkPreconditions(file.etag)
            val length = file.content.size.toLong()
            if (method == HttpMethod.Head) return call.respondHead(HttpStatusCode.OK, file.type, length)
            return call.respondBytes(file.content, file.type)
        }
        call.response.header(HttpHeaders.Allow, listingFileMethods.joinToString { it.value })
        if (method == HttpMethod.Options) call.response.header(HttpHeaders.DAV, EVERYWHERE)
        call.respond(if (method == HttpMethod.Options) HttpStatusCode.OK else HttpStatusCode.MethodNotAllowed)
    }

    private fun resources(target: Target) = Resources(store, principals, user, target)

    /** What is at the target, which the user must be allowed to read. */
    private suspend fun findReadable(target: Target): Described {
        requireNotDenied(target, target.path, null, Privilege.Read)
        val resource = resources(target).find(target.path)?.takeIf { it.isCollection || !target.hasTrailingSlash }
            ?: throw DavException(HttpStatusCode.NotFound)
        if (resource.isReadable) return resource
        throw MissingPrivilegesException(listOf(MissingPrivilege(resource.href, Privilege.Read.label)))
    }

    private suspend fun get(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.Read)
        val resource = find(target)
        if (resource.isCollection) {
            if (call.request.queryParameters["action"] == "davmount") return mount(call, target)
            call.checkPreconditions(resource, isRead = true)
            return list(call, target, resource)
        }
        if (resource.redirect != null) throw DavException(HttpStatusCode.Forbidden) // RFC 4437 section 5
        sendContent(call, target)
    }

    private suspend fun sendContent(call: ApplicationCall, target: Target) {
        val version = VersionPath.parse(target.path)
        val content = store.open(version?.file ?: target.path, version?.id)
        content.stream.use {
            val range = call.range(content.resource)
            val isResumed = range != null && HttpHeaders.IfRange in call.request.headers
            call.validators(content.resource, isResumed)
            call.checkPreconditions(content.resource, isRead = true)
            call.response.header(HttpHeaders.AcceptRanges, "bytes")
            if (range == null) call.respondContent(HttpStatusCode.OK, target, content)
            else call.respondPart(range, target, content, isResumed)
        }
    }

    /** Sends a document that opens a collection in the user's WebDAV client (RFC 4709). */
    /**
     * Sends a page for browsers. It has no length, entity tag or date: RFC 4918 section 15 would want the first two as
     * properties of the collection too, and the date of a collection does not change with the files in it.
     */
    private suspend fun list(call: ApplicationCall, target: Target, collection: Resource) {
        call.contentLocation(target, isCollection = true)
        call.response.header(HttpHeaders.CacheControl, "private, no-cache") // it is for this user, and soon outdated
        // Another site could show the page as its own, and trick people into clicking on something here.
        call.response.header("Content-Security-Policy", "frame-ancestors 'self'")
        if (call.request.httpMethod == HttpMethod.Head) {
            return call.respondHead(HttpStatusCode.OK, listingContentType, length = null)
        }
        // Listed before the response starts, so that a failure can still set the status.
        val listing = Listing(target, collection, store.members(target.path), user, call.request.queryParameters)
        call.respondOutputStream(listingContentType) { bufferedWriter().also { listing.writeTo(it) }.flush() }
    }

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
            call.response.header(HttpHeaders.ContentLocation, target.href(target.path, false))
            call.validators(content.resource)
            call.respondContent(status, target, content)
        }
        return true
    }

    /** Where the request asks for a member to be put in the [collection], if it does (RFC 3648 section 6.1). */
    private suspend fun position(call: ApplicationCall, target: Target, collection: ResourcePath): Position? {
        val value = call.request.headers[POSITION] ?: return null
        require(target, collection, Privilege.Bind)
        return parsePosition(value)
    }

    private suspend fun put(call: ApplicationCall, target: Target) {
        val metadata = call.uploadMetadata()
        val existing = store.find(target.path, target)
        if (existing?.isCollection == true) return call.methodNotAllowed(existing)
        if (target.hasTrailingSlash) throw DavException(HttpStatusCode.Conflict)
        val parent = store.find(target.path.parent)

        // Checked again when the upload is complete. Checking now saves a pointless upload.
        val check = { resource: Resource? ->
            if (resource?.redirect != null) throw DavException(HttpStatusCode.Forbidden) // RFC 4437 section 5
            if (resource == null) require(target, target.path.parent, parent, Privilege.Bind)
            else require(target, target.path, resource, Privilege.WriteContent)
            call.checkPreconditions(resource)
        }
        check(existing)
        val result = store.put(
            target.path,
            metadata.contentType,
            metadata.properties,
            call.lockTokens,
            position(call, target, target.path.parent),
            metadata.modified,
            check,
        ) { call.receiveUpload(it) }
        call.confirmTime(result.resource)
        val status = if (result.created) HttpStatusCode.Created else HttpStatusCode.OK
        if (respondRepresentation(call, target, status, result.resource)) return
        result.resource.etag?.let { call.response.header(HttpHeaders.ETag, it) }
        call.respond(if (result.created) HttpStatusCode.Created else HttpStatusCode.NoContent)
    }

    /** Adds a member to a collection, under a name that kdav chooses (RFC 5995). */
    private suspend fun post(call: ApplicationCall, target: Target) {
        if (call.isFromAnotherSite) throw DavException(HttpStatusCode.Forbidden)
        require(target, target.path, Privilege.Bind)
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
            position(call, target, target.path),
            metadata.modified,
            { call.checkPreconditions(it) },
        ) { call.receiveUpload(it) }

        val created = target.member(member.name)
        call.response.header(HttpHeaders.Location, created.href(created.path, false))
        call.confirmTime(member.resource)
        if (respondRepresentation(call, created, HttpStatusCode.Created, member.resource)) return
        member.resource.etag?.let { call.response.header(HttpHeaders.ETag, it) }
        call.respond(HttpStatusCode.Created)
    }

    private suspend fun delete(call: ApplicationCall, target: Target) {
        require(target, target.path.parent, Privilege.Unbind)
        val depth = call.request.headers[HttpHeaders.Depth]
        if (find(target).isCollection && depth != null && !depth.equals("infinity", ignoreCase = true)) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        val failures = store.delete(target.path, call.lockTokens) { call.checkPreconditions(it) }
        if (failures.isEmpty()) call.respond(HttpStatusCode.NoContent) else call.respondFailures(target, failures)
    }

    private suspend fun copy(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.Read)
        val recurse = when (call.request.headers[HttpHeaders.Depth]?.lowercase()) {
            null, "infinity" -> true
            "0" -> false
            else -> if (find(target).isCollection) throw DavException(HttpStatusCode.BadRequest) else true
        }
        transfer(call, target) { destination, check ->
            val path = destination.path
            val parent = store.find(path.parent, target)
            val position = position(call, target, path.parent)
            val version = VersionPath.parse(target.path)
            val from = version?.file ?: target.path
            store.copy(from, path, recurse, call.lockTokens, position, version?.id) { source, replaced ->
                if (replaced != null) {
                    require(target, path, replaced, Privilege.WriteContent, Privilege.WriteProperties)
                }
                if (replaced == null) {
                    require(target, path.parent, parent, Privilege.Bind)
                } else if (replaced.isCollection != source.isCollection) {
                    require(target, path.parent, parent, Privilege.Bind, Privilege.Unbind)
                } else if (replaced.isCollection) {
                    // Its members are replaced one by one.
                    require(target, path, replaced, Privilege.Bind, Privilege.Unbind)
                }
                check(source, replaced)
            }
        }
    }

    private suspend fun move(call: ApplicationCall, target: Target) {
        require(target, target.path.parent, Privilege.Unbind)
        val depth = call.request.headers[HttpHeaders.Depth]
        if (depth != null && !depth.equals("infinity", ignoreCase = true) && find(target).isCollection) {
            throw DavException(HttpStatusCode.BadRequest)
        }
        transfer(call, target) { destination, check ->
            val collection = destination.path.parent
            val parent = store.find(collection, target)
            require(target, collection, parent, Privilege.Bind)
            val position = position(call, target, collection)
            store.move(target.path, destination.path, call.lockTokens, position) { source, replaced ->
                if (replaced != null) require(target, collection, parent, Privilege.Unbind)
                check(source, replaced)
            }
        }
    }

    private suspend fun transfer(
        call: ApplicationCall,
        target: Target,
        transfer: suspend (destination: Target, check: (Resource, Resource?) -> Unit) -> TransferResult,
    ) {
        val overwrite = call.overwrite
        val reference = call.request.headers[HttpHeaders.Destination] ?: throw DavException(HttpStatusCode.BadRequest)
        val destination = target.resolve(reference, call.host) ?: throw DavException(HttpStatusCode.BadGateway)
        val isCollection = find(target).isCollection
        val result = transfer(destination) { source, replaced ->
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
        require(target, target.path, Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "bind")
        requireCollection(call, target, "bind-into-collection")
        val source = source(call, target, request, "bind-source-exists")
        if (source.path.isFixed) throw DavException(HttpStatusCode.Forbidden, "binding-allowed")
        val new = newMember(target, request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "locked-overwrite-allowed",
        )
        val overwrite = call.overwrite
        val collection = store.find(target.path)
        val position = position(call, target, target.path)
        // What Linux can still refuse is a link to a file that the user neither owns nor may read and write.
        needed.clear()
        needed += MissingPrivilege(target.href(source.path, isCollection = false), Privilege.WriteContent.label)
        val isNew = withBindingConditions(target, "bind-source-exists", locks) {
            store.bind(source.path, new.path, call.lockTokens, position) { _, replaced ->
                checkOverwrite(replaced, overwrite)
                if (replaced != null) require(target, target.path, collection, Privilege.Unbind)
            }
        }
        call.respondBinding(new, isNew, isCollection = false)
    }

    /** Moves a resource into a collection, all at once or not at all (RFC 5842 section 6). */
    private suspend fun rebind(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.Bind)
        val request = BindingRequest(call.receiveXml(), "rebind")
        requireCollection(call, target, "rebind-into-collection")
        val source = source(call, target, request, "rebind-source-exists")
        if (source.path.isFixed) throw DavException(HttpStatusCode.Forbidden)
        if (target.path.isWithin(source.path)) throw DavException(HttpStatusCode.Forbidden, "cycle-allowed")
        val new = newMember(target, request)
        val locks = LockConditions(
            target.path to "locked-update-allowed",
            new.path to "protected-url-modification-allowed",
            source.path.parent to "locked-source-collection-update-allowed",
            source.path to "protected-source-url-deletion-allowed",
        )
        require(target, source.path.parent, Privilege.Unbind)
        val overwrite = call.overwrite
        val collection = store.find(target.path)
        val position = position(call, target, target.path)
        val result = withBindingConditions(target, "rebind-source-exists", locks) {
            val result = store.move(source.path, new.path, call.lockTokens, position) { _, replaced ->
                checkOverwrite(replaced, overwrite)
                if (replaced != null) require(target, target.path, collection, Privilege.Unbind)
            }
            result.also { result.failures.firstOrNull()?.let { throw MemberException(it) } }
        }
        call.respondBinding(new, result.created, result.resource?.isCollection == true)
    }

    /** Removes a resource from a collection, all at once or not at all (RFC 5842 section 5). */
    private suspend fun unbind(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.Unbind)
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
        val collection = store.find(target.path, target) ?: throw DavException(HttpStatusCode.NotFound, condition)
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
        if (source.path.isFixed) return source
        val resource = store.find(source.path, target)
        val isFound = resource != null && (resource.isCollection || !source.hasTrailingSlash)
        return if (isFound) source else throw DavException(HttpStatusCode.Conflict, condition)
    }

    private fun newMember(collection: Target, request: BindingRequest): Target =
        request.member(collection) ?: throw DavException(HttpStatusCode.Forbidden, "name-allowed")

    private fun checkOverwrite(replaced: Resource?, overwrite: Boolean) {
        if (replaced != null && !overwrite) throw DavException(HttpStatusCode.PreconditionFailed, "can-overwrite")
    }

    private suspend fun mkcol(call: ApplicationCall, target: Target) {
        require(target, target.path.parent, Privilege.Bind)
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
        val position = position(call, target, target.path.parent)
        store.createCollection(target.path, properties, call.lockTokens, orderingType, position)
        emptyMap()
    } catch (e: StoreException) {
        if (changes.isEmpty() || e.reason.status != HttpStatusCode.InsufficientStorage) throw e
        changes.associate { it.name to Refusal(e.reason.status, e.condition) }
    }

    /** RFC 4437 section 6. */
    private suspend fun createRedirect(call: ApplicationCall, target: Target) {
        require(target, target.path.parent, Privilege.Bind)
        val request = RedirectRequest(call.receiveXml(), "mkredirectref")
        val redirect = Redirect(
            request.target ?: throw DavException(HttpStatusCode.BadRequest),
            isPermanent = request.isPermanent ?: false,
        )
        withRedirectConditions(target) {
            if (store.find(target.path) != null) throw StoreException(Reason.AlreadyExists)
            call.checkPreconditions(null)
            val position = position(call, target, target.path.parent)
            store.createRedirect(target.path, redirect, call.lockTokens, position)
        }
        call.respond(HttpStatusCode.Created)
    }

    /** RFC 4437 section 7. */
    private suspend fun updateRedirect(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteProperties)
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
        // For caches, whether or not there are any preferences (RFC 7240 section 2).
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.depth(default = Int.MAX_VALUE)
        val resource = findReadable(target)
        val request = parsePropfind(call.receiveXml())
        val resources = resources(target)
        // Listed before the response starts, so that a failure can still set the status.
        val members = if (resource.isCollection && depth > 0) resources.members(resource) else emptyList()
        call.contentLocation(target, resource.isCollection)

        val style = call.answerStyle()
        val excludesRoot = depth > 0 && call.preferences.excludesRoot
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing }, DEPTH_NOROOT.takeIf { excludesRoot })
        call.respondMultiStatus {
            fun write(found: Described) =
                answer(found, style) { properties(request, found, omitMissing = style.omitsMissing) }
            if (!excludesRoot) write(resource)
            resources.walk(members, recurse = depth > 1) { write(it) }
        }
    }

    private fun ApplicationCall.answerStyle() =
        AnswerStyle(server, host, showsReferences = appliesToReferences, omitsMissing = preferences.isMinimal)

    /** RFC 3253 section 3.6. */
    private suspend fun report(call: ApplicationCall, target: Target) {
        call.response.header(HttpHeaders.Vary, PREFER)
        val depth = call.depth(default = 0)
        val resource = findReadable(target)
        val report = parseReport(call.receiveXml(), resource)
        // The others say that it has to be 0. A file has no members that it could make a difference for.
        val canHaveDepth = report is Report.Expansion || report is Report.VersionTree
        if (depth > 0 && !canHaveDepth) throw DavException(HttpStatusCode.BadRequest)
        if (report == Report.SearchableProperties) {
            return call.respondXml(HttpStatusCode.OK, "principal-search-property-set") { searchableProperties() }
        }
        val resources = resources(target)
        val needsMembers = report is Report.PrincipalMatch || depth > 0 && resource.isCollection
        val versions =
            if (report is Report.VersionTree) resources.versions(resource as LocatedResource) else emptyList()
        val members = if (needsMembers) resources.members(resource) else emptyList()
        val synced = (report as? Report.Sync)?.let {
            store.changes(target.path, it.token, it.recurse, it.limit)
                ?: throw DavException(HttpStatusCode.Forbidden, "valid-sync-token")
        }
        val style = call.answerStyle()
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing })
        call.respondMultiStatus {
            val writer = ReportWriter(this, resources, principals, style)
            when (report) {
                is Report.Expansion -> {
                    writer.expansion(resource, report.properties)
                    resources.walk(members, recurse = depth > 1) { writer.expansion(it, report.properties) }
                }
                is Report.AclPrincipals -> writer.aclPrincipals(resource, report.properties)
                is Report.PrincipalMatch -> writer.matches(members, report.property, report.properties)
                is Report.PrincipalSearch -> writer.search(resource, report)
                is Report.Sync -> writer.sync(resource, report, checkNotNull(synced))
                is Report.VersionTree -> writer.versions(versions, report.properties)
                Report.SearchableProperties -> Unit // answered above
            }
        }
    }

    /** RFC 5323 section 2. */
    private suspend fun search(call: ApplicationCall, target: Target) {
        val arbiter = findReadable(target)
        val request = parseSearch(call.receiveXml())
        val resources = resources(target)
        val places = searchPlaces(call, target, resources, request.scopes)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        if (request !is SearchRequest.Query) return call.respondMultiStatus {
            for (place in places) response(place.resource.href) {
                status(HttpStatusCode.OK)
                element(dav("query-schema")) { basicSearchSchema() }
            }
        }
        val style = call.answerStyle()
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing })
        call.respondMultiStatus {
            val isComplete = Search(resources, request, places).run { found ->
                response(found.href) {
                    if (found.isReadable) properties(request.properties, found, style.omitsMissing)
                    else unreadable(found, request.properties.named)
                }
            }
            if (!isComplete) response(arbiter.href) { status(HttpStatusCode.InsufficientStorage) }
        }
    }

    /** Finds the [scopes] before the response starts, so that a problem with them can still set the status. */
    private suspend fun searchPlaces(
        call: ApplicationCall,
        target: Target,
        resources: Resources,
        scopes: List<SearchScope>,
    ): List<SearchPlace> {
        val problems = mutableListOf<Pair<SearchScope, HttpStatusCode>>()
        val places = mutableMapOf<ResourcePath, List<SearchPlace>>()
        // The ones that go deepest first, so that others with the same URL have nothing to add.
        for (scope in scopes.sortedByDescending { it.depth }) {
            try {
                val resource = findReadable(resolve(call, target, scope.href))
                val others = places[resource.path].orEmpty()
                if (others.any { it.scope.covers(scope) }) continue
                val members = if (resource.isCollection && scope.depth > 0) resources.members(resource) else emptyList()
                places[resource.path] = others + SearchPlace(scope, resource, members)
            } catch (e: DavException) {
                problems += scope to e.status
            } catch (e: StoreException) {
                problems += scope to e.reason.status
            }
        }
        if (problems.isNotEmpty()) throw InvalidScopesException(problems)
        return places.values.flatten()
    }

    /** What a [reference] in the body of a request for [target] means (RFC 5323 section 5.4.1). */
    private fun resolve(call: ApplicationCall, target: Target, reference: String): Target {
        val base = UriReference.parse(call.server + target.href(target.path, target.hasTrailingSlash))
        val url = UriReference.parse(reference)?.resolve(checkNotNull(base))
            ?: throw DavException(HttpStatusCode.BadRequest)
        val isHttp = listOf("http://", "https://").any { url.startsWith(it, ignoreCase = true) }
        return (if (isHttp) target.resolve(url, call.host) else null) ?: throw DavException(HttpStatusCode.BadGateway)
    }

    /** RFC 3744 section 8.1. */
    private suspend fun acl(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteAcl)
        val resource = find(target)
        val request = AclRequest(call.receiveXml(), target, call.host)
        call.checkPreconditions(resource)
        store.updatePermissions(target.path, call.lockTokens) { current ->
            call.checkPreconditions(current)
            // Only missing if the application does not allow native calls.
            val permissions = current.permissions ?: throw DavException(HttpStatusCode.NotImplemented)
            request.permissions(permissions, principals)
        }
        call.respond(HttpStatusCode.OK)
    }

    /** RFC 3253 section 3.5. */
    private suspend fun versionControl(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteProperties)
        optionalElement(call.receiveXml(), "version-control")
        val file = find(target)
        if (VERSION_CONTROL !in file.methods) return call.methodNotAllowed(file)
        withVersionKept("put-under-version-control") {
            store.addVersion(target.path, call.lockTokens) {
                call.checkPreconditions(it)
                it.versions == null
            }
        }
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respond(HttpStatusCode.OK)
    }

    /** Makes a new version of a file that has been changed (RFC 3253 section 4.4). */
    private suspend fun checkIn(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteProperties)
        val request = optionalElement(call.receiveXml(), "checkin")
        val file = find(target)
        if (CHECKIN !in file.methods) return call.methodNotAllowed(file)
        val keepsCheckedOut = request?.child(dav("keep-checked-out")) != null
        if (keepsCheckedOut) throw DavException(HttpStatusCode.Forbidden, "keep-checked-out")
        val version = withVersionKept("create-version") {
            store.addVersion(target.path, call.lockTokens) {
                call.checkPreconditions(it)
                val isCheckedOut = it.versions?.isCheckedIn == false
                if (!isCheckedOut) throw DavException(HttpStatusCode.Conflict, "must-be-checked-out")
                true
            }
        }
        val path = VersionPath(target.path, checkNotNull(version).id).path
        call.response.header(HttpHeaders.Location, target.href(path, isCollection = false))
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respond(HttpStatusCode.Created)
    }

    /** Goes back to another version of a file (RFC 3253 section 7.1). */
    private suspend fun update(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteContent, Privilege.WriteProperties)
        val request = UpdateRequest(call.receiveXml())
        val file = find(target)
        if (UPDATE !in file.methods) return call.methodNotAllowed(file)
        val condition = "update-content-and-properties"
        val source = target.resolve(request.version, call.host)?.path
        val version = source?.let { VersionPath.parse(it) } ?: throw DavException(HttpStatusCode.Forbidden, condition)
        require(target, source, Privilege.Read)
        val resource = withVersionKept(condition) {
            store.restoreVersion(target.path, version.id, call.lockTokens) {
                call.checkPreconditions(it)
                val versions = it.versions
                // Going back would lose what is in no version yet.
                if (versions?.isCheckedIn != true) throw DavException(HttpStatusCode.Conflict, "must-be-checked-in")
                val isOwn = version.file == target.path && versions.all.any { own -> own.id == version.id }
                if (!isOwn) throw DavException(HttpStatusCode.Forbidden, condition)
            }
        }
        val updated = LocatedResource(target, target.path, resource, user)
        val style = call.answerStyle()
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing && request.properties != null })
        call.respondMultiStatus {
            ReportWriter(this, resources(target), principals, style).run {
                response(updated.href) { propertiesOrStatus(updated, request.properties) }
            }
        }
    }

    /** Fails with [condition] if [block] could not keep a version. */
    private suspend fun <T> withVersionKept(condition: String, block: suspend () -> T): T = try {
        block()
    } catch (e: StoreException) {
        if (e.reason != Reason.VersionNotKept) throw e
        throw DavException(HttpStatusCode.Conflict, condition)
    }

    private suspend fun proppatch(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteProperties)
        val changes = parseProppatch(call.receiveXml())
        val resource = find(target)
        call.checkPreconditions(resource)
        val refusals = changes.mapNotNull { change -> change.refusal(resource)?.let { change.name to it } }.toMap()
            .ifEmpty { updateProperties(call, target, changes, changes.fileTime.takeIf { resource.canChangeFile }) }
        if (refusals.isEmpty() && call.preferences.isMinimal) {
            call.preferencesApplied(MINIMAL)
            return call.respond(HttpStatusCode.NoContent)
        }
        call.contentLocation(target, resource.isCollection)
        call.respondMultiStatus {
            response(target.href(target.path, resource.isCollection)) { outcome(changes, refusals) }
        }
    }

    /**
     * Makes all of [changes] or none of them, returning why if they could not be stored. They give a file the
     * modification time [modified].
     */
    private suspend fun updateProperties(
        call: ApplicationCall,
        target: Target,
        changes: List<PropertyChange>,
        modified: Instant?,
    ): Map<QName, Refusal> = try {
        store.updateProperties(target.path, call.lockTokens, modified, changes.isExecutable) { current ->
            call.checkPreconditions(current)
            current.properties.after(changes)
        }
        emptyMap()
    } catch (e: StoreException) {
        if (e.reason in setOf(Reason.NotFound, Reason.NotPermitted, Reason.Locked)) throw e
        changes.associate { it.name to Refusal(e.reason.status, e.condition) }
    }

    /** Changes the order of a collection's members (RFC 3648 section 7). */
    private suspend fun orderpatch(call: ApplicationCall, target: Target) {
        require(target, target.path, Privilege.WriteProperties)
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
        if (target.hasTrailingSlash && store.find(target.path, target)?.isCollection != true) {
            throw DavException(HttpStatusCode.Conflict)
        }
        val collection = target.path.parent
        val parent = store.find(collection, target)
        val result = try {
            store.lock(target.path, request, call.lockTokens, position(call, target, collection)) {
                if (it == null) require(target, collection, parent, Privilege.Bind)
                else require(target, target.path, it, Privilege.WriteContent)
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
        val submitted = store.find(target.path, target)?.locks.orEmpty().filter { it.token in call.lockTokens }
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
        call.checkPreconditions(store.find(target.path, target))
        val isDone = try {
            store.unlock(target.path, token)
        } catch (e: StoreException) {
            if (e.reason != Reason.Forbidden) throw e
            // It is another user's lock (RFC 3744 section 3.5).
            val isCollection = store.find(target.path)?.isCollection == true
            throw MissingPrivilegesException(
                listOf(MissingPrivilege(target.href(target.path, isCollection), "unlock")),
            )
        }
        if (!isDone) throw DavException(HttpStatusCode.Conflict, NOT_IN_SCOPE)
        call.respond(HttpStatusCode.NoContent)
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
            REPORT to WebDavHandler::report,
            SEARCH to WebDavHandler::search,
            ACL to WebDavHandler::acl,
            VERSION_CONTROL to WebDavHandler::versionControl,
            CHECKIN to WebDavHandler::checkIn,
            UPDATE to WebDavHandler::update,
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
        reason == Reason.NamedPermissionsNotSupported -> "allowed-principal"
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

private class UploadMetadata(
    val contentType: String?,
    val properties: Map<QName, Element>,
    val modified: Instant?,
)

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
    return UploadMetadata(contentType, properties, request.headers.fileTime)
}

/** Tells a client that asked for it that the [resource] it has uploaded kept its modification time. */
private fun ApplicationCall.confirmTime(resource: Resource) {
    if (request.headers.isKeptBy(resource)) response.header(OC_MTIME, "accepted")
}

private suspend fun ApplicationCall.receiveUpload(sink: WritableByteChannel) {
    val received = receiveChannel().copyTo(sink)
    val expected = request.contentLength()
    if (expected != null && received != expected) throw DavException(HttpStatusCode.BadRequest)
}

/** With [isResumed], the client has the rest of the file and its headers, and needs only the entity tag. */
private fun ApplicationCall.validators(resource: Resource, isResumed: Boolean = false) {
    resource.etag?.let { response.header(HttpHeaders.ETag, it) }
    if (!isResumed) response.header(HttpHeaders.LastModified, resource.lastModified)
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

/** The part of the file that a GET asks for. Null for all of it. */
private fun ApplicationCall.range(resource: Resource): LongRange? {
    if (request.httpMethod != HttpMethod.Get) return null
    val header = request.headers.getAll(HttpHeaders.Range)?.singleOrNull() ?: return null
    // This can also be a date. But a file can change twice in one second, so that would not be reliable enough
    // (RFC 9110 section 13.1.5).
    val validator = request.headers[HttpHeaders.IfRange]
    if (validator != null && (validator != resource.etag || validator.startsWith("W/"))) return null
    return parseRange(header, resource.length)
}

/** Sends only this [range] of the [content], or 416 if that is empty (RFC 9110 sections 15.3.7 and 15.5.17). */
private suspend fun ApplicationCall.respondPart(
    range: LongRange,
    target: Target,
    content: Content,
    isResumed: Boolean,
) {
    val resource = content.resource
    if (range.isEmpty()) {
        response.header(HttpHeaders.ContentRange, "bytes */${resource.length}")
        return respond(HttpStatusCode.RequestedRangeNotSatisfiable)
    }
    response.header(HttpHeaders.ContentRange, "bytes ${range.first}-${range.last}/${resource.length}")
    val length = range.last - range.first + 1
    if (!isResumed) resource.contentLanguage?.let { response.header(HttpHeaders.ContentLanguage, it) }
    val type = if (isResumed) null else resource.contentTypeAt(target.path)
    // Not respondOutputStream, which makes up a type if there is none.
    respond(object : OutgoingContent.WriteChannelContent() {
        override val status = HttpStatusCode.PartialContent
        override val contentLength = length
        override val contentType = type
        override suspend fun writeTo(channel: ByteWriteChannel) = withContext(Dispatchers.IO) {
            content.stream.skipNBytes(range.first)
            channel.toOutputStream().use { content.stream.copyTo(it, length) }
        }
    })
}

/** Copies this many bytes, or all there are if a program other than kdav has made the file shorter. */
private fun InputStream.copyTo(output: OutputStream, length: Long) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var left = length
    while (left > 0) {
        val count = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (count < 0) return
        output.write(buffer, 0, count)
        left -= count
    }
}

/** Answers a HEAD request, for which GET would send this [length] and [type]. */
private suspend fun ApplicationCall.respondHead(status: HttpStatusCode, type: ContentType, length: Long?) =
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

private fun ApplicationCall.depth(default: Int): Int = when (request.headers[HttpHeaders.Depth]?.lowercase()) {
    null -> default
    "0" -> 0
    "1" -> 1
    "infinity" -> Int.MAX_VALUE
    else -> throw DavException(HttpStatusCode.BadRequest)
}

private val Reason.status: HttpStatusCode
    get() = when (this) {
        Reason.NotFound -> HttpStatusCode.NotFound
        Reason.ParentNotFound, Reason.NotOrdered, Reason.VersionNotKept -> HttpStatusCode.Conflict
        Reason.AlreadyExists, Reason.IsCollection -> HttpStatusCode.MethodNotAllowed
        Reason.Forbidden, Reason.NotPermitted, Reason.NamedPermissionsNotSupported, Reason.NameNotAllowed,
        Reason.PositionNotFound,
        -> HttpStatusCode.Forbidden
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
        isCollection -> commonMethods +
            listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Post, BIND, UNBIND, REBIND, ORDERPATCH)
        else -> commonMethods + listOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Put) +
            if (canHaveVersions) listOf(VERSION_CONTROL, CHECKIN, UPDATE) else emptyList()
    }

/** Whether nothing can be done to change where this is: it is the path of a principal or a version. */
private val ResourcePath.isFixed: Boolean get() = isWithin(Principals.ROOT) || isWithin(VersionPath.ROOT)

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
        when (error) {
            is MissingPrivilegesException -> needPrivileges(error.missing)
            is InvalidScopesException -> element(dav(error.condition)) {
                for ((scope, status) in error.scopes) response(scope.href) { status(status) }
            }
            else -> condition(error.condition, error.href)
        }
    }
}

/** Reports the locks that cover [resource], as LOCK must. */
private suspend fun ApplicationCall.respondLocks(status: HttpStatusCode, target: Target, resource: Resource) {
    contentLocation(target, resource.isCollection)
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
private fun ApplicationCall.contentLocation(target: Target, isCollection: Boolean) {
    if (isCollection && !target.hasTrailingSlash) {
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
