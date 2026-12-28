package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.metadata.format.BindingsFormat
import io.bouckaert.kdav.storage.metadata.format.LanguageFormat
import io.bouckaert.kdav.storage.metadata.format.LocksFormat
import io.bouckaert.kdav.storage.metadata.format.OrderFormat
import io.bouckaert.kdav.storage.metadata.format.PropertiesFormat
import io.bouckaert.kdav.storage.metadata.format.RedirectFormat
import io.bouckaert.kdav.storage.metadata.format.TextFormat

/**
 * Everything that kdav records about a resource besides its content. There is no database, so this is all there is.
 *
 * Anything else that kdav leaves in the file system has a name that says what it is: [ReservedNames] has those of
 * hidden files, and [SnapshotNames][io.bouckaert.kdav.storage.metadata.snapshot.SnapshotNames] those of snapshots.
 *
 * People have files with these attributes, so what is here can be added to, but names and formats must stay as they
 * are. The sizes are limited so that ZFS replaces an attribute all at once. It stores a bigger one than 32K as a hidden
 * file, which it empties and then rewrites. It does the same if all of a file's attributes come to more than 64K.
 */
internal object Schema {
    /** The media type of a file. This and [language] are freedesktop.org conventions, which other programs know too. */
    val contentType = Field("mime_type", TextFormat)

    /** The language of a file's content. It is one of the properties that clients can set. */
    val language = Field("xdg.language", LanguageFormat)

    /** All other properties that clients have set. */
    val properties = Field("kdav.properties", PropertiesFormat, maxSize = 32 * 1024)

    /** The locks that were taken out on a resource. They stay where they are, whatever happens to its content. */
    val locks = Field("kdav.locks", LocksFormat, maxSize = 16 * 1024, isCopied = false)

    /** Some of the paths of a file that has several, because ZFS cannot say where a file's hard links are. */
    val bindings = Field("kdav.bindings", BindingsFormat, maxSize = 8 * 1024, isCopied = false)

    /**
     * Changes whenever a client sets the time of a file, and is part of the file's entity tag. Without this, that could
     * be the one that the file had with other content, if a client sets the same time again.
     */
    val version = Field("kdav.version", TextFormat, isCopied = false)

    /** Makes an empty file a redirect reference. Many clients refuse a longer header than this has room for. */
    val redirect = Field("kdav.redirect", RedirectFormat, maxSize = 8 * 1024)

    /** The order of a collection's members. Only collections have one, and those have no bindings or redirect. */
    val order = Field("kdav.order", OrderFormat, maxSize = 16 * 1024)

    private val fields = listOf(contentType, language, properties, locks, bindings, version, redirect, order)
    private val names = fields.map { it.name }.toSet()
    private val namesNotCopied = fields.filterNot { it.isCopied }.map { it.name }.toSet()

    /** Whether the attribute called [name] is one of these. */
    fun has(name: String): Boolean = name in names

    /** Whether a copy gets the attribute called [name], as it does with those of other programs. */
    fun isCopied(name: String): Boolean = name !in namesNotCopied
}
