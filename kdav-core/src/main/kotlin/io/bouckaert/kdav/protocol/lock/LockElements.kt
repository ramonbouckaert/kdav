package io.bouckaert.kdav.protocol.lock

import io.bouckaert.kdav.protocol.response.href
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.href

/** Writes the content of `DAV:lockdiscovery`. */
internal fun XmlWriter.activeLocks(locks: List<Lock>, urls: Urls) {
    for (lock in locks) {
        element(dav("activelock")) {
            lockKind(lock.isExclusive)
            element(dav("depth"), if (lock.isInfinite) "infinity" else "0")
            lock.owner?.let { copy(it) }
            element(dav("timeout"), "Second-${lock.remaining.plusMillis(999).toSeconds()}")
            element(dav("locktoken")) { href(lock.token) }
            element(dav("lockroot")) { href(urls.href(lock)) }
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
