package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.storage.metadata.record.RecordedLock
import io.bouckaert.kdav.xml.XmlWriter
import io.bouckaert.kdav.xml.child
import io.bouckaert.kdav.xml.childElements
import io.bouckaert.kdav.xml.dav
import io.bouckaert.kdav.xml.parseDocument
import org.w3c.dom.Element
import java.time.Instant

/** An XML document that borrows WebDAV's element names, but not everything that is in them. */
internal object LocksFormat : Format<List<RecordedLock>> {
    private const val EXCLUSIVE = "exclusive"
    private const val INFINITY = "infinity"

    /** An owner that is nested too deeply to be read back would take every lock on the resource with it. */
    override fun write(value: List<RecordedLock>): ByteArray? =
        document(value).takeIf { runCatching { parseDocument(it) }.isSuccess }

    private fun document(locks: List<RecordedLock>) = buildString {
        XmlWriter(this).document("lockdiscovery") {
            for (lock in locks) {
                element(dav("activelock")) {
                    element(dav("locktoken"), lock.token)
                    // Encoded, because file names can contain characters that XML cannot.
                    element(dav("lockroot"), encodePath(lock.root))
                    element(dav("lockscope"), if (lock.isExclusive) EXCLUSIVE else "shared")
                    element(dav("depth"), if (lock.isInfinite) INFINITY else "0")
                    element(dav("timeout"), lock.expires.toString())
                    lock.owner?.let { copy(it) }
                    lock.creator?.let { element(dav("principal"), it) }
                }
            }
        }
    }.toByteArray()

    override fun read(content: ByteArray): List<RecordedLock> = parseDocument(content).childElements.map { lock ->
        RecordedLock(
            token = lock.text("locktoken"),
            root = decodePath(lock.text("lockroot")),
            isExclusive = lock.text("lockscope") == EXCLUSIVE,
            isInfinite = lock.text("depth") == INFINITY,
            owner = lock.child(dav("owner")),
            creator = lock.child(dav("principal"))?.textContent,
            expires = Instant.parse(lock.text("timeout")),
        )
    }

    private fun Element.text(name: String): String = requireNotNull(child(dav(name))) { "No $name" }.textContent
}
