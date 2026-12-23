package io.bouckaert.kdav

import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.LockRequest
import io.ktor.http.HttpStatusCode
import java.time.Duration

/** Long enough for any client that refreshes its locks, while an abandoned lock still goes away. */
private val maxTimeout = Duration.ofDays(7)
private val defaultTimeout = Duration.ofHours(1)
private val timeoutSeconds = Regex("Second-([0-9]+)", RegexOption.IGNORE_CASE)

/** The first usable value in a Timeout header, which lists what the client wants in order of preference. */
internal fun parseTimeout(header: String?): Duration = header.orEmpty().split(',').firstNotNullOfOrNull { value ->
    val type = value.trim()
    if (type.equals("Infinite", ignoreCase = true)) {
        maxTimeout
    } else {
        timeoutSeconds.matchEntire(type)?.let { match ->
            val seconds = match.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE
            Duration.ofSeconds(seconds.coerceIn(1, maxTimeout.toSeconds()))
        }
    }
} ?: defaultTimeout

internal fun parseLockInfo(body: ByteArray, isInfinite: Boolean, timeout: Duration): LockRequest {
    val root = parseXml(body)
    val scope = root.child(dav("lockscope"))
    val isExclusive = scope?.child(dav("exclusive")) != null
    val isShared = scope?.child(dav("shared")) != null
    val isWrite = root.child(dav("locktype"))?.child(dav("write")) != null
    if (root.qName != dav("lockinfo") || isExclusive == isShared || !isWrite) {
        throw DavException(HttpStatusCode.BadRequest)
    }
    return LockRequest(isExclusive, isInfinite, root.child(dav("owner"))?.detached(), timeout)
}

internal fun Target.href(lock: Lock): String = href(lock.root, lock.isRootCollection)

/** Writes the content of `DAV:lockdiscovery`. */
internal fun XmlWriter.activeLocks(locks: List<Lock>, target: Target) {
    for (lock in locks) {
        element(dav("activelock")) {
            lockKind(lock.isExclusive)
            element(dav("depth"), if (lock.isInfinite) "infinity" else "0")
            lock.owner?.let { copy(it) }
            element(dav("timeout"), "Second-${lock.remaining.plusMillis(999).toSeconds()}")
            element(dav("locktoken")) { element(dav("href"), lock.token) }
            element(dav("lockroot")) { element(dav("href"), target.href(lock)) }
        }
    }
}

/** Writes the content of `DAV:supportedlock`. */
internal fun XmlWriter.supportedLocks() {
    for (isExclusive in listOf(true, false)) element(dav("lockentry")) { lockKind(isExclusive) }
}

private fun XmlWriter.lockKind(isExclusive: Boolean) {
    element(dav("lockscope")) { element(dav(if (isExclusive) "exclusive" else "shared")) }
    element(dav("locktype")) { element(dav("write")) }
}
