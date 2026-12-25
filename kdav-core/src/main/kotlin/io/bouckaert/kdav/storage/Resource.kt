package io.bouckaert.kdav.storage

import org.w3c.dom.Element
import java.time.Instant
import java.util.UUID
import javax.xml.namespace.QName

/** A snapshot of a resource's state. */
public class Resource(
    public val isCollection: Boolean,
    public val created: Instant,
    public val modified: Instant,
    public val length: Long,
    /** A strong entity tag, including its quotes. Collections and redirects have none. */
    public val etag: String?,
    /** Null if no media type was recorded. */
    public val contentType: String?,
    /** Null unless this is a redirect reference, which has no content. */
    public val redirect: Redirect?,
    /** A URI for what decides the order of a collection's members, or null if they are in no particular order. */
    public val orderingType: String?,
    /** Every lock that covers this resource, wherever it was taken out. */
    public val locks: List<Lock>,
    /** Whether the user may change the [permissions], as the owner and root may. */
    public val canChangePermissions: Boolean,
    access: Lazy<Set<Access>>,
    permissions: Lazy<Permissions?>,
    properties: Lazy<Map<QName, Element>>,
    quota: Lazy<Quota?>,
    id: Lazy<UUID?>,
    sync: Lazy<Sync?>,
    canHaveVersions: Lazy<Boolean>,
    versions: Lazy<Versions?>,
    /** Whether this is a file that has other URLs too, which RFC 5842 calls bindings. */
    public val hasOtherBindings: Boolean = false,
    /** Whether anybody has permission to execute this file. Null unless this is a file with content. */
    public val isExecutable: Boolean? = null,
) {
    /** What the user may do. It is looked up when it is first read. */
    public val access: Set<Access> by access

    /** Looked up when they are first read, and null if the resource has gone by then. */
    public val permissions: Permissions? by permissions

    /** Properties set by clients. Each element is the whole property, and means the same outside its document. */
    public val properties: Map<QName, Element> by properties

    /** Known only for collections, and looked up when it is first read. */
    public val quota: Quota? by quota

    /**
     * Belongs to this resource for all time, whatever its URL. It is looked up when it is first read, and null if
     * the resource has gone by then.
     */
    public val id: UUID? by id

    /** Looked up when it is first read, and null unless this is a collection whose changes can be found out. */
    public val sync: Sync? by sync

    /**
     * Whether files here can be put under version control: this one, or the ones in this collection. It is looked up
     * when it is first read.
     */
    public val canHaveVersions: Boolean by canHaveVersions

    /** Looked up when they are first read, and null unless this is a file that is under version control. */
    public val versions: Versions? by versions
}
