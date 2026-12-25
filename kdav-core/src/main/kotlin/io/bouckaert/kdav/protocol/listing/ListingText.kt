package io.bouckaert.kdav.protocol.listing

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val dateFormat = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.ENGLISH)

private const val KIBI = 1024

/** Shows the time as it is on the server. The script changes that to the time where the user is. */
internal fun timeElement(time: Instant): String {
    val local = time.atZone(ZoneId.systemDefault()).format(dateFormat)
    return """<time datetime="${time.truncatedTo(ChronoUnit.SECONDS)}">$local</time>"""
}

/** Like `944 B` or `53.7 KiB`. */
internal fun sizeText(bytes: Long): String {
    if (bytes < KIBI) return "$bytes B"
    var size = bytes.toDouble() / KIBI
    val units = "KMGTPE".iterator()
    var unit = units.next()
    while (size >= KIBI - 0.05) { // it would be rounded to 1024.0
        size /= KIBI
        unit = units.next()
    }
    return "%.1f %ciB".format(Locale.ROOT, size, unit)
}
