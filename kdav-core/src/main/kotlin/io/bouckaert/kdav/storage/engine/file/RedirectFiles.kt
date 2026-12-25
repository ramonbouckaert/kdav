package io.bouckaert.kdav.storage.engine.file

import io.bouckaert.kdav.storage.Redirect
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.metadata.Metadata
import io.bouckaert.kdav.storage.metadata.Schema

/**
 * The redirect that [entry] is, or null if it is something else. Whatever another program writes to a redirect's file
 * has to be reachable, so what is [recorded] counts only while the file is empty.
 */
internal inline fun redirectOf(entry: Entry, recorded: () -> Metadata): Redirect? =
    if (entry.isDirectory || entry.size > 0) null else recorded()[Schema.redirect]
