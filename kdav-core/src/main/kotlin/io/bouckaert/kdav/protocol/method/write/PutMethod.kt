package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.Privilege
import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.condition.checkPreconditions
import io.bouckaert.kdav.protocol.condition.lockTokens
import io.bouckaert.kdav.protocol.content.Upload
import io.bouckaert.kdav.protocol.content.respondStored
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.failure.conflict
import io.bouckaert.kdav.protocol.failure.forbidden
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.methodNotAllowed
import io.bouckaert.kdav.protocol.ordering.position
import io.bouckaert.kdav.storage.Resource
import io.ktor.http.HttpMethod

/** Creates a file, or replaces its content. */
internal object PutMethod : DavMethod {
    override val name = HttpMethod.Put

    override suspend fun Exchange.answer() {
        val upload = Upload(call)
        val existing = store.find(target.path, urls)
        if (existing?.isCollection == true) methodNotAllowed(existing)
        if (target.hasTrailingSlash) conflict()
        val parent = store.find(target.path.parent)

        // Checked again when the upload is complete. Checking now saves a pointless upload.
        val check = { resource: Resource? ->
            if (resource?.redirect != null) forbidden() // RFC 4437 section 5
            if (resource == null) rights.require(target.parent, parent, Privilege.Bind)
            else rights.require(target, resource, Privilege.WriteContent)
            call.checkPreconditions(resource)
        }
        check(existing)
        val result = store.put(
            target.path,
            upload.contentType,
            upload.properties,
            call.lockTokens,
            position(target.parent),
            upload.modified,
            check,
        ) { upload.receive(it) }
        upload.confirmTime(result.resource)
        respondStored(target, result.resource, result.created, result.resource.etag)
    }
}
