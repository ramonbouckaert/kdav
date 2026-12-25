package io.bouckaert.kdav.storage.metadata

import io.bouckaert.kdav.storage.filesystem.Entry
import org.w3c.dom.Element
import java.nio.file.Path
import javax.xml.namespace.QName

/** Reads and changes what is recorded about resources. [Schema] says what that can be. */
internal interface MetadataStore {
    /**
     * What is recorded about [entry], for showing it. If the user may not read that, this has only what counts anyway,
     * and if it has just been deleted, nothing.
     */
    fun of(entry: Entry): Metadata

    /** Fails if the user may not read what is at [path]. */
    fun read(path: Path): Metadata

    /** For what a change must not lose: includes what the user may not read. */
    fun readAnyway(path: Path): Metadata

    /** Records [value], or if it is null, removes what is recorded. Fails if there is no room for it. */
    fun <T : Any> write(path: Path, field: Field<T>, value: T?)

    /** Replaces all properties that clients can set, or if that fails, none. */
    fun writeProperties(path: Path, properties: Map<QName, Element>)

    /** Puts the [field] back as it is in [previous], even if kdav does not understand that. */
    fun restore(path: Path, field: Field<*>, previous: Metadata)

    /** Gives [target] everything that a copy of [source] has, including what other programs have recorded. */
    fun copy(source: Path, target: Path)

    /**
     * Gives [target] the attributes of [source] whose names are [wanted] in place of its own, and runs [change]. If
     * that fails, it gets its own back.
     */
    fun replacing(target: Path, source: Path, wanted: (String) -> Boolean, change: () -> Unit)
}
