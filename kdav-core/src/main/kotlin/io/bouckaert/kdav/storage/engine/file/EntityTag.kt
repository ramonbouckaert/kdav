package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.Schema
import kotlin.random.Random

/** A strong entity tag for the content of this file, including its quotes. [recorded] is what the file has with it. */
internal fun Entry.entityTag(recorded: Metadata): String {
    val time = modified.toInstant()
    val version = recorded[Schema.version]?.takeIf(syntax::matches)?.let { "-$it" }.orEmpty()
    return "\"%x-%x-%x.%x%s\"".format(inode, size, time.epochSecond, time.nano, version)
}

/** Other programs can write anything into the attribute, and most characters are not allowed in an entity tag. */
private val syntax = Regex("[0-9a-f]{1,16}")

/** For [Schema.version]. Two times that a client sets are never the same with this. */
internal fun newVersion(): String = Random.nextInt().toHexString()
