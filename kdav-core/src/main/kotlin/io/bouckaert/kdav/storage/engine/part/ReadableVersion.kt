package io.bouckaert.kdav.storage.engine.part

import io.bouckaert.kdav.storage.Resource
import io.bouckaert.kdav.storage.filesystem.Entry

/** A version of a file that the user may read. The [entry] is where to find it. */
internal class ReadableVersion(val entry: Entry, val resource: Resource)
