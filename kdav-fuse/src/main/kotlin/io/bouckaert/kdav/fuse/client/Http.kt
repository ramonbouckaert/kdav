package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandler
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLContext

/** Sends requests, logging in with [login] if the server wants that, and waits for answers with [patience]. */
internal class Http(
    private val login: Login?,
    private val isSecure: Boolean,
    private val patience: Duration,
    private val now: () -> Long = System::nanoTime,
) : AutoCloseable {
    /** Null while this computer is going to sleep. */
    @Volatile
    private var connections: Connections? = Connections(newClient()) { false }

    private fun newClient() = HttpClient.newBuilder()
        // If the server does not have HTTP/3, this uses what it does have. HTTP/3 is always encrypted. Without that,
        // Java would try to change to HTTP/2 in a way that has been abolished (RFC 9113 section 3.1).
        .version(if (isSecure) HttpClient.Version.HTTP_3 else HttpClient.Version.HTTP_1_1)
        .connectTimeout(CONNECT_TIMEOUT)
        // Nothing here waits, so the thread that reads from the connections can do it all. With any other, each
        // request would go back and forth between threads, for which it takes a third more of the processor.
        .executor(Runnable::run)
        .apply { if (!isSecure) sslContext(unused) }
        .build()

    /**
     * Ends all requests, and refuses others at once until [resume]. Linux cannot freeze a program that waits for a file
     * of ours, and would not go to sleep.
     */
    @Synchronized
    fun pause() {
        val old = connections
        connections = null // before, or whoever waits for the network would try these again
        old?.close()
    }

    /** This computer is awake. It can still take a while until there is a network again. */
    @Synchronized
    fun resume() {
        if (connections != null) return
        val time = now()
        // The server may have forgotten the old ones, and then nothing would say that they are gone.
        connections = Connections(newClient()) { now() - time < RECONNECTING }
    }

    /**
     * Sends a [request] and waits until the [handler] has the response. That can take [extraTime]. If the connection is
     * lost, it is sent again, but only if it [isRepeatable]: the server may already have done what it says.
     */
    fun <T> send(
        request: HttpRequest.Builder,
        handler: BodyHandler<T>,
        isRepeatable: Boolean,
        extraTime: Duration = Duration.ZERO,
    ): HttpResponse<T> {
        var attempts = 0
        var logins = 0
        while (true) {
            val connections = connections ?: throw PausedException()
            val hadLogin = authorize(request)
            val response = try {
                connections.client.sendAsync(request.build(), handler).await(patience + extraTime)
            } catch (e: IOException) {
                val isUnsent = e is ConnectException || e is HttpConnectTimeoutException
                // The next answer would not be better, nor come sooner.
                val isUseless = e is HttpTimeoutException || e is ProtocolException
                when {
                    connections.isClosed && (isRepeatable || isUnsent) -> throw PausedException()
                    isUnsent && connections.isEarly() -> connections.waitFor(RECONNECT_DELAY)
                    !isRepeatable || isUseless || attempts == RETRIES -> throw e
                    else -> connections.waitFor(RETRY_DELAY shl attempts++)
                }
                continue
            }
            if (response.statusCode() != Status.UNAUTHORIZED || logins++ == MAX_LOGINS || !learn(response, hadLogin)) {
                return response
            }
        }
    }

    /** Java's own timeout would also count the time that it takes to read a long answer. */
    private fun <T> CompletableFuture<HttpResponse<T>>.await(patience: Duration): HttpResponse<T> = try {
        get(patience.toMillis(), TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
        cancel(true)
        throw HttpTimeoutException("The server does not answer")
    } catch (e: ExecutionException) {
        throw e.cause as? IOException ?: IOException(e.cause)
    }

    /** Sends a [request] without waiting. It is not sent again if anything goes wrong. */
    fun <T> start(request: HttpRequest.Builder, handler: BodyHandler<T>): CompletableFuture<HttpResponse<T>> {
        val connections = connections ?: return CompletableFuture.failedFuture(PausedException())
        authorize(request)
        return connections.client.sendAsync(request.timeout(patience).build(), handler)
    }

    private fun authorize(request: HttpRequest.Builder): Boolean {
        val plain = request.build()
        val header = login?.authorize(plain.method(), plain.uri().rawPath) ?: return false
        request.setHeader("Authorization", header)
        return true
    }

    private fun learn(response: HttpResponse<*>, hadLogin: Boolean): Boolean {
        val challenges = Challenge.parse(response.headers().allValues("WWW-Authenticate"))
        return login?.learn(challenges, hadLogin) ?: false
    }

    override fun close() = pause()

    private companion object {
        /** Trusts nobody. By default, all the authorities that Java knows would be in memory, also without HTTPS. */
        val unused: SSLContext get() = SSLContext.getInstance("TLS").apply { init(null, emptyArray(), null) }

        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val RETRIES = 3

        /** In milliseconds. Doubled each time. */
        const val RETRY_DELAY = 100L

        /** For how long after waking up a request waits for the network, in nanoseconds. Wi-Fi takes a few seconds. */
        val RECONNECTING = Duration.ofSeconds(30).toNanos()

        /** In milliseconds. */
        const val RECONNECT_DELAY = 250L

        /** Once for a request that was sent without, and once more if the nonce was too old by then. */
        const val MAX_LOGINS = 2
    }
}
