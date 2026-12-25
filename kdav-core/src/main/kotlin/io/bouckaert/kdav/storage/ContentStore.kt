package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import java.nio.channels.WritableByteChannel
import java.time.Instant
import javax.xml.namespace.QName

/**
 * Stores content that clients send.
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface ContentStore {
    /**
     * Creates or replaces a non-collection. Nothing changes if [write] fails. A null [contentType]
     * leaves the recorded value alone. [properties] are added to those already set. The modification time becomes
     * [modified], to the second, unless the user may not set it.
     */
    public suspend fun put(
        path: ResourcePath,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        modified: Instant? = null,
        check: (Resource?) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): PutResult

    /**
     * Creates a non-collection in [collection], with the first of [names] that is free. Nothing changes if
     * [write] fails. [check] is given the collection. The modification time becomes [modified], to the second.
     */
    public suspend fun addMember(
        collection: ResourcePath,
        names: Sequence<String>,
        contentType: String?,
        properties: Map<QName, Element>,
        lockTokens: Set<String> = emptySet(),
        position: Position? = null,
        modified: Instant? = null,
        check: (Resource) -> Unit,
        write: suspend (WritableByteChannel) -> Unit,
    ): Member
}
