package io.bouckaert.kdav.server

import io.bouckaert.kdav.Account
import io.bouckaert.kdav.Authentication
import io.bouckaert.kdav.PasswordHash
import io.bouckaert.kdav.User
import io.bouckaert.kdav.storage.zfs.ZfsStore
import io.bouckaert.kdav.testRoot
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicContainer
import org.junit.jupiter.api.DynamicContainer.dynamicContainer
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.test.fail

private const val USER = "alice"
private const val PASSWORD = "secret"
private val name = Regex("""^\s*(\d+\. \w+)""")
private val outcome = Regex("""\. (pass|FAIL|SKIPPED)\b(.*)""")

/** Runs litmus, an independent WebDAV conformance suite, against a real server that it has to log in to. */
class LitmusTest {
    @TestFactory
    fun litmus(): List<DynamicContainer> {
        val directory = Files.createTempDirectory(testRoot, "litmus-")
        val account = Account(User(USER), PasswordHash.of(USER, PASSWORD))
        val server = server(ZfsStore(directory), Authentication(listOf(account)), "127.0.0.1", port = 0).start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }
            return suites("http://127.0.0.1:$port/")
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 0)
            directory.toFile().deleteRecursively()
        }
    }

    @TestFactory
    fun `litmus as another Linux user`(): List<DynamicContainer> =
        LinuxServer(LinuxServer.user(USER, PASSWORD, "daemon")).use { server ->
            suites(server.url).also { server.send("DELETE", "/litmus/", USER, PASSWORD) }
        }

    private fun suites(url: String): List<DynamicContainer> =
        listOf("basic", "copymove", "props", "locks", "http").map { dynamicContainer(it, results(run(it, url))) }

    private fun run(suite: String, url: String): String {
        val work = Files.createTempDirectory("litmus-") // litmus leaves its logs in the current directory
        try {
            val output = work.resolve("output")
            val process = ProcessBuilder("litmus", url, USER, PASSWORD)
                .apply { environment()["TESTS"] = suite }
                .directory(work.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor()
                fail("litmus $suite did not finish:\n${output.readText()}")
            }
            val text = output.readText()
            if (process.exitValue() != 0 && "FAIL" !in text) fail("litmus $suite did not run:\n$text")
            return text
        } catch (e: IOException) {
            throw IllegalStateException("The tests need litmus. On Debian or Ubuntu: sudo apt install litmus", e)
        } finally {
            work.toFile().deleteRecursively()
        }
    }

    private fun results(output: String): List<DynamicTest> {
        var current = ""
        val tests = output.split('\r', '\n').mapNotNull { line ->
            name.find(line)?.let { current = it.groupValues[1] }
            outcome.find(line)?.destructured?.let { (result, detail) ->
                dynamicTest(current) {
                    if (result == "FAIL") fail(detail.trim())
                    if (result == "SKIPPED") Assumptions.abort<Unit>(detail.trim())
                }
            }
        }
        return tests.ifEmpty { fail("litmus reported no results:\n$output") }
    }
}
