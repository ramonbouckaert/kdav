package io.bouckaert.kdav.protocol.method.namespace

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.content.exactlyModified
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.http.MINIMAL
import io.bouckaert.kdav.protocol.http.MKCOL
import io.bouckaert.kdav.protocol.http.hasXmlBody
import io.bouckaert.kdav.protocol.http.preferences
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.methodNotAllowed
import io.bouckaert.kdav.protocol.method.requireParent
import io.bouckaert.kdav.protocol.ordering.ORDERING_TYPE_HEADER
import io.bouckaert.kdav.protocol.ordering.parseOrderingType
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.protocol.property.RESOURCE_TYPE
import io.bouckaert.kdav.protocol.property.update.PropertyChange
import io.bouckaert.kdav.protocol.property.update.PropertyRules
import io.bouckaert.kdav.protocol.property.update.Refusal
import io.bouckaert.kdav.protocol.property.update.after
import io.bouckaert.kdav.protocol.property.update.outcome
import io.bouckaert.kdav.protocol.property.update.parseMkcol
import io.bouckaert.kdav.protocol.property.update.refusedFor
import io.bouckaert.kdav.protocol.response.respondXml
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.storage.StoreException
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import javax.xml.namespace.QName
import org.w3c.dom.Element

/** Creates a collection, perhaps with properties (RFC 5689), as far as the [rules] allow these. */
internal class MkcolMethod(private val rules: PropertyRules) : DavMethod {
    override val name = MKCOL

    override suspend fun Exchange.answer() {
        rights.require(target.parent, Privilege.Bind)
        store.find(target.path)?.let { methodNotAllowed(it) }
        requireParent(store.find(target.path.parent))
        val body = call.receiveXml()
        if (body.isNotEmpty() && !call.hasXmlBody) throw DavException(HttpStatusCode.UnsupportedMediaType)
        val changes = if (body.isEmpty()) emptyList() else parseMkcol(body)
        call.checkPreconditions(null)

        val refusals = rules.refusalsInMkcol(changes).ifEmpty { create(changes) }
        if (refusals.isEmpty()) {
            if (call.preferences.isMinimal) call.preferencesApplied(MINIMAL)
            return call.respond(HttpStatusCode.Created)
        }
        call.respondXml(refusals.values.first().status, "mkcol-response") { outcome(changes, refusals) }
    }

    /** Creates a collection with all of its properties, or returns why they could not be stored. */
    private suspend fun Exchange.create(changes: List<PropertyChange>): Map<QName, Refusal> = try {
        val properties = emptyMap<QName, Element>().after(changes) - RESOURCE_TYPE
        val orderingType = call.request.headers[ORDERING_TYPE_HEADER]?.let { parseOrderingType(it.trim()) }
        val created =
            store.createCollection(target.path, properties, call.lockTokens, orderingType, position(target.parent))
        call.exactlyModified(created)
        emptyMap()
    } catch (e: StoreException) {
        if (changes.isEmpty() || e.reason.status != HttpStatusCode.InsufficientStorage) throw e
        changes.refusedFor(e)
    }
}
