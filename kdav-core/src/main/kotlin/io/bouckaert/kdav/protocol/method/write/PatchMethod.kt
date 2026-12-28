package io.bouckaert.kdav.protocol.method.write

import io.bouckaert.kdav.protocol.access.privilege.find
import io.bouckaert.kdav.protocol.content.UpdateRequest
import io.bouckaert.kdav.protocol.content.confirmTime
import io.bouckaert.kdav.protocol.content.respondStored
import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.method.DavMethod
import io.bouckaert.kdav.protocol.method.requireSupported
import io.ktor.http.HttpMethod

/**
 * Changes a part of a file (RFC 5789). If there is no file, a part that has nothing before it becomes one. RFC 5789
 * section 2 allows that, and webdavfs creates files in this way.
 */
internal object PatchMethod : DavMethod {
    override val name = HttpMethod.Patch

    override suspend fun Exchange.answer() {
        val existing = store.find(target.path, urls)
        existing?.let { requireSupported(it) } // before anything says which formats there are
        val result = storeContent(existing, UpdateRequest(call).upload)
        call.confirmTime(result.resource)
        respondStored(target, result.resource, result.created, result.resource.etag)
    }
}
