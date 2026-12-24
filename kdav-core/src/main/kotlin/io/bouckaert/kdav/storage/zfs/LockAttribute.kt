package io.bouckaert.kdav.storage.zfs

import io.bouckaert.kdav.XmlWriter
import io.bouckaert.kdav.child
import io.bouckaert.kdav.childElements
import io.bouckaert.kdav.dav
import io.bouckaert.kdav.parseDocument
import io.bouckaert.kdav.storage.Lock
import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import org.w3c.dom.Element
import java.time.Duration
import java.time.Instant

private const val EXCLUSIVE = "exclusive"
private const val INFINITY = "infinity"

/** The content of the attribute that keeps the [locks] on a resource. It borrows WebDAV's element names. */
internal fun lockAttribute(locks: List<Lock>): ByteArray = buildString {
    XmlWriter(this).document("lockdiscovery") {
        for (lock in locks) {
            element(dav("activelock")) {
                element(dav("locktoken"), lock.token)
                // Encoded, because file names can contain characters that XML cannot.
                element(dav("lockroot"), encode(lock.root))
                element(dav("lockscope"), if (lock.isExclusive) EXCLUSIVE else "shared")
                element(dav("depth"), if (lock.isInfinite) INFINITY else "0")
                element(dav("timeout"), lock.expires.toString())
                lock.owner?.let { copy(it) }
                lock.creator?.let { element(dav("principal"), it) }
            }
        }
    }
}.toByteArray()

/** The locks in an attribute that have not expired. */
internal fun parseLockAttribute(content: ByteArray, isCollection: Boolean, now: Instant): List<Lock> =
    parseDocument(content).childElements.map { lock ->
        val expires = Instant.parse(lock.text("timeout"))
        Lock(
            token = lock.text("locktoken"),
            root = decodePath(lock.text("lockroot")),
            isRootCollection = isCollection,
            isExclusive = lock.text("lockscope") == EXCLUSIVE,
            isInfinite = lock.text("depth") == INFINITY,
            owner = lock.child(dav("owner")),
            creator = lock.child(dav("principal"))?.textContent,
            expires = expires,
            remaining = Duration.between(now, expires),
        )
    }.filter { it.remaining.isPositive }

private fun Element.text(name: String): String = requireNotNull(child(dav(name))) { "No $name" }.textContent

/** The content of the attribute that keeps some of the [paths] of a file with several. */
internal fun bindingsAttribute(paths: List<ResourcePath>): ByteArray =
    paths.joinToString("\n") { encode(it) }.toByteArray()

internal fun parseBindingsAttribute(content: ByteArray): List<ResourcePath> =
    content.decodeToString().lines().map { decodePath(it) }

private fun encode(path: ResourcePath) = path.segments.joinToString("/") { it.encodeURLPathPart() }

private fun decodePath(path: String) =
    ResourcePath(path.split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() })
