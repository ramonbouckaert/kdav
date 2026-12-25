package io.bouckaert.kdav.protocol.url

import io.bouckaert.kdav.storage.ResourcePath

/** What a URL refers to. */
internal class Target(val path: ResourcePath, val hasTrailingSlash: Boolean) {
    /** The collection that this is in. The root is in none, so it is its own parent. */
    val parent: Target get() = if (path.isRoot) this else Target(path.parent, hasTrailingSlash = true)

    /** Whether this can be the URL of something. One that ends in a slash can only name a collection. */
    fun canName(isCollection: Boolean): Boolean = isCollection || !hasTrailingSlash

    fun withoutTrailingSlash(): Target = Target(path, hasTrailingSlash = false)

    fun member(name: String): Target = Target(path / name, hasTrailingSlash = false)
}
