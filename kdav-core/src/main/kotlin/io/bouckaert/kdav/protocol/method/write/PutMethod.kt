package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.content.UploadRequest
import io.bouckaert.kdav.protocol.content.confirmTime
import io.bouckaert.kdav.protocol.content.respondStored
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpMethod

/** Creates a file, or replaces its content. */
internal object PutMethod : DavMethod {
    override val name = HttpMethod.Put

    override suspend fun Exchange.answer() {
        val result = storeContent(store.find(target.path, urls), UploadRequest(call).upload)
        call.confirmTime(result.resource)
        respondStored(target, result.resource, result.created, result.resource.etag)
    }
}
