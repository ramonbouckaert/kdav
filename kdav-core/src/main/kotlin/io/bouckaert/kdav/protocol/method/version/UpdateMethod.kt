package io.bouckaert.kdav.protocol.method.version

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.answer.answerStyle
import io.bouckaert.kdav.protocol.answer.propertiesOrStatus
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.MINIMAL
import io.bouckaert.kdav.protocol.http.UPDATE
import io.bouckaert.kdav.protocol.http.preferencesApplied
import io.bouckaert.kdav.protocol.http.receiveXml
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.bouckaert.kdav.protocol.property.href
import io.bouckaert.kdav.protocol.response.respondMultiStatus
import io.bouckaert.kdav.protocol.response.response
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.protocol.version.UpdateRequest
import io.bouckaert.kdav.protocol.version.withVersionKept
import io.ktor.http.HttpHeaders
import io.ktor.server.response.header

/** Goes back to another version of a file (RFC 3253 section 7.1). */
internal object UpdateMethod : DavMethod {
    private const val CONDITION = "update-content-and-properties"

    override val name = UPDATE

    override suspend fun Exchange.answer() {
        rights.require(target, Privilege.WriteContent, Privilege.WriteProperties)
        val request = UpdateRequest(call.receiveXml())
        requireSupported(find())
        val source = urls.resolve(request.version) ?: forbidden(CONDITION)
        val version = VersionPath.parse(source.path) ?: forbidden(CONDITION)
        rights.require(source, Privilege.Read)
        val resource = withVersionKept(CONDITION) {
            store.restoreVersion(target.path, version.id, call.lockTokens) {
                call.checkPreconditions(it)
                val versions = it.versions
                // Going back would lose what is in no version yet.
                if (versions?.isCheckedIn != true) conflict("must-be-checked-in")
                val isOwn = version.file == target.path && versions.all.any { own -> own.id == version.id }
                if (!isOwn) forbidden(CONDITION)
            }
        }
        val updated = resources.describe(target.path, resource)
        val style = answerStyle()
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.preferencesApplied(MINIMAL.takeIf { style.omitsMissing && request.properties != null })
        call.respondMultiStatus {
            response(updated.href) { propertiesOrStatus(updated, style, request.properties) }
        }
    }
}
