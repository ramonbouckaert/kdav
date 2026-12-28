package io.bouckaert.kdav

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** This content compressed, as `Content-Encoding` calls it [coding], by something else than kdav. */
fun ByteArray.encoded(coding: String): ByteArray = when (coding) {
    "gzip" -> ByteArrayOutputStream().also { stream -> GZIPOutputStream(stream).use { it.write(this) } }.toByteArray()
    else -> zstd(this)
}

/** What this content was before it was compressed with the [coding], or the same if that is null. */
fun ByteArray.decoded(coding: String?): ByteArray = when {
    coding == null || isEmpty() -> this // the answer to HEAD says how it would be compressed
    coding == "gzip" -> GZIPInputStream(inputStream()).use { it.readAllBytes() }
    else -> zstd(this, "--decompress")
}

/** Runs the program `zstd`. */
private fun zstd(input: ByteArray, vararg options: String): ByteArray {
    val process = ProcessBuilder("zstd", "--quiet", "--stdout", *options)
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val writer = thread { process.outputStream.use { it.write(input) } }
    val output = process.inputStream.readAllBytes()
    writer.join()
    assertTrue(process.waitFor(10, TimeUnit.SECONDS))
    assertEquals(0, process.exitValue())
    return output
}
