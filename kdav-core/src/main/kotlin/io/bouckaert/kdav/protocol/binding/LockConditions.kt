package io.bouckaert.kdav.protocol.binding

import io.bouckaert.kdav.storage.ResourcePath

/** The conditions of a method's own to report if these paths are locked. */
internal class LockConditions(private vararg val conditions: Pair<ResourcePath, String>) {
    /** Something locked inside a collection counts as part of it. */
    fun find(path: ResourcePath): String? =
        conditions.filter { path.isWithin(it.first) }.maxByOrNull { it.first.segments.size }?.second
}
