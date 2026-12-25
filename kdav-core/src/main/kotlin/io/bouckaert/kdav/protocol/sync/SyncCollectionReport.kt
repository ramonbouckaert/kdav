package io.bouckaert.kdav.protocol.sync

import io.bouckaert.kdav.protocol.answer.AnswerStyle
import io.bouckaert.kdav.protocol.answer.propertiesOrStatus
import io.bouckaert.kdav.protocol.answer.respondAnswers
import io.bouckaert.kdav.protocol.answer.unreadable
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.DavException
import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.required
import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.property.propertyNames
import io.bouckaert.kdav.protocol.report.Report
import io.bouckaert.kdav.protocol.report.ReportType
import io.bouckaert.kdav.protocol.resource.LocatedResource
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.response.status
import io.bouckaert.kdav.storage.Change
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.qName
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** What has changed in a collection (RFC 6578 section 3). Without a [token], it asks for everything. */
internal class SyncCollectionReport(
    private val token: String?,
    private val recurse: Boolean,
    private val limit: Int,
    private val properties: Set<QName>,
) : Report {
    /** The properties are as they are now, which can be newer than the token in the answer. */
    override suspend fun Exchange.answer(resource: Described, depth: Int) {
        val result = store.changes(target.path, token, recurse, limit) ?: forbidden("valid-sync-token")
        respondAnswers { style ->
            var removed: ResourcePath? = null
            for (change in result.changes) {
                // Clients know that nothing is left in there.
                if (removed != null && change.path.isWithin(removed)) continue
                val found = if (change.kind == Change.Kind.Removed) null else resources.findIfReachable(change.path)
                if (found != null) {
                    changed(found, change, style)
                } else {
                    removed = change.path
                    // Something could have been deleted just now, but the first report must not say so.
                    if (token != null) {
                        response(urls.href(change.path, change.isCollection)) { status(HttpStatusCode.NotFound) }
                    }
                }
            }
            if (!result.isComplete) {
                response(resource.href) {
                    status(HttpStatusCode.InsufficientStorage)
                    element(dav("error")) { element(dav(WITHIN_LIMITS)) }
                }
            }
            element(SyncTokenProperty.name, result.token)
        }
    }

    private fun XmlWriter.changed(resource: Described, change: Change, style: AnswerStyle) = response(resource.href) {
        when {
            change.kind == Change.Kind.NotCovered -> {
                status(HttpStatusCode.Forbidden)
                val hasOwnReport = resource.isReadable && supports(resource)
                val condition = if (hasOwnReport) "sync-traversal-supported" else "supported-report"
                element(dav("error")) { element(dav(condition)) }
            }
            // Section 3.2 wants properties, even for something that only sends clients on or may not be read.
            resource.isReadable -> propertiesOrStatus(resource, style, properties)
            else -> unreadable(resource, properties)
        }
    }

    companion object : ReportType {
        private const val WITHIN_LIMITS = "number-of-matches-within-limits"

        override val name = dav("sync-collection")

        override fun supports(resource: Described) = (resource as? LocatedResource)?.resource?.sync != null

        override fun parse(request: Element): SyncCollectionReport {
            val recurse = when (request.only(dav("sync-level")).textContent.trim()) {
                "1" -> false
                "infinite" -> true
                else -> badRequest()
            }
            val limit = request.child(dav("limit"))?.run { required("nresults").textContent.trim() }
            if (limit != null && (limit.isEmpty() || limit.any { it !in '0'..'9' })) badRequest()
            // No token could stand for the state after no progress at all, so that would never end.
            if (limit != null && limit.all { it == '0' }) {
                throw DavException(HttpStatusCode.InsufficientStorage, WITHIN_LIMITS)
            }
            return SyncCollectionReport(
                request.only(SyncTokenProperty.name).textContent.trim().ifEmpty { null },
                recurse,
                limit = limit?.toIntOrNull() ?: Int.MAX_VALUE,
                request.only(dav("prop")).propertyNames(),
            )
        }

        private fun Element.only(name: QName) = childElements.singleOrNull { it.qName == name } ?: badRequest()
    }
}
