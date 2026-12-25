package io.bouckaert.kdav.protocol.condition

import io.bouckaert.kdav.storage.Resource

/** What conditions are about. [modified] is in seconds since the epoch, and null if there is no such time. */
internal class ResourceState(val etag: String?, val modified: Long?) {
    /**
     * Reading a collection gives a listing, which changes more often than the collection. So it has no time, and
     * conditions on that are ignored (RFC 9110 sections 13.1.3 and 13.1.4).
     */
    constructor(resource: Resource, isRead: Boolean) :
        this(resource.etag, resource.modified.epochSecond.takeUnless { isRead && resource.isCollection })
}
