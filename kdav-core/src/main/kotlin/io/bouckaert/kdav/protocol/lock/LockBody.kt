package io.bouckaert.kdav.protocol.lock

import io.bouckaert.kdav.protocol.failure.badRequest
import io.bouckaert.kdav.protocol.http.MAX_XML_BODY
import io.bouckaert.kdav.protocol.http.detachFromRequest
import io.bouckaert.kdav.protocol.http.parseXml
import io.bouckaert.kdav.storage.LockRequest
import io.bouckaert.kdav.xml.Detacher
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.dav
import java.time.Duration

/** The lock that the [body] of a LOCK asks for, together with its headers. */
internal fun parseLockInfo(body: ByteArray, isInfinite: Boolean, timeout: Duration): LockRequest {
    val root = parseXml(body, "lockinfo")
    val scope = root.child(dav("lockscope"))
    val isExclusive = scope?.child(dav("exclusive")) != null
    val isShared = scope?.child(dav("shared")) != null
    val isWrite = root.child(dav("locktype"))?.child(dav("write")) != null
    if (isExclusive == isShared || !isWrite) badRequest()
    val owner = root.child(dav("owner"))?.let { Detacher(MAX_XML_BODY).detachFromRequest(it) }
    return LockRequest(isExclusive, isInfinite, owner, timeout)
}
