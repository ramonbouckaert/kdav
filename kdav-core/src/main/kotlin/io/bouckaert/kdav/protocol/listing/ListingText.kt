package io.bouckaert.kdav.protocol.listing

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val minutes = timeFormat("yyyy-MM-dd HH:mm'Z'")
private val seconds = timeFormat("yyyy-MM-dd HH:mm:ss'Z'")

private fun timeFormat(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(ZoneOffset.UTC)

private const val KIBI = 1024

/** Like `2026-12-26 16:27Z`. */
internal fun timeText(time: Instant): String = minutes.format(time)

/** Like `2026-12-26 16:27:54Z`. The script changes that to the time where the user is. */
internal fun exactTimeText(time: Instant): String = seconds.format(time)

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
