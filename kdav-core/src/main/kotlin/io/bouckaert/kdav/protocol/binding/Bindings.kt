package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.failure.notFound
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond

/** Whether nothing can be done to change where this is: it is the path of a principal. */
internal val ResourcePath.isFixed: Boolean get() = isWithin(Principals.ROOT)

/** The target. Fails with [condition] unless it is a collection that meets the request's conditions. */
internal suspend fun Exchange.requireCollection(condition: String): Resource {
    val collection = store.find(target.path, urls) ?: notFound(condition)
    if (!collection.isCollection) forbidden(condition)
    call.checkPreconditions(collection)
    return collection
}

/** The resource that a BIND or REBIND is about. If it does not exist, the request fails with [condition]. */
internal suspend fun Exchange.source(request: BindingRequest, condition: String): Target {
    val source = urls.resolve(request.href) ?: forbidden("cross-server-binding")
    if (source.path.isFixed) return source
    val resource = store.find(source.path, urls)
    val isFound = resource != null && (resource.isCollection || !source.hasTrailingSlash)
    return if (isFound) source else conflict(condition)
}

/** What a BIND or REBIND adds to its target. */
internal fun Exchange.newMember(request: BindingRequest): Target =
    request.member(target) ?: forbidden("name-allowed")

/** Fails if a BIND or REBIND may not put something in the place of what is [replaced] in [collection], its target. */
internal fun Exchange.checkOverwrite(collection: Resource, replaced: Resource?, overwrite: Boolean) {
    if (replaced == null) return
    if (!overwrite) throw DavException(HttpStatusCode.PreconditionFailed, "can-overwrite")
    rights.require(target, collection, Privilege.Unbind)
}

/** Reports a successful BIND or REBIND. A body would have to be of a kind that RFC 5842 leaves empty. */
internal suspend fun Exchange.respondBinding(new: Target, isNew: Boolean, isCollection: Boolean) {
    if (isNew) call.response.header(HttpHeaders.Location, urls.href(new.path, isCollection))
    call.respond(if (isNew) HttpStatusCode.Created else HttpStatusCode.NoContent)
}
