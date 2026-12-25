package io.bouckaert.kdav

import io.bouckaert.kdav.storage.RESERVED_PREFIX
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.Version
import io.ktor.http.HttpStatusCode
import org.w3c.dom.Element
import javax.xml.namespace.QName

/** The path of the version with this [id] of the file that is or was at [file]. */
internal class VersionPath(val file: ResourcePath, val id: String) {
    /** It ends like the file's own path, because clients can tell from the name what is in a file. */
    val path: ResourcePath get() = ResourcePath(ROOT.segments + id + file.segments)

    companion object {
        /** Every version is beneath this. It is not a resource itself, and no collection lists it. */
        val ROOT = ResourcePath(listOf(RESERVED_PREFIX + "versions"))

        /** What [path] stands for, or null if it cannot be the path of a version. */
        fun parse(path: ResourcePath): VersionPath? {
            if (!path.isWithin(ROOT) || path.segments.size < ROOT.segments.size + 2) return null
            val (id) = path.segments.drop(ROOT.segments.size)
            return VersionPath(ResourcePath(path.segments.drop(ROOT.segments.size + 1)), id)
        }
    }
}

/** Every version of the file that has the one at [path], from old to new. Empty if there is no such version. */
internal suspend fun ResourceStore.versions(path: VersionPath): List<Version> = versions(path.file, path.id)

internal suspend fun ResourceStore.version(path: VersionPath): Version? = versions(path).find { it.id == path.id }

/** The condition that is not met for one of the [unsupportedVersioningProperties]. */
internal const val UNSUPPORTED_PROPERTY = "supported-live-property"

/** The properties that RFC 3253 defines for features that kdav does not have. */
internal val unsupportedVersioningProperties: Set<QName> = setOf(
    "comment", "creator-displayname", // section 3
    "checkout-fork", "checkin-fork", // sections 4 and 9
    "version-set", "root-version", "version-history", // section 5
    "workspace-checkout-set", "workspace", // section 6
    "label-name-set", // section 8
    "auto-update", // section 9
    "merge-set", "auto-merge-set", // section 11
    "baseline-controlled-collection", "subbaseline-set", "baseline-collection", // section 12
    "version-controlled-configuration", "baseline-controlled-collection-set",
    "activity-version-set", "activity-checkout-set", "subactivity-set", "current-workspace-set", // section 13
    "activity-set", "unreserved", "current-activity-set",
    "eclipsed-set", "version-controlled-binding-set", // section 14
).mapTo(mutableSetOf()) { dav(it) }

/** Reads a [body] that must be an element called [name] if there is one. */
internal fun optionalElement(body: ByteArray, name: String): Element? {
    val root = if (body.isEmpty()) return null else parseXml(body)
    return if (root.qName == dav(name)) root else throw DavException(HttpStatusCode.BadRequest)
}

/** The body of an UPDATE (RFC 3253 section 7.1). */
internal class UpdateRequest(body: ByteArray) {
    /** The URL of the version to go back to. */
    val version: String

    /** What to report about the file afterwards. */
    val properties: Set<QName>?

    init {
        val root = optionalElement(body, "update") ?: throw DavException(HttpStatusCode.BadRequest)
        version = root.child(dav("version"))?.child(dav("href"))?.textContent?.trim()
            ?: throw DavException(HttpStatusCode.BadRequest)
        properties = root.child(dav("prop"))?.propertyNames()
    }
}
