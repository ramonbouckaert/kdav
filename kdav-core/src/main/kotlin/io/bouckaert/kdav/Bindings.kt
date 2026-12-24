package io.bouckaert.kdav

import io.bouckaert.kdav.storage.LockedException
import io.bouckaert.kdav.storage.MemberException
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart

/** The body of a BIND, UNBIND or REBIND (RFC 5842), whose root is the `DAV:` element [method]. */
internal class BindingRequest(body: ByteArray, method: String) {
    private val root = parseXml(body)

    init {
        if (root.qName != dav(method)) throw DavException(HttpStatusCode.BadRequest)
    }

    private val segment = text("segment")

    /** The resource to bind. */
    val href: String get() = text("href")

    /** The path in [collection] that the segment names, or null if nothing can have that name. */
    fun member(collection: Target): Target? = try {
        collection.member(segment.decodeURLPart())
    } catch (_: URLDecodeException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun text(name: String) =
        root.child(dav(name))?.textContent?.trim() ?: throw DavException(HttpStatusCode.BadRequest)
}

/** The conditions of a method's own to report if these paths are locked. */
internal class LockConditions(private vararg val conditions: Pair<ResourcePath, String>) {
    /** Something locked inside a collection counts as part of it. */
    fun find(path: ResourcePath): String? =
        conditions.filter { path.isWithin(it.first) }.maxByOrNull { it.first.segments.size }?.second
}

/**
 * Runs a [change] to the bindings in [collection], reporting failures with the preconditions that RFC 5842 sections
 * 4 to 6 define.
 */
internal inline fun <T> withBindingConditions(
    collection: Target,
    missingSource: String,
    locks: LockConditions,
    change: () -> T,
): T = try {
    change()
} catch (e: StoreException) {
    val lock = (if (e is MemberException) e.member.cause else e) as? LockedException
    throw when (e.reason) {
        Reason.NotFound -> DavException(HttpStatusCode.Conflict, missingSource)
        Reason.IsCollection -> DavException(HttpStatusCode.Forbidden, "binding-allowed")
        // As far as hard links are concerned, datasets are like different servers.
        Reason.DifferentDataset -> DavException(HttpStatusCode.Forbidden, "cross-server-binding")
        Reason.NameNotAllowed, Reason.NameTooLong, Reason.AlreadyExists ->
            DavException(HttpStatusCode.Forbidden, "name-allowed")

        else if lock != null && !lock.isConflict ->
            DavException(HttpStatusCode.Locked, e.condition, e.href(collection), locks.find(lock.path))

        else -> e
    }
}
