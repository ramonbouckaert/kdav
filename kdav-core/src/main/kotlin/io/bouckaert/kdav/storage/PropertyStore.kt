package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import java.time.Instant
import javax.xml.namespace.QName

/**
 * Changes the properties of resources.
 *
 * See [ResourceStore] for the parameters that functions have in common.
 */
public interface PropertyStore {
    /**
     * Replaces a resource's properties with the result of [update], and its modification time with [modified], to the
     * second. With [isExecutable], whoever can read the file gets permission to execute it, or everybody loses that.
     * This happens all at once or not at all. [update] is called with other changes through this store to that
     * resource held off. Throwing cancels the change. Returns the resource as it is right after the change.
     */
    public suspend fun updateProperties(
        path: ResourcePath,
        lockTokens: Set<String> = emptySet(),
        modified: Instant? = null,
        isExecutable: Boolean? = null,
        update: (Resource) -> Map<QName, Element>,
    ): Resource
}
