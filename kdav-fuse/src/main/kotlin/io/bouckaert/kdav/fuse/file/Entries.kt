package io.bouckaert.kdav.fuse.file

import io.bouckaert.kdav.fuse.client.Attributes
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.text.Normalizer
import java.time.Instant

/**
 * Files, folders and links with their attributes. There can be any number of them, so this has them in as few bytes as
 * possible. These are in pieces, because a single array would need three times as much memory whenever it has to grow.
 * The position of an entry is where it starts, as if all pieces were full.
 */
internal class Entries {
    class Entry(
        val name: String,
        val attributes: Attributes,
        /** The position after this. */
        val next: Long,
    )

    /** Some of them, of which the first one is at the position [start]. */
    private class Piece(val start: Long) : ByteArrayOutputStream() {
        val output = DataOutputStream(this)

        /** The position after the last one. A piece with an entry that is too long for any has more than it should. */
        val end: Long get() = start + size()

        fun hasRoomFor(bytes: Int) = count == 0 || count + bytes <= PIECE

        /** What there is by now from [position] on. This stays right when something is added. */
        fun from(position: Long): ByteBuffer {
            val offset = maxOf(position - start, 0).toInt()
            return ByteBuffer.wrap(buf, offset, count - offset)
        }
    }

    /**
     * Numbers by hash codes. Each is together with its hash code in the first place that was free from there on. With a
     * map, this would take ten times as much memory, which is more than the entries themselves.
     */
    private class Index {
        private var places = LongArray(64) { FREE }
        private var count = 0

        /** Calls [take] with all numbers that have this [hash]. */
        inline fun forEach(hash: Int, take: (Int) -> Unit) {
            var place = hash
            while (true) {
                val found = places[place++ and places.lastIndex]
                if (found == FREE) return
                if (found.hash == hash) take(found.toInt())
            }
        }

        fun add(hash: Int, number: Int) {
            if (++count > places.size / 4 * 3) {
                val old = places
                places = LongArray(2 * old.size) { FREE }
                for (place in old) if (place != FREE) add(place)
            }
            add((hash.toLong() shl Int.SIZE_BITS) or number.toLong())
        }

        private fun add(new: Long) {
            var place = new.hash
            while (places[place and places.lastIndex] != FREE) place++
            places[place and places.lastIndex] = new
        }

        private val Long.hash get() = (this shr Int.SIZE_BITS).toInt()

        private companion object {
            /** No number, because these are not negative. */
            const val FREE = -1L
        }
    }

    private val pieces = mutableListOf(Piece(0))

    /** Where they are, by the hash codes of their [simple] names. This has those before the position [indexed]. */
    private val index = Index()
    private var indexed = 0L

    /** The position after the last one. */
    val end: Long get() = pieces.last().end

    fun add(name: String, attributes: Attributes) {
        val nameBytes = name.toByteArray()
        // Only a link leads anywhere, and only a file has a version.
        val other = (attributes.target ?: attributes.etag)?.toByteArray()
        val size = FIXED + nameBytes.size + (other?.size ?: 0)
        if (!pieces.last().hasRoomFor(size)) pieces += Piece(pieces.size.toLong() * PIECE)
        with(pieces.last().output) {
            val kind = if (attributes.isFolder) FOLDER else if (attributes.target != null) LINK else 0
            writeByte(kind or if (attributes.isExecutable) EXECUTABLE else 0)
            writeLong(attributes.size)
            writeLong(attributes.modified.epochSecond)
            writeInt(attributes.modified.nano)
            writeInt(nameBytes.size)
            writeInt(other?.size ?: NOTHING)
            write(nameBytes)
            if (other != null) write(other)
        }
    }

    /** What there is by now from [position] on, but only as far as it is in one piece, or nothing at the end. */
    fun from(position: Long): Sequence<Entry> {
        val piece = pieceAt(position) ?: return emptySequence()
        val content = piece.from(position)
        return generateSequence { if (content.hasRemaining()) content.readEntry(piece) else null }
    }

    /** The one with the first entry from [position] on. The end of a piece mostly stays empty. */
    private fun pieceAt(position: Long): Piece? {
        var number = (position / PIECE).toInt()
        while (number < pieces.size && pieces[number].end <= position) number++
        return pieces.getOrNull(number)
    }

    /** The one with this [name]. If there is none, it can be one with another name that is the same for some servers. */
    fun like(name: String): Entry? {
        while (indexed < end) {
            for (entry in from(indexed)) {
                index.add(simple(entry.name).hashCode(), indexed.toInt())
                indexed = entry.next
            }
        }
        val simple = simple(name)
        var similar: Entry? = null
        index.forEach(simple.hashCode()) { position ->
            val piece = checkNotNull(pieceAt(position.toLong()))
            val entry = piece.from(position.toLong()).readEntry(piece)
            if (entry.name == name) return entry
            if (simple(entry.name) == simple) similar = entry
        }
        return similar
    }

    private fun ByteBuffer.readEntry(piece: Piece): Entry {
        val kind = get().toInt()
        val size = long
        val modified = Instant.ofEpochSecond(long, int.toLong())
        val nameSize = int
        val otherSize = int
        val name = readText(nameSize)
        val other = if (otherSize == NOTHING) null else readText(otherSize)
        val isLink = kind and LINK != 0
        val attributes = Attributes(
            isFolder = kind and FOLDER != 0,
            target = other.takeIf { isLink },
            size = size,
            modified = modified,
            etag = other.takeUnless { isLink },
            isExecutable = kind and EXECUTABLE != 0,
        )
        return Entry(name, attributes, next = piece.start + minOf(position(), PIECE))
    }

    private fun ByteBuffer.readText(size: Int) = ByteArray(size).also { get(it) }.decodeToString()

    private companion object {
        const val FOLDER = 1
        const val LINK = 2
        const val EXECUTABLE = 4

        /** The size of a text that is not there. */
        const val NOTHING = -1

        /** How large a piece can be, in bytes. */
        const val PIECE = 64 * 1024

        /** How many of them an entry has without its texts. */
        const val FIXED = 29

        /** The same for all names that can be those of one file, if the server ignores case or how letters are made. */
        fun simple(name: String): String {
            // This is done for each file of a large folder, and most names need only the last step.
            val isPlain = name.all { it.code < 128 }
            return (if (isPlain) name else Normalizer.normalize(name, Normalizer.Form.NFKD).uppercase()).lowercase()
        }
    }
}
