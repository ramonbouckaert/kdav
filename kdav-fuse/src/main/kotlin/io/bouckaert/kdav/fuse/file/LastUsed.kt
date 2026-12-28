package io.bouckaert.kdav.fuse.file

/**
 * Something about files or folders, by their paths, but only about the [max] that were used last. The one that was used
 * last of all is at the end.
 */
internal open class LastUsed<V>(private val max: Int) : LinkedHashMap<String, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: Map.Entry<String, V>) = size > max
}
