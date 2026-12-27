package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.content.UploadRequest
import io.bouckaert.kdav.protocol.content.respondStored
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.method.DavMethod
import io.ktor.http.HttpMethod

/** Creates a file, or replaces its content. */
internal object PutMethod : DavMethod {
    override val name = HttpMethod.Put

    override suspend fun Exchange.answer() {
        val request = UploadRequest(call)
        val result = storeContent(store.find(target.path, urls), request.upload)
        request.confirmTime(result.resource)
        respondStored(target, result.resource, result.created, result.resource.etag)
    }
}
