package io.bouckaert.kdav.fuse.client

import java.io.IOException
import java.net.ProtocolException
import java.net.http.HttpClient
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
internal class Http(private val login: Login?, isSecure: Boolean, private val patience: Duration) : AutoCloseable {
    private val client = HttpClient.newBuilder()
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
            val hadLogin = authorize(request)
            val response = try {
                client.sendAsync(request.build(), handler).await(patience + extraTime)
            } catch (e: IOException) {
                // The next answer would not be better, nor come sooner.
                val isUseless = e is HttpTimeoutException || e is ProtocolException
                if (!isRepeatable || isUseless || attempts == RETRIES) throw e
                Thread.sleep(RETRY_DELAY shl attempts++)
                continue
            }
            if (response.statusCode() != UNAUTHORIZED || logins++ == MAX_LOGINS || !learn(response, hadLogin)) {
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
        authorize(request)
        return client.sendAsync(request.timeout(patience).build(), handler)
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

    override fun close() = client.shutdownNow()

    private companion object {
        /** Trusts nobody. By default, all the authorities that Java knows would be in memory, also without HTTPS. */
        val unused: SSLContext get() = SSLContext.getInstance("TLS").apply { init(null, emptyArray(), null) }

        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        const val UNAUTHORIZED = 401
        const val RETRIES = 3

        /** In milliseconds. Doubled each time. */
        const val RETRY_DELAY = 100L

        /** Once for a request that was sent without, and once more if the nonce was too old by then. */
        const val MAX_LOGINS = 2
    }
}
