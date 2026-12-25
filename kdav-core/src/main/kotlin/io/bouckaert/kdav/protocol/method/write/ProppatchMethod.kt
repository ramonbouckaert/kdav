package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.exchange.contentLocation
import io.bouckaert.kdav.protocol.http.MINIMAL
import io.bouckaert.kdav.protocol.http.PROPPATCH
import io.bouckaert.kdav.protocol.http.preferences
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRules
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.protocol.property.update.after
import io.bouckaert.kdav.protocol.property.update.canChangeFile
import io.bouckaert.kdav.protocol.property.update.fileTime
import io.bouckaert.kdav.protocol.property.update.isExecutable
import io.bouckaert.kdav.protocol.property.update.outcome
import io.bouckaert.kdav.protocol.property.update.parseProppatch
import io.bouckaert.kdav.protocol.response.condition
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import java.time.Instant
import javax.xml.namespace.QName

/** Sets and removes properties, as far as the [rules] allow it. */
internal class ProppatchMethod(private val rules: PropertyRules) : DavMethod {
    override val name = PROPPATCH

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteProperties)
        val changes = parseProppatch(call.receiveXml())
        val resource = find()
        call.checkPreconditions(resource)
        val refusals = rules.refusals(changes, resource)
            .ifEmpty { make(changes, changes.fileTime.takeIf { resource.canChangeFile }) }
        if (refusals.isEmpty() && call.preferences.isMinimal) {
            call.preferencesApplied(MINIMAL)
            return call.respond(HttpStatusCode.NoContent)
        }
        contentLocation(resource.isCollection)
        call.respondMultiStatus {
            response(urls.href(target.path, resource.isCollection)) { outcome(changes, refusals) }
        }
    }

    /**
     * Makes all of [changes] or none of them, returning why if they could not be stored. They give a file the
     * modification time [modified].
     */
    private suspend fun Exchange.make(changes: List<PropertyChange>, modified: Instant?): Map<QName, Refusal> = try {
        store.updateProperties(target.path, call.lockTokens, modified, changes.isExecutable) { current ->
            call.checkPreconditions(current)
            current.properties.after(changes)
        }
        emptyMap()
    } catch (e: StoreException) {
        if (e.reason in setOf(Reason.NotFound, Reason.NotPermitted, Reason.Locked)) throw e
        changes.associate { it.name to Refusal(e.reason.status, e.condition) }
    }
}
