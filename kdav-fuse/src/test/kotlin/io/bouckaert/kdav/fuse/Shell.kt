package io.bouckaert.kdav.fuse

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.assertTrue

/** Runs a [script] in this folder and returns what it prints, with its exit code if that is not 0. */
internal fun Path.shell(script: String): String {
    val process = ProcessBuilder("bash", "-c", script).directory(toFile()).redirectErrorStream(true).apply {
        environment()["LC_ALL"] = "C.UTF-8"
    }.start()
    val output = process.inputReader().readText()
    assertTrue(process.waitFor(30, TimeUnit.SECONDS))
    return output.trim() + process.exitValue().let { if (it == 0) "" else " ($it)" }
}
