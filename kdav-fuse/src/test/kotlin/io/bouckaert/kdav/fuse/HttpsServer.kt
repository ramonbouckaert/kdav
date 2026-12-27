package io.bouckaert.kdav.fuse

import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.NettyApplicationEngine
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.io.path.createTempDirectory
import kotlin.io.path.inputStream

private const val ALIAS = "kdav"
private const val PASSWORD = "password"

/**
 * Runs [action] with a real server that has HTTPS, at `https://localhost`. Its certificate says that it is [name], or
 * has only the old field for that if this is null. This process trusts it unless [isTrusted] is false. [engine] changes
 * which versions of HTTP the server has.
 */
internal fun withHttpsServer(
    name: String? = "localhost",
    isTrusted: Boolean = true,
    onCall: (ApplicationCall) -> Unit = {},
    engine: NettyApplicationEngine.Configuration.() -> Unit = {},
    action: (server: TestServer) -> Unit,
) {
    val keys = keys(name)
    val before = SSLContext.getDefault()
    if (isTrusted) SSLContext.setDefault(trusting(keys))
    try {
        TestServer(TestServer.authentication(), onCall) {
            engine()
            sslConnector(keys, ALIAS, { PASSWORD.toCharArray() }, { PASSWORD.toCharArray() }) {
                host = "127.0.0.1"
                port = 0
            }
        }.use(action)
    } finally {
        SSLContext.setDefault(before)
    }
}

/** A new key and a certificate for the host [name], signed by nobody else. */
private fun keys(name: String?): KeyStore {
    val directory = createTempDirectory("keys")
    try {
        val file = directory.resolve("keys")
        val command = listOf(
            Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-keyalg", "EC",
            "-alias", ALIAS, "-dname", "CN=localhost", "-keystore", "$file", "-storepass", PASSWORD,
        ) + if (name == null) emptyList() else listOf("-ext", "SAN=dns:$name")
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputReader().readText()
        check(process.waitFor() == 0) { output }
        return KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, PASSWORD.toCharArray()) } }
    } finally {
        directory.toFile().deleteRecursively()
    }
}

private fun trusting(keys: KeyStore): SSLContext {
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}
