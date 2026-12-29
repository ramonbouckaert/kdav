package io.bouckaert.kdav.protocol

import io.bouckaert.kdav.User
import io.bouckaert.kdav.linuxUser
import io.bouckaert.kdav.protocol.access.principal.PrincipalFinder
import io.bouckaert.kdav.protocol.access.principal.Principals
import io.bouckaert.kdav.protocol.access.privilege.MissingPrivilegesException
import io.bouckaert.kdav.protocol.access.privilege.UserRights
import io.bouckaert.kdav.protocol.condition.checkIfHeader
import io.bouckaert.kdav.protocol.content.respondRepresentation
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.ConditionFailedException
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.checkBody
import io.bouckaert.kdav.protocol.http.checkHost
import io.bouckaert.kdav.protocol.http.host
import io.bouckaert.kdav.protocol.http.readMethods
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.answerWith
import io.bouckaert.kdav.protocol.method.methodNotAllowed
import io.bouckaert.kdav.protocol.redirect.appliesToReferences
import io.bouckaert.kdav.protocol.redirect.redirect
import io.bouckaert.kdav.protocol.resource.RequestResources
import io.bouckaert.kdav.protocol.response.condition
import io.bouckaert.kdav.protocol.response.href
import io.bouckaert.kdav.protocol.response.respondError
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.protocol.url.Target
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.SystemUser
import io.bouckaert.kdav.uri.decodeURLPartOrNull
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond

/**
 * Answers requests for everything in the [store], and for what else has a URL beneath the same root. With [isSecure],
 * every client uses HTTPS. Whoever is logged in can find out about the Linux users that are [known].
 */
internal class WebDavTree(
    private val store: ResourceStore,
    private val isSecure: Boolean,
    private val known: Collection<SystemUser>,
) {
    /**
     * Answers a [call] from [user], if it is known who they are. The last [count] segments of its path are beneath the
     * root of this tree.
     */
    suspend fun answer(call: ApplicationCall, user: User?, count: Int) {
        val store = if (user == null) store else store.actingAs(user)
        val method = Protocol.methods[call.request.httpMethod] ?: return call.respond(HttpStatusCode.NotImplemented)
        try {
            call.checkHost()
            val exchange = exchange(call, user, store, count)
            try {
                exchange.answer(method, excess = count - exchange.target.path.segments.size)
            } catch (e: StoreException) {
                exchange.refuse(e)
            } catch (e: ConditionFailedException) {
                val hasOtherBody = e.condition != null || call.request.httpMethod in readMethods
                if (hasOtherBody || !exchange.respondRepresentation(exchange.target, e.status)) throw e
            }
        } catch (e: DavException) {
            call.respondError(e)
        }
    }

    /**
     * A [call] whose path has [count] segments beneath the root. The target is what these lead to, up to the first that
     * cannot be the name of anything.
     */
    private fun exchange(call: ApplicationCall, user: User?, store: ResourceStore, count: Int): Exchange {
        val path = call.request.path()
        if (path.any { it !in '!'..'~' }) badRequest() // RFC 9112 section 3.2
        val encoded = path.split('/').filter { it.isNotEmpty() }
        val prefix = encoded.dropLast(count).joinToString("") { "/$it" }
        val segments = encoded.takeLast(count).map { it.decodeURLPartOrNull() ?: badRequest() }
        val urls = Urls(if (isSecure) "https" else call.request.origin.scheme, call.host, prefix)
        val target = Target(ResourcePath(segments.takeWhile { ResourcePath.isLegal(it) }), path.endsWith('/'))
        val principals = Principals(known, user?.linuxUser)
        val finder = PrincipalFinder(store, principals, urls, user, Protocol.propertiesOfPrincipals)
        val resources = RequestResources(store, finder, urls, user, Protocol.propertiesOfResources)
        return Exchange(call, target, urls, user, store, UserRights(store, user, urls), resources, principals)
    }

    /** Says why the store has failed. */
    private suspend fun Exchange.refuse(e: StoreException): Nothing {
        val missing = if (e.reason == Reason.NotPermitted) rights.missing(e) else emptyList()
        if (missing.isNotEmpty()) throw MissingPrivilegesException(missing)
        if (e.reason.status == HttpStatusCode.MethodNotAllowed) {
            // Something has only just taken the name. The client has to hear what works there now.
            val resource = try {
                store.find(target.path)
            } catch (other: StoreException) {
                refuse(other)
            }
            methodNotAllowed(resource)
        }
        throw DavException(e.reason.status, e.condition, e.href(urls))
    }

    /** Answers a request for the target, or for a path that goes on after it with an [excess] of segments. */
    private suspend fun Exchange.answer(method: DavMethod, excess: Int) {
        val found = store.findRedirect(target.path)
        val below = target.path.segments.size + excess - (found?.path?.segments?.size ?: 0)
        val isForReference = found != null && below == 0 && call.appliesToReferences
        // Before looking at any conditions, which are for whatever is at the other URL (RFC 9110 section 13.2.1).
        if (found != null && !isForReference) return redirect(found, below)
        if (excess > 0) badRequest()
        call.checkBody(method.takesBody)
        checkIfHeader()
        val reserved = Protocol.reserved.find { target.path.isWithin(it.root) }
        when {
            reserved != null -> with(reserved) { answer(method) }
            // The target of a reference can be a collection, so clients may well add a slash.
            isForReference -> withoutTrailingSlash().answerWith(method)
            else -> answerWith(method)
        }
    }
}
