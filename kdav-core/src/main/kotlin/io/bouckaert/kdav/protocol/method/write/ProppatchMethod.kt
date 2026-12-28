package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.content.validators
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
import io.bouckaert.kdav.protocol.property.update.refusedFor
import io.bouckaert.kdav.protocol.resource.hasContent
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.storage.Resource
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
        val resource = find(Privilege.WriteProperties)
        val changes = parseProppatch(call.receiveXml())
        call.checkPreconditions(resource)
        var changed: Resource? = null
        val refusals = rules.refusals(changes, resource).ifEmpty {
            // A client that knows only seconds must not take away the rest if the time is still the same.
            val time = changes.fileTime?.takeIf { resource.canChangeFile && !it.isTimeOf(resource.modified) }
            make(changes, time?.time) { changed = it }
        }
        if (refusals.isEmpty() && call.preferences.isMinimal) {
            call.preferencesApplied(MINIMAL)
            // The time of a file is part of its version, so the client would have to ask for the new one.
            changed?.takeIf { it.hasContent }?.let { call.validators(it, coding = null) }
            return call.respond(HttpStatusCode.NoContent)
        }
        contentLocation(resource.isCollection)
        call.respondMultiStatus {
            write { response(urls.href(target.path, resource.isCollection)) { outcome(changes, refusals) } }
        }
    }

    /**
     * Makes all of [changes] or none of them, returning why if they could not be stored. They give a file the
     * modification time [modified]. [done] gets the resource as it is then.
     */
    private suspend fun Exchange.make(
        changes: List<PropertyChange>,
        modified: Instant?,
        done: (Resource) -> Unit,
    ): Map<QName, Refusal> = try {
        val changed = store.updateProperties(target.path, call.lockTokens, modified, changes.isExecutable) { current ->
            call.checkPreconditions(current)
            current.properties.after(changes)
        }
        done(changed)
        emptyMap()
    } catch (e: StoreException) {
        if (e.reason in setOf(Reason.NotFound, Reason.NotPermitted, Reason.Locked)) throw e
        changes.refusedFor(e)
    }
}
