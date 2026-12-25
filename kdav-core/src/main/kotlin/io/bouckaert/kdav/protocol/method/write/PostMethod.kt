package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.content.Upload
import io.bouckaert.kdav.protocol.content.memberNames
import io.bouckaert.kdav.protocol.content.respondStored
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.http.isFromAnotherSite
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.bouckaert.kdav.protocol.ordering.position
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.response.header

/** Adds a member to a collection, under a name that kdav chooses (RFC 5995). */
internal object PostMethod : DavMethod {
    override val name = HttpMethod.Post

    override suspend fun Exchange.answer() {
        if (call.isFromAnotherSite) forbidden()
        rights.require(target, Privilege.Bind)
        val upload = Upload(call)
        val collection = find()
        requireSupported(collection)
        call.checkPreconditions(collection)
        val member = store.addMember(
            target.path,
            memberNames(call.request.headers["Slug"]),
            upload.contentType,
            upload.properties,
            call.lockTokens,
            position(target),
            upload.modified,
            { call.checkPreconditions(it) },
        ) { upload.receive(it) }

        val created = target.member(member.name)
        call.response.header(HttpHeaders.Location, urls.href(created.path, isCollection = false))
        upload.confirmTime(member.resource)
        respondStored(created, member.resource, isNew = true, member.resource.etag)
    }
}
