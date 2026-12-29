package io.bouckaert.kdav.fuse.client

import java.io.InputStream

/** A stream that knows only how to read several bytes at once, and reads a single one in the same way. */
internal abstract class BlockStream : InputStream() {
    abstract override fun read(bytes: ByteArray, offset: Int, length: Int): Int

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }
}
