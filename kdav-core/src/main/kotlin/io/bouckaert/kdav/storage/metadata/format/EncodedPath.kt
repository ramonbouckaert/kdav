package io.bouckaert.kdav.storage.metadata.format

import io.bouckaert.kdav.storage.ResourcePath
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart

/** Like the path of a URL, but without a slash at the start. */
internal fun encodePath(path: ResourcePath): String = path.segments.joinToString("/") { it.encodeURLPathPart() }

internal fun decodePath(path: String): ResourcePath =
    ResourcePath(path.split('/').filter { it.isNotEmpty() }.map { it.decodeURLPart() })
