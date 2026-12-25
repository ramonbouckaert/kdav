package io.bouckaert.kdav.storage.engine.sync

import io.bouckaert.kdav.storage.Change

/** A difference between two versions of a collection. The [path] is relative to the collection. */
internal class Difference(val path: List<String>, val kind: Change.Kind, val isDirectory: Boolean)
