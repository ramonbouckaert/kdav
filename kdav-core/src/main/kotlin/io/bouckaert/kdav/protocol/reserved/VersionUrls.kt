package io.bouckaert.kdav.protocol.reserved

import io.bouckaert.kdav.protocol.content.sendContent
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.COPY
import io.bouckaert.kdav.protocol.http.MOVE
import io.bouckaert.kdav.protocol.http.PROPFIND
import io.bouckaert.kdav.protocol.http.PROPPATCH
import io.bouckaert.kdav.protocol.http.REPORT
import io.bouckaert.kdav.protocol.method.ComplianceClasses
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.SupportedMethods
import io.bouckaert.kdav.protocol.method.answerWith
import io.bouckaert.kdav.protocol.method.respondOptions
import io.bouckaert.kdav.protocol.url.VersionPath
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.HttpMethod

/** Versions of files, which can be read but never change. */
internal object VersionUrls : ReservedUrls {
    override val root: ResourcePath get() = VersionPath.ROOT

    override suspend fun Exchange.answer(method: DavMethod) {
        findReadable()
        when (method.name) {
            HttpMethod.Get, HttpMethod.Head -> sendContent()
            PROPFIND, REPORT, COPY -> answerWith(method)
            HttpMethod.Put, PROPPATCH -> forbidden("cannot-modify-version")
            MOVE -> forbidden("cannot-rename-version")
            HttpMethod.Delete -> forbidden("no-version-delete")
            else -> respondOptions(SupportedMethods.version) { ComplianceClasses.outsideStore(canHaveVersions = true) }
        }
    }
}
