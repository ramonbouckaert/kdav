package io.bouckaert.kdav.protocol.method.lock

import io.bouckaert.kdav.protocol.access.privilege.MissingPrivilege
import io.bouckaert.kdav.protocol.access.privilege.MissingPrivilegesException
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.IfHeader
import io.bouckaert.kdav.protocol.condition.NOT_IN_SCOPE
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.http.UNLOCK
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond

/** Removes a lock. */
internal object UnlockMethod : DavMethod {
    override val name = UNLOCK
    override val takesBody = false

    private val codedUrl = Regex(IfHeader.CODED_URL)

    override suspend fun Exchange.answer() {
        val header = call.request.headers[HttpHeaders.LockToken].orEmpty().trim()
        val token = if (codedUrl.matches(header)) header.trim('<', '>') else badRequest()
        val resource = store.find(target.path, urls)
        val lock = resource?.locks.orEmpty().find { it.token == token }
        // It matters more if there is no such lock, or if it is another user's.
        if (lock != null && lock.creator == user?.name) call.checkPreconditions(resource)
        val isDone = try {
            store.unlock(target.path, token)
        } catch (e: StoreException) {
            if (e.reason != Reason.Forbidden) throw e
            // It is another user's lock (RFC 3744 section 3.5).
            val isCollection = store.find(target.path)?.isCollection == true
            throw MissingPrivilegesException(
                listOf(MissingPrivilege(urls.href(target.path, isCollection), "unlock")),
            )
        }
        if (!isDone) conflict(NOT_IN_SCOPE)
        call.respond(HttpStatusCode.NoContent)
    }
}
