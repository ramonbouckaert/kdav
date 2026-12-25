package io.bouckaert.kdav.protocol.method.lock

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.NOT_IN_SCOPE
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.http.LOCK
import io.bouckaert.kdav.protocol.http.isInfinite
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.lock.parseLockInfo
import io.bouckaert.kdav.protocol.lock.parseTimeout
import io.bouckaert.kdav.protocol.lock.respondLocks
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.protocol.response.failure
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.storage.MemberException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import java.time.Duration

/** Locks a resource, or without a body refreshes a lock. */
internal object LockMethod : DavMethod {
    override val name = LOCK

    override suspend fun Exchange.answer() {
        val body = call.receiveXml()
        val timeout = parseTimeout(call.request.headers[HttpHeaders.Timeout])
        if (body.isEmpty()) return refresh(timeout)

        val request = parseLockInfo(body, isInfinite = call.isInfinite ?: badRequest(), timeout)
        // Locking an unmapped URL creates a file, and a URL that ends in a slash can only name a collection.
        if (target.hasTrailingSlash && store.find(target.path, urls)?.isCollection != true) conflict()
        val parent = store.find(target.path.parent, urls)
        val result = try {
            store.lock(target.path, request, call.lockTokens, position(target.parent)) {
                if (it == null) rights.require(target.parent, parent, Privilege.Bind)
                else rights.require(target, it, Privilege.WriteContent)
                call.checkPreconditions(it)
            }
        } catch (e: MemberException) {
            return call.respondMultiStatus {
                failure(urls, e.member)
                response(urls.href(target.path, isCollection = true)) { status(HttpStatusCode.FailedDependency) }
            }
        }
        call.response.header(HttpHeaders.LockToken, "<${result.lock.token}>")
        respondLocks(if (result.created) HttpStatusCode.Created else HttpStatusCode.OK, result.resource)
    }

    private suspend fun Exchange.refresh(timeout: Duration) {
        if (call.lockTokens.isEmpty()) badRequest()
        val submitted = store.find(target.path, urls)?.locks.orEmpty().filter { it.token in call.lockTokens }
        if (submitted.size > 1) badRequest() // only one may be refreshed at a time
        val token = submitted.firstOrNull()?.token
        if (token == null || !store.refreshLock(target.path, token, timeout)) {
            throw DavException(HttpStatusCode.PreconditionFailed, NOT_IN_SCOPE)
        }
        respondLocks(HttpStatusCode.OK, find())
    }
}
