package io.bouckaert.kdav.protocol.method.read

import io.bouckaert.kdav.protocol.property.Described
import io.bouckaert.kdav.protocol.property.ListsRequest
import io.bouckaert.kdav.protocol.property.kdav
import io.bouckaert.kdav.protocol.resource.Resources
import io.bouckaert.kdav.protocol.response.MultiStatus
import io.bouckaert.kdav.protocol.url.Urls
import io.bouckaert.kdav.storage.StoreException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The lists that a client gets with that of a collection, because it needs them next: those that are [wanted], in the
 * order in which programs go through folders. That is each one before what is in it, and all of that before the next.
 *
 * Each is written only if nothing is missing in it, so that a client never takes a part for the whole.
 */
internal class MemberLists(
    private val wanted: ListsRequest,
    private val urls: Urls,
    private val resources: Resources,
) {
    /** Each list is in memory until it is known whether it fits, so there is a limit even if the client wants more. */
    private val max = minOf(wanted.maxFiles, MAX)

    /** What is directly in the first collection. More than fit are of no use. */
    private val first = mutableListOf<Described>()

    /** The [members] are in the first collection, whose list the client gets in any case. */
    fun found(members: List<Described>) {
        if (wanted.isDeep) first += members.filter { it.isCollection }.take(max - first.size)
    }

    /** Adds the lists to the [answer], for which [report] writes what the client wants to know about each resource. */
    suspend fun writeTo(answer: MultiStatus, report: suspend (Described) -> Unit) = answer.element(kdav("lists")) {
        // This element says that the first list has ended, for which the client should not wait any longer.
        flush(limit = Duration.ZERO)
        var flushed = TimeSource.Monotonic.markNow()
        suspend fun <T> flushIfSlow(next: suspend () -> T): T = coroutineScope {
            val result = async { next() }
            if (withTimeoutOrNull(PAUSE - flushed.elapsedNow()) { result.join() } == null) {
                flush()
                flushed = TimeSource.Monotonic.markNow()
            }
            result.await()
        }
        val folders = ArrayDeque(first)
        val hrefs = ArrayDeque(wanted.hrefs.take(max))
        var room = max
        while (true) {
            val folder = folders.removeFirstOrNull() ?: find(hrefs.removeFirstOrNull() ?: break) ?: continue
            val members = flushIfSlow { membersOf(folder, room) } ?: continue
            room -= members.size + 1
            // What comes after this can wait for as long. If the client needs that, it asks for it first.
            if (room < 0) break
            element(kdav("list")) {
                report(folder)
                members.forEach { report(it) }
            }
            if (wanted.isDeep) folders.addAll(0, members.filter { it.isCollection })
        }
    }

    private suspend fun find(href: String): Described? =
        urls.resolveIfValid(href)?.let { resources.findIfReachable(it.path) }?.takeIf { it.isCollection }

    /** Null if they cannot be listed. The client then hears why when it asks for this one alone. */
    private suspend fun membersOf(folder: Described, max: Int): List<Described>? = try {
        if (folder.isReadable) resources.firstMembers(folder, max) else null
    } catch (_: StoreException) {
        null
    }

    private companion object {
        const val MAX = 10_000

        /** For how long the client can wait for what is written, although it would already be of use. */
        val PAUSE = 10.milliseconds
    }
}
