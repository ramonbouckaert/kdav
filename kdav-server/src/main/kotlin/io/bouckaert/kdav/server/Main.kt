package io.bouckaert.kdav.server

import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.ResourcePath
import io.bouckaert.kdav.storage.ResourceStore
import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.webDav
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.mutableOriginConnectionPoint
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.io.Console
import java.net.BindException
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    try {
        when {
            args.size == 2 && args[0] == "password" -> printPassword(args[1])
            args.size <= 1 -> serve(Path.of(args.firstOrNull() ?: "config.json"))
            else -> throw ConfigException("Usage: kdav-server [config.json]\n       kdav-server password <user name>")
        }
    } catch (e: ConfigException) {
        System.err.println(e.message)
        exitProcess(1)
    }
}

private fun serve(file: Path) {
    val config = Config.read(file)
    val accounts = config.accounts()
    val store = try {
        ZfsStore(Path.of(config.root)).also { store -> accounts.forEach { requireAccess(store, it.user) } }
    } catch (e: IllegalArgumentException) {
        throw ConfigException(e.message.orEmpty(), e)
    }
    val authentication = if (accounts.isEmpty()) null else Authentication(accounts, config.behindHttpsProxy)
    val server = server(store, authentication, config.host, config.port, config.behindHttpsProxy)
    try {
        server.start(wait = true)
    } catch (e: BindException) {
        throw ConfigException("Cannot listen on port ${config.port} of ${config.host}: ${e.message}", e)
    }
}

/** Finds problems with acting as a Linux user now, not when they first log in. */
private fun requireAccess(store: ResourceStore, user: User) {
    try {
        runBlocking { store.actingAs(user).find(ResourcePath(emptyList())) }
    } catch (e: StoreException) {
        throw ConfigException("The Linux user of ${user.name} cannot open the \"root\" directory", e)
    } catch (e: IllegalStateException) {
        throw ConfigException("kdav cannot act as the Linux user of ${user.name}: ${e.message}", e)
    }
}

internal fun server(
    store: ResourceStore,
    authentication: Authentication?,
    host: String,
    port: Int,
    isSecure: Boolean = false,
) = embeddedServer(Netty, configure = {
    connector {
        this.host = host
        this.port = port
    }
    responseWriteTimeoutSeconds = WRITE_TIMEOUT
    maxInitialLineLength = MAX_REQUEST_LINE
    maxHeaderSize = MAX_HEADERS
    cleartextHttp2()
}) {
    install(http1BodiesOnDemand)
    install(http2Bodies)
    install(cutOffAnswers)
    install(fullUrls)
    if (isSecure) install(clientAddresses) else if (authentication == null) install(localNamesOnly)
    routing { if (authentication == null) webDav(store, isSecure = isSecure) else webDav(store, authentication) }
}

/**
 * How many seconds a client can take to make room for more of a response before it counts as gone. A slow connection or
 * a player that is paused needs a while. This is also how long a SEARCH can take to find something, because the headers
 * are only sent with the start of the body.
 */
private const val WRITE_TIMEOUT = 5 * 60

/**
 * How long a request line can be. Paths on Linux have up to 4096 bytes, and each can take three characters in a URL.
 */
private const val MAX_REQUEST_LINE = 16 * 1024

/** How long all headers together can be. `Destination`, `If` and `Authorization` can each have such a URL. */
private const val MAX_HEADERS = 64 * 1024

internal val serverPart = Regex("^https?://[^/?]*", RegexOption.IGNORE_CASE)

/**
 * Lets clients put a whole URL in the request line, as they do for a proxy (RFC 9112 section 3.2.2). Ktor would take
 * that for a path.
 */
private val fullUrls = createApplicationPlugin("FullUrls") {
    onCall { call ->
        val uri = call.request.local.uri
        val path = uri.replace(serverPart, "")
        if (path != uri) call.mutableOriginConnectionPoint.uri = if (path.startsWith('/')) path else "/$path"
    }
}

/** Null if there is no answer, for example because somebody has pressed Ctrl+D. */
private fun Console.readPasswordTwice(user: String): String? {
    val password = readPassword("Password for %s: ", user) ?: return null
    val again = readPassword("Again: ") ?: return null
    if (!password.contentEquals(again)) throw ConfigException("The passwords are different")
    return String(password)
}

/** Asks for a password and prints what `config.json` needs to check it. */
private fun printPassword(user: String) {
    val console = System.console()?.takeIf { it.isTerminal }
    val password = if (console == null) readlnOrNull() else console.readPasswordTwice(user)
    if (password.isNullOrEmpty()) throw ConfigException("The password is empty")
    val hash = PasswordHash.of(user, password)
    println("\"password\": {\n  \"SHA-256\": \"${hash.sha256}\",\n  \"MD5\": \"${hash.md5}\"\n}")
}
