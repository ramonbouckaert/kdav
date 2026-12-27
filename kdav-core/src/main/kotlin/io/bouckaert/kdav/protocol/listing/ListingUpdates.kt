package io.bouckaert.kdav.protocol.listing

import io.bouckaert.kdav.protocol.exchange.Exchange
import io.bouckaert.kdav.protocol.http.respondInParts
import io.ktor.http.ContentType
import io.ktor.server.response.respondBytesWriter
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** An event has to have some data, or browsers ignore it. */
private const val CHANGED = "data: changed\n\n"

/** A comment, which browsers ignore. */
private const val NOTHING = ":\n\n"

/** Proxies often close a connection that has been silent for a minute. This also finds out if the browser is gone. */
private val SILENCE = 25.seconds

/**
 * Tells the page for a collection when to load its list again, for as long as it is open. These are server-sent events,
 * which say nothing about what has changed: the page finds that out with a request like any other, and that shows only
 * what the user may see then.
 */
internal suspend fun Exchange.sendUpdates() {
    val type = ContentType.Text.EventStream
    call.respondInParts(type, caching = "no-store") {
        // The response starts when nothing can be missed any more, so the page only has to load the list after that.
        store.watch(target.path) { changes ->
            val messages = channelFlow {
                send(NOTHING)
                val reminder = launch {
                    while (true) {
                        delay(SILENCE)
                        send(NOTHING)
                    }
                }
                changes.collect { send(CHANGED) }
                reminder.cancel()
            }
            call.respondBytesWriter(type) {
                messages.collect {
                    writeStringUtf8(it)
                    flush()
                }
            }
        }
    }
}
