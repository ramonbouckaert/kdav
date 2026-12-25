package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.storage.Resource

/** What a list in an `If` header applies to. A null resource is unmapped, or outside this WebDAV tree. */
internal sealed interface Subject {
    data object RequestUri : Subject

    class Other(val resource: Resource?) : Subject
}
