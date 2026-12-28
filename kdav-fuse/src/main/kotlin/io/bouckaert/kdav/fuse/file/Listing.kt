package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant

/**
 * What is in a folder. The kernel asks for that in parts, and there can be any number of files, so this has them in as
 * few bytes as possible. These are in pieces, because a single array would need three times as much memory whenever it
 * has to grow. The position of a file is where it starts, as if all pieces were full.
 */
internal class Listing(
    /** What [KernelView.change] was before the server was asked for this. */
    val change: Long = 0,
    /** When that was. */
    val time: Long = 0,
) {
    private class Piece : ByteArrayOutputStream() {
        val output = DataOutputStream(this)

        fun from(position: Int) = DataInputStream(ByteArrayInputStream(buf, position, count - position))

        /** Whether there is room for a file with this [name]. One that is too long for any piece has its own. */
        fun hasRoomFor(name: String) = count == 0 || count + MAX_ATTRIBUTES + MAX_BYTES * name.length <= PIECE
    }

    private val pieces = mutableListOf(Piece())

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

    fun add(name: String, attributes: Attributes) {
        if (!pieces.last().hasRoomFor(name)) pieces += Piece()
        pieces.last().output.write(name, attributes)
        count++
    }

    private fun DataOutputStream.write(name: String, attributes: Attributes) {
        val kind = if (attributes.isFolder) FOLDER else if (attributes.target != null) LINK else 0
        writeByte(kind or if (attributes.isExecutable) EXECUTABLE else 0)
        writeLong(attributes.size)
        writeLong(attributes.modified.epochSecond)
        writeInt(attributes.modified.nano)
        writeUTF(name)
    }

    /** Calls [take] with every file from [position] on and the position of the next one, for as long as it is true. */
    fun forEachFrom(position: Long, take: (name: String, attributes: Attributes, next: Long) -> Boolean) {
        var start = (position % PIECE).toInt()
        for (index in (position / PIECE).toInt()..<pieces.size) {
            if (!forEachIn(index, start, take)) return
            start = 0
        }
    }

    /** Returns whether [take] was always true. */
    private fun forEachIn(index: Int, start: Int, take: (String, Attributes, next: Long) -> Boolean): Boolean {
        val piece = pieces[index]
        val input = piece.from(start)
        while (input.available() > 0) {
            val kind = input.readByte().toInt()
            val attributes = Attributes(
                isFolder = kind and FOLDER != 0,
                target = "".takeIf { kind and LINK != 0 },
                size = input.readLong(),
                modified = Instant.ofEpochSecond(input.readLong(), input.readInt().toLong()),
                isExecutable = kind and EXECUTABLE != 0,
            )
            val name = input.readUTF()
            val isLast = input.available() == 0
            val next = if (isLast) (index + 1L) * PIECE else index.toLong() * PIECE + piece.size() - input.available()
            if (!take(name, attributes, next)) return false
        }
        return true
    }

    private companion object {
        const val FOLDER = 1
        const val LINK = 2
        const val EXECUTABLE = 4

        /** How large a piece can be, in bytes. */
        const val PIECE = 64 * 1024

        /** The most bytes for what comes before a name, with its length, and for each character of it. */
        const val MAX_ATTRIBUTES = 23
        const val MAX_BYTES = 3
    }
}
