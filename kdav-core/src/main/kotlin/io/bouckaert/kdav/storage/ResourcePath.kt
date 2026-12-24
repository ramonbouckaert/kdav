package io.bouckaert.kdav.storage

/** The decoded path of a resource, relative to the root of the store. The root has no segments. */
public data class ResourcePath(val segments: List<String>) {
    init {
        require(segments.none { it.isEmpty() || it == "." || it == ".." || '/' in it || '\u0000' in it }) {
            "Illegal path segment"
        }
    }

    public val isRoot: Boolean get() = segments.isEmpty()
    public val name: String get() = segments.last()
    public val parent: ResourcePath get() = ResourcePath(segments.dropLast(1))

    /** Whether this is [other], or somewhere beneath it. */
    internal fun isWithin(other: ResourcePath): Boolean = segments.take(other.segments.size) == other.segments

    /** The path of this resource after [from], which it is within, has moved to [to]. */
    internal fun moved(from: ResourcePath, to: ResourcePath): ResourcePath =
        ResourcePath(to.segments + segments.drop(from.segments.size))

    public operator fun div(name: String): ResourcePath = ResourcePath(segments + name)
}
