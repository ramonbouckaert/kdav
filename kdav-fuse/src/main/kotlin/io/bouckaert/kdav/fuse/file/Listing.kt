package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant

/**
 * What is in a folder. The kernel asks for that in parts, and there can be any number of files, so this has them in as
 * few bytes as possible. The position of a file is where it starts in those.
 */
internal class Listing(
    /** What [KernelView.change] was before the server was asked for this. */
    val change: Long = 0,
    /** When that was. */
    val time: Long = 0,
) {
    private class Bytes : ByteArrayOutputStream() {
        fun from(position: Int) = DataInputStream(ByteArrayInputStream(buf, position, count - position))
    }

    private val bytes = Bytes()
    private val output = DataOutputStream(bytes)

    /** How long the server took, or zero if nobody has waited for all of that. */
    var duration = 0L

    /** How many files there are. */
    var count = 0
        private set

    /** Adds the two names that every folder has: for itself, and for the one that it is in. */
    fun addDots() {
        add(".", Attributes(isFolder = true))
        add("..", Attributes(isFolder = true))
    }

    fun add(name: String, attributes: Attributes) = with(output) {
        count++
        val kind = if (attributes.isFolder) FOLDER else if (attributes.target != null) LINK else 0
        writeByte(kind or if (attributes.isExecutable) EXECUTABLE else 0)
        writeLong(attributes.size)
        writeLong(attributes.modified.epochSecond)
        writeInt(attributes.modified.nano)
        writeUTF(name)
    }

    /** Calls [take] with every file from [position] on and the position of the next one, for as long as it is true. */
    fun forEachFrom(position: Long, take: (name: String, attributes: Attributes, next: Long) -> Boolean) {
        val input = bytes.from(position.toInt())
        while (input.available() > 0) {
            val kind = input.readByte().toInt()
            val attributes = Attributes(
                isFolder = kind and FOLDER != 0,
                target = "".takeIf { kind and LINK != 0 },
                size = input.readLong(),
                modified = Instant.ofEpochSecond(input.readLong(), input.readInt().toLong()),
                isExecutable = kind and EXECUTABLE != 0,
            )
            if (!take(input.readUTF(), attributes, bytes.size() - input.available().toLong())) return
        }
    }

    private companion object {
        const val FOLDER = 1
        const val LINK = 2
        const val EXECUTABLE = 4
    }
}
