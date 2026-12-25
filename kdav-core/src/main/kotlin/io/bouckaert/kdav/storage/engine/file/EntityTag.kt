package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.filesystem.Entry

/** A strong entity tag for the content of this file, including its quotes. */
internal val Entry.entityTag: String
    get() = modified.toInstant().let { "\"%x-%x-%x.%x\"".format(inode, size, it.epochSecond, it.nano) }
