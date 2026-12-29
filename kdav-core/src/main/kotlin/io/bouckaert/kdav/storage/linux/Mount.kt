package io.bouckaert.kdav.storage.linux

import java.nio.file.Files
import java.nio.file.Path

/**
 * Where the directory [root] of a file system can be found. For ZFS, the [source] is the name of the dataset, and the
 * [options] say some of its properties.
 */
internal class Mount(
    val source: String,
    val type: String,
    val root: String,
    val point: Path,
    val options: List<String>,
) {
    companion object {
        private val octalEscape = Regex("""\\(\d{3})""")

        /** Every mount that this process can see. One can hide others that come before it. */
        fun all(): List<Mount> = parse(Files.readAllBytes(Path.of("/proc/self/mountinfo")))

        /**
         * The mounts that are in a file like `mountinfo`. That has everything that is mounted on this computer, and
         * names in Linux can be any bytes. So this does not fail for those that are not UTF-8, unlike Java's own
         * functions for lines, but has replacements in them. Clients cannot use such names anyway.
         */
        fun parse(content: ByteArray): List<Mount> = String(content).split('\n').filter { it.isNotEmpty() }.map {
            val (place, device) = it.split(" - ", limit = 2).map { half -> half.split(' ') }
            Mount(
                source = unescape(device[1]),
                type = device[0],
                root = unescape(place[3]),
                point = Path.of(unescape(place[4])),
                options = device[2].split(','),
            )
        }

        private fun unescape(value: String) =
            value.replace(octalEscape) { it.groupValues[1].toInt(8).toChar().toString() }
    }
}
