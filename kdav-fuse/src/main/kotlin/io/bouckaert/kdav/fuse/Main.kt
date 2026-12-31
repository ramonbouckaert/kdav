package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.fuse.client.Login
import io.bouckaert.kdav.fuse.client.Status
import io.bouckaert.kdav.fuse.client.StatusException
import io.bouckaert.kdav.fuse.client.WebDavClient
import io.bouckaert.kdav.fuse.file.RemoteFiles
import io.bouckaert.kdav.fuse.mount.Mount
import io.bouckaert.kdav.fuse.sleep.Logind
import io.bouckaert.kdav.fuse.sleep.SleepWatch
import io.bouckaert.kdav.fuse.sleep.SystemdLibrary
import org.cryptomator.jfuse.api.FuseMountFailedException
import java.io.IOException
import java.nio.file.Path
import java.security.Security
import kotlin.io.path.useLines
import kotlin.system.exitProcess

/** Shows a folder of a server until it is unmounted, or until this process is told to stop. */
fun main(vararg arguments: String) {
    if ("--help" in arguments) return println(Options.usage)
    try {
        run(Options.parse(arguments.asList()))
    } catch (e: IllegalArgumentException) {
        fail("${e.message}\n\n${Options.usage}", status = 2)
    } catch (e: Failed) {
        fail(e.message)
    }
}

/** It cannot start, for a reason that the user should know. */
private class Failed(override val message: String) : Exception()

private fun run(options: Options) {
    // Without a network, there are no names. Java would remember that for 10 seconds, and we wait for the network.
    Security.setProperty("networkaddress.cache.negative.ttl", "0")
    val url = options.url
    val login = options.user?.let {
        Login(it, readPassword(it, options.passwordFile), isSecure = url.scheme == "https")
    }
    val client = WebDavClient(url, login, isVanilla = options.isVanilla)
    check(client, url.toString())
    val files = RemoteFiles(client)
    val mount = try {
        Mount(files).apply { start(options.folder, url.toString(), options.mountOptions) }
    } catch (e: FuseMountFailedException) {
        throw Failed("Cannot mount at ${options.folder}: ${e.message}")
    } catch (_: IllegalArgumentException) {
        throw Failed("Cannot mount at ${options.folder}") // libfuse has already said why
    }
    files.keepSmall()
    SystemdLibrary.load()?.let { SleepWatch({ Logind(it) }, client::pause, client::resume).start() }
    // SIGTERM and Ctrl+C start this. It unmounts, which ends the wait below, and then that is closed again in vain.
    Runtime.getRuntime().addShutdownHook(Thread(mount::close))
    mount.awaitEnd()
}

/** Makes sure that the server can do what is needed, because this is the best time to say if it cannot. */
private fun check(client: WebDavClient, url: String) {
    try {
        if (!client.find("/").isFolder) throw Failed("There is no folder at $url")
        if (!client.learnFeatures()) {
            val reason = if (client.isVanilla) "cannot change parts of files like SabreDAV" else "is not kdav"
            throw Failed("The server at $url $reason")
        }
    } catch (e: StatusException) {
        throw Failed(
            when (e.status) {
                Status.UNAUTHORIZED -> "$url needs another user name or password"
                Status.NOT_FOUND -> "There is no folder at $url"
                else -> "The server refuses: ${e.message}"
            },
        )
    } catch (e: IOException) {
        throw Failed("Cannot reach $url: ${e.message ?: e.javaClass.simpleName}")
    }
}

private fun readPassword(user: String, file: Path?): String {
    if (file != null) {
        return try {
            file.useLines { it.firstOrNull() }.orEmpty()
        } catch (e: IOException) {
            throw Failed("Cannot read the password: ${e.message}")
        }
    }
    val console = System.console()?.takeIf { it.isTerminal }
    val password =
        if (console == null) readlnOrNull() else console.readPassword("Password for %s: ", user)?.concatToString()
    return password ?: throw Failed("There is no password")
}

private fun fail(message: String, status: Int = 1): Nothing {
    System.err.println(message)
    exitProcess(status)
}
