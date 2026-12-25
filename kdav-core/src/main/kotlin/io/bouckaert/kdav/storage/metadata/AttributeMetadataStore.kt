package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.StoreException
import io.bouckaert.kdav.storage.StoreException.Reason
import io.bouckaert.kdav.storage.filesystem.Entry
import io.bouckaert.kdav.storage.filesystem.ExtendedAttributes
import io.bouckaert.kdav.storage.filesystem.Identity
import io.bouckaert.kdav.xml.CONTENT_LANGUAGE
import org.w3c.dom.Element
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Path
import javax.xml.namespace.QName

/** Keeps each [Field] in an extended attribute. */
internal class AttributeMetadataStore(
    private val attributes: ExtendedAttributes,
    private val identity: Identity,
) : MetadataStore {
    override fun of(entry: Entry): Metadata = try {
        read(entry.path)
    } catch (_: FileSystemException) {
        // Unreadable, or just deleted. The resource itself can still be listed, but its locks always count.
        try {
            identity.asServer { read(entry.path).filter { !Schema.isCopied(it) } }
        } catch (_: FileSystemException) {
            Metadata(emptyMap())
        }
    }

    override fun read(path: Path): Metadata = Metadata(readAll(path, Schema::has))

    override fun readAnyway(path: Path): Metadata = anyway { read(path) }

    /** The attributes that are [wanted]. Others can change while this runs. */
    private fun readAll(path: Path, wanted: (String) -> Boolean): Map<String, ByteArray> =
        attributes.names(path).filter(wanted).mapNotNull { name -> attributes.read(path, name)?.let { name to it } }
            .toMap()

    /** Runs [read] as the server if the user may not read the file. */
    private fun <T> anyway(read: () -> T): T = try {
        read()
    } catch (_: AccessDeniedException) {
        identity.asServer(read)
    }

    override fun <T : Any> write(path: Path, field: Field<T>, value: T?) {
        val content = value?.let { field.write(it) ?: throw StoreException(Reason.InsufficientStorage) }
        attributes.replace(path, field.name, content)
    }

    /**
     * Most properties share one attribute, because replacing a single small attribute is atomic. The
     * language has a standard attribute of its own, so a crash can separate it from the rest. A failure cannot.
     */
    override fun writeProperties(path: Path, properties: Map<QName, Element>) {
        val previous = readAnyway(path)
        write(path, Schema.properties, (properties - CONTENT_LANGUAGE).values.toList().ifEmpty { null })
        val language = properties[CONTENT_LANGUAGE]?.textContent?.trim()
        if (language == previous[Schema.language]) return
        try {
            write(path, Schema.language, language)
        } catch (e: IOException) {
            restore(path, Schema.properties, previous)
            throw e
        }
    }

    override fun restore(path: Path, field: Field<*>, previous: Metadata) =
        attributes.replace(path, field.name, previous.attributes[field.name])

    override fun copy(source: Path, target: Path) {
        for ((name, value) in readAll(source, Schema::isCopied)) attributes.replace(target, name, value)
    }

    override fun replacing(target: Path, source: Path, wanted: (String) -> Boolean, change: () -> Unit) {
        val previous = anyway { readAll(target, wanted) }
        try {
            replaceAll(target, readAll(source, wanted), wanted)
            change()
        } catch (e: IOException) {
            try {
                replaceAll(target, previous, wanted)
            } catch (again: IOException) {
                e.addSuppressed(again)
            }
            throw e
        }
    }

    private fun replaceAll(path: Path, values: Map<String, ByteArray>, wanted: (String) -> Boolean) {
        val names = anyway { attributes.names(path) }
        for (name in names.filter(wanted) - values.keys) attributes.replace(path, name, null)
        for ((name, value) in values) attributes.replace(path, name, value)
    }
}
