package io.bouckaert.kdav.fuse

import io.bouckaert.kdav.fuse.client.WebDavClient
import java.nio.ByteBuffer

/** What the file at [path] starts with, but at most [size] bytes. */
internal fun WebDavClient.readText(path: String, size: Int = 100): String {
    val memory = ByteBuffer.allocate(size)
    return String(memory.array(), 0, read(path, null, 0, memory).length)
}
