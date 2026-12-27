package io.bouckaert.kdav.fuse.mount

import java.nio.file.Path
import kotlin.io.path.readLines

/** To whom the files seem to belong, and which permissions they do not have. The server does not say either. */
internal class Identity(val uid: Int, val gid: Int, val umask: Int) {
    companion object {
        /** That of this process. */
        fun current(): Identity {
            val status = Path.of("/proc/self/status").readLines()
                .associate { it.substringBefore(':') to it.substringAfter(':').trim() }
            fun effective(name: String) = status.getValue(name).split('\t')[1].toUInt().toInt()
            return Identity(effective("Uid"), effective("Gid"), status.getValue("Umask").toInt(radix = 8))
        }
    }
}
